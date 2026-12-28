/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.pentaho.helix.grants.RunGrantClient;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.pkg.InstalledFiles;

/**
 * Brings a connector a worker lacks from the Helix server that sent a run (CWBA-802): with the run's grant, the worker
 * asks the server which plugin gives a connector type and which files it installed with their SHA-256, then fetches
 * them into its own cache. The server names only connectors of installed and enabled plugins, and only their
 * {@code connector.json} and the jars their package bundles. Every file must have the SHA-256 the server named, or
 * nothing is kept. Tray is never asked, nor anywhere else.
 *
 * <p>The cache holds one folder per server, plugin, version and set of checksums, laid out like an installed plugin
 * (with its {@value InstalledFiles#FILE}), so a worker loads it as one. A complete folder is used again when every file
 * still has its SHA-256; one that doesn't is fetched again. The server's version wins for its runs: another version of
 * the same plugin from the same server is a different folder.
 *
 * <p>Plain http to the server is refused unless the worker allows it, as for run logs: the files become code that runs
 * on the worker.
 */
public final class ConnectorSync {

  /** {@code POST {"type": "CONNECTOR_X"}}: the plugin, version and files that give the connector type. */
  public static final String LIST = RunGrantClient.API + "connectors";
  /** {@code GET ?type=&file=}: one of those files. */
  public static final String CONTENT = RunGrantClient.API + "connectors/content";

  /** The ids a server's connectors get as Kettle database types. */
  public static final Pattern TYPE = Pattern.compile( "CONNECTOR_[A-Z0-9_]{1,64}" );
  static final Pattern PLUGIN_ID = Pattern.compile( "[a-z0-9][a-z0-9._-]{0,63}" );
  static final Pattern CONNECTOR_ID = PLUGIN_ID;
  static final Pattern VERSION = Pattern.compile( "[0-9A-Za-z][0-9A-Za-z.+_-]{0,63}" );
  static final Pattern JAR = Pattern.compile( "[A-Za-z0-9][A-Za-z0-9._+-]{0,127}\\.jar" );
  static final int MAX_FILES = 64;
  /** Marks a cache folder whose files were all checked. */
  static final String COMPLETE = ".complete";

  private static final ObjectMapper JSON = new ObjectMapper();

  /** What the server named: plugin {@code pluginId} version {@code version} gives connector {@code connectorId}. */
  public record Listing( String pluginId, String version, String connectorId, Map<String, String> files ) { }

  /**
   * A connector ready to load.
   *
   * @param pluginFolder the folder laid out like the installed plugin
   * @param fetched      true when it came from the server now, false when the cache had it
   */
  public record Fetched( Listing listing, Path pluginFolder, boolean fetched ) { }

  /** The server or the files can't be used; the message names a file, never content. */
  public static final class Refused extends IOException {
    private static final long serialVersionUID = 1L;

    public Refused( String message ) {
      super( message );
    }
  }

  private final RunGrantClient client;
  private final Path cacheRoot;
  private final boolean allowHttp;

  /**
   * @param cacheRoot the worker's cache of fetched connectors
   * @param allowHttp whether a server reached over plain http may give code
   */
  public ConnectorSync( RunGrantClient client, Path cacheRoot, boolean allowHttp ) {
    this.client = client;
    this.cacheRoot = cacheRoot;
    this.allowHttp = allowHttp;
  }

  /** What the server says gives connector type {@code type}. */
  public Listing list( String type ) throws IOException {
    if ( !TYPE.matcher( type ).matches() ) {
      throw new Refused( type + " isn't a connector type" );
    }
    httpAllowed();
    HttpResponse<String> res = client.post( LIST, JSON.writeValueAsBytes( Map.of( "type", type ) ) );
    RunGrantClient.check( res );
    JsonNode json = JSON.readTree( res.body() );
    String plugin = json.path( "plugin" ).asText( "" );
    String version = json.path( "version" ).asText( "" );
    String connector = json.path( "connector" ).asText( "" );
    if ( !PLUGIN_ID.matcher( plugin ).matches() || !VERSION.matcher( version ).matches()
      || !CONNECTOR_ID.matcher( connector ).matches() ) {
      throw new Refused( "the server named a plugin, version or connector that isn't one" );
    }
    String base = InstalledFiles.connectorBase( connector );
    String descriptor = base + ConnectorDescriptor.FILE;
    String libBase = base + ConnectorDescriptor.LIB + "/";
    Map<String, String> files = new TreeMap<>();
    for ( JsonNode f : json.path( "files" ) ) {
      String path = f.path( "path" ).asText( "" );
      String sha = f.path( "sha256" ).asText( "" );
      boolean known = path.equals( descriptor )
        || path.startsWith( libBase ) && JAR.matcher( path.substring( libBase.length() ) ).matches();
      if ( !known || !sha.matches( "[0-9a-f]{64}" ) || files.put( path, sha ) != null || files.size() > MAX_FILES ) {
        throw new Refused( "the server named a file the connector " + connector + " can't have" );
      }
    }
    if ( !files.containsKey( descriptor ) ) {
      throw new Refused( "the server named no " + ConnectorDescriptor.FILE + " for the connector " + connector );
    }
    return new Listing( plugin, version, connector, Map.copyOf( files ) );
  }

  /**
   * The connector that gives connector type {@code type}, from the cache when it holds the server's files, else fetched
   * from the server and checked.
   *
   * @throws Refused when the server isn't reached over https (and http isn't allowed), names files the connector can't
   *                 have, or a file doesn't have the SHA-256 the server named
   */
  public Fetched fetch( String type ) throws IOException {
    Listing l = list( type );
    Path folder = folder( l );
    if ( complete( folder, l ) ) {
      return new Fetched( l, folder, false );
    }
    Path parent = folder.getParent();
    Files.createDirectories( parent );
    Path work = Files.createTempDirectory( parent, ".fetch-" );
    try {
      Path plugin = work.resolve( l.pluginId() );
      for ( Map.Entry<String, String> f : l.files().entrySet() ) {
        Path to = plugin.resolve( f.getKey() ).normalize();
        if ( !to.startsWith( plugin ) ) {
          throw new Refused( "the server named a file the connector " + l.connectorId() + " can't have" );
        }
        Files.createDirectories( to.getParent() );
        client.download( CONTENT + "?type=" + q( type ) + "&file=" + q( f.getKey() ), to, CustomerDrivers.MAX_BYTES );
        if ( !CustomerDrivers.sha256( to ).equals( f.getValue() ) ) {
          throw new Refused( f.getKey() + " from the server doesn't have the SHA-256 the server named" );
        }
      }
      StringBuilder sums = new StringBuilder();
      l.files().forEach( ( p, sha ) -> sums.append( sha ).append( "  " ).append( p ).append( '\n' ) );
      Files.writeString( plugin.resolve( InstalledFiles.FILE ), sums, StandardCharsets.UTF_8 );
      Files.writeString( plugin.resolve( COMPLETE ), "", StandardCharsets.UTF_8 );
      // a folder left incomplete or changed is replaced; the last part is the plugin id, so it loads as that plugin
      deleteTree( folder );
      move( plugin, folder );
      return new Fetched( l, folder, true );
    } finally {
      deleteTree( work );
    }
  }

  /** The cache folder of a listing: {@code <root>/<server>/<plugin>-<version>-<sums>/<plugin>}. */
  Path folder( Listing l ) {
    StringBuilder sums = new StringBuilder();
    l.files().forEach( ( p, sha ) -> sums.append( sha ).append( "  " ).append( p ).append( '\n' ) );
    String key = l.pluginId() + "-" + l.version() + "-" + hex( sums.toString() ).substring( 0, 16 );
    return cacheRoot.resolve( hex( client.server().toString() ).substring( 0, 16 ) ).resolve( key )
      .resolve( l.pluginId() );
  }

  /** True when the folder was completed and each file still has its SHA-256. */
  static boolean complete( Path folder, Listing l ) throws IOException {
    if ( !Files.isRegularFile( folder.resolve( COMPLETE ), LinkOption.NOFOLLOW_LINKS ) ) {
      return false;
    }
    try {
      Map<String, String> there = InstalledFiles.connectorFiles( folder, l.connectorId() );
      if ( !there.equals( l.files() ) ) {
        return false;
      }
    } catch ( InstalledFiles.Mismatch e ) {
      return false;
    }
    for ( Map.Entry<String, String> f : l.files().entrySet() ) {
      Path p = folder.resolve( f.getKey() );
      if ( !Files.isRegularFile( p, LinkOption.NOFOLLOW_LINKS ) || !CustomerDrivers.sha256( p ).equals( f.getValue() ) ) {
        return false;
      }
    }
    return true;
  }

  private void httpAllowed() throws Refused {
    if ( "http".equalsIgnoreCase( client.server().getScheme() ) && !allowHttp ) {
      throw new Refused( "the server is reached over plain http, and this worker takes connectors only over https; "
        + "allow http on the worker to take them anyway" );
    }
  }

  private static void move( Path from, Path to ) throws IOException {
    Files.createDirectories( to.getParent() );
    try {
      Files.move( from, to, StandardCopyOption.ATOMIC_MOVE );
    } catch ( AtomicMoveNotSupportedException e ) {
      Files.move( from, to );
    }
  }

  private static void deleteTree( Path p ) throws IOException {
    if ( !Files.exists( p, LinkOption.NOFOLLOW_LINKS ) ) {
      return;
    }
    if ( Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) ) {
      try ( var s = Files.list( p ) ) {
        for ( Path c : (Iterable<Path>) s::iterator ) {
          deleteTree( c );
        }
      }
    }
    Files.delete( p );
  }

  private static String hex( String s ) {
    try {
      return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( s.getBytes( StandardCharsets.UTF_8 ) ) );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  private static String q( String s ) {
    return URLEncoder.encode( s, StandardCharsets.UTF_8 );
  }

  /** A listing as a server answers {@link #LIST}. */
  public static Map<String, Object> answer( String pluginId, String version, String connectorId,
                                            Map<String, String> files ) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "plugin", pluginId );
    out.put( "version", version );
    out.put( "connector", connectorId );
    java.util.List<Map<String, String>> list = new java.util.ArrayList<>();
    new TreeMap<>( files ).forEach( ( p, sha ) -> list.add( Map.of( "path", p, "sha256", sha ) ) );
    out.put( "files", list );
    return out;
  }
}
