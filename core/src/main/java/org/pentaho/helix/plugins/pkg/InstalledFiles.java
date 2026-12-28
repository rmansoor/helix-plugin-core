/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;

/**
 * The checksums of an installed plugin's files (CWBA-799), kept in the plugin's own folder as {@value #FILE} so they move
 * with it on upgrade, rollback and removal. Written when a package is staged, from the package's checked
 * {@code SHA256SUMS}: one line per file of the installed part, {@code <sha256 hex>  <path>}, the path relative to the
 * plugin folder, sorted, {@code \n} line ends.
 *
 * <p>A worker that loads a server's connectors from the server's folder (the bundled Tray worker) uses them to load only
 * the files the package installed: {@link #copyConnector} copies a connector's {@code connector.json} and
 * {@code lib/*.jar} to the worker's own folder, checking each, so a file changed after the check is never loaded.
 */
public final class InstalledFiles {

  /** The file in the plugin folder. A package may not carry a file of that name. */
  public static final String FILE = ".helix-files.sha256";

  /** The largest checksums file read. */
  static final int MAX_BYTES = 4 * 1024 * 1024;

  private static final Pattern LINE = Pattern.compile( "([0-9a-f]{64})  (\\S(?:.*\\S)?)" );
  private static final Pattern CONNECTOR_ID = Pattern.compile( "[a-z0-9][a-z0-9._-]{0,63}" );

  private InstalledFiles() {
  }

  /** A connector's files don't match what its package installed; the message names the file, never its content. */
  public static final class Mismatch extends Exception {
    private static final long serialVersionUID = 1L;

    public Mismatch( String message ) {
      super( message );
    }
  }

  /**
   * Writes {@value #FILE} into {@code folder}, the unpacked {@code part} of a package with these checksums.
   *
   * @throws PackageRefusedException when the package itself carries a file of that name
   */
  public static void write( Path folder, Map<String, String> packageSums, String part )
    throws IOException, PackageRefusedException {
    Path out = folder.resolve( FILE );
    if ( Files.exists( out, LinkOption.NOFOLLOW_LINKS ) ) {
      throw new PackageRefusedException( org.pentaho.helix.plugins.Refusal.Reason.UNSAFE_PATH,
        part + "/" + FILE + " is a name the plugin manager keeps for itself" );
    }
    String prefix = part + "/";
    StringBuilder b = new StringBuilder();
    new TreeMap<>( packageSums ).forEach( ( path, sha ) -> {
      if ( path.startsWith( prefix ) && path.length() > prefix.length() ) {
        b.append( sha ).append( "  " ).append( path.substring( prefix.length() ) ).append( '\n' );
      }
    } );
    Files.writeString( out, b, StandardCharsets.UTF_8 );
  }

  /**
   * The checksums of the plugin installed in {@code pluginFolder}, by path; empty when it has none (copied in by hand,
   * or installed before CWBA-799).
   *
   * @throws IOException when the file can't be read or isn't in the format
   */
  public static Optional<Map<String, String>> read( Path pluginFolder ) throws IOException {
    Path f = pluginFolder.resolve( FILE );
    if ( !Files.exists( f, LinkOption.NOFOLLOW_LINKS ) ) {
      return Optional.empty();
    }
    if ( !Files.isRegularFile( f, LinkOption.NOFOLLOW_LINKS ) || Files.size( f ) > MAX_BYTES ) {
      throw new IOException( FILE + " isn't a plain file of at most " + MAX_BYTES / 1024 + " KB" );
    }
    Map<String, String> out = new TreeMap<>();
    for ( String line : Files.readAllLines( f, StandardCharsets.UTF_8 ) ) {
      if ( line.isEmpty() ) {
        continue;
      }
      var m = LINE.matcher( line );
      if ( !m.matches() || out.put( m.group( 2 ), m.group( 1 ) ) != null ) {
        throw new IOException( FILE + " has a line that isn't in the format, or a path twice" );
      }
    }
    return Optional.of( out );
  }

  /**
   * The files of connector {@code id} in the installed plugin in {@code pluginFolder} with their SHA-256, by path relative
   * to the plugin folder: its {@code connector.json} and the {@code *.jar} files of its {@code lib/}, as the plugin's
   * {@value #FILE} lists them (CWBA-802: what a server gives a worker). {@code lib/} must hold exactly the jars listed.
   * The files' content isn't read here; {@link #copyConnector} and a worker that fetches them check it.
   *
   * @throws Mismatch when the plugin has no checksums, or a file is missing or extra
   */
  public static Map<String, String> connectorFiles( Path pluginFolder, String id ) throws IOException, Mismatch {
    if ( !CONNECTOR_ID.matcher( id ).matches() ) {
      throw new Mismatch( "the connector folder " + id + " isn't a connector id" );
    }
    Map<String, String> sums = read( pluginFolder ).orElseThrow( () -> new Mismatch( "its plugin has no " + FILE
      + " (installed by hand or before checksums were kept); install the plugin again with the plugin manager" ) );
    String base = ConnectorDescriptor.FOLDER + "/" + id + "/";
    String libBase = base + ConnectorDescriptor.LIB + "/";
    Map<String, String> wanted = new TreeMap<>();
    sums.forEach( ( path, sha ) -> {
      if ( path.equals( base + ConnectorDescriptor.FILE )
        || path.startsWith( libBase ) && path.endsWith( ".jar" ) && path.indexOf( '/', libBase.length() ) < 0 ) {
        wanted.put( path, sha );
      }
    } );
    if ( !wanted.containsKey( base + ConnectorDescriptor.FILE ) ) {
      throw new Mismatch( base + ConnectorDescriptor.FILE + " isn't one the plugin's package installed" );
    }
    // the jars there now: exactly those listed, so an extra jar is never put on the connector's class path
    TreeSet<String> present = new TreeSet<>();
    Path lib = pluginFolder.resolve( base + ConnectorDescriptor.LIB );
    if ( Files.isDirectory( lib, LinkOption.NOFOLLOW_LINKS ) ) {
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( lib, "*.jar" ) ) {
        for ( Path p : s ) {
          present.add( libBase + p.getFileName() );
        }
      }
    }
    TreeSet<String> listed = new TreeSet<>( wanted.keySet() );
    listed.remove( base + ConnectorDescriptor.FILE );
    if ( !present.equals( listed ) ) {
      TreeSet<String> extra = new TreeSet<>( present );
      extra.removeAll( listed );
      TreeSet<String> missing = new TreeSet<>( listed );
      missing.removeAll( present );
      throw new Mismatch( !extra.isEmpty() ? extra.first() + " isn't one the plugin's package installed"
        : missing.first() + " is missing" );
    }
    return wanted;
  }

  /** The folder of connector {@code id} in a plugin, relative to the plugin folder, ending in {@code /}. */
  public static String connectorBase( String id ) {
    return ConnectorDescriptor.FOLDER + "/" + id + "/";
  }

  /**
   * Copies connector {@code id} of the installed plugin in {@code pluginFolder} to
   * {@code target/connectors/<id>/}: its {@code connector.json} and the {@code *.jar} files of its {@code lib/},
   * nothing else. Each must be a plain file listed in the plugin's {@value #FILE} with the same SHA-256, and
   * {@code lib/} must hold exactly the jars listed. Nothing is left in the target when a check fails.
   *
   * @throws Mismatch when the plugin has no checksums, or a file is missing, extra, not a plain file or changed
   */
  public static void copyConnector( Path pluginFolder, String id, Path target ) throws IOException, Mismatch {
    Map<String, String> wanted = connectorFiles( pluginFolder, id );
    String base = connectorBase( id );
    Path dest = target.resolve( base ).normalize();
    if ( !dest.startsWith( target.normalize() ) ) {
      throw new Mismatch( "the connector folder " + id + " isn't a connector id" );
    }
    deleteTree( dest );
    boolean done = false;
    try {
      for ( Map.Entry<String, String> e : wanted.entrySet() ) {
        copyChecked( pluginFolder.resolve( e.getKey() ), target.resolve( e.getKey() ), e.getKey(), e.getValue() );
      }
      done = true;
    } finally {
      if ( !done ) {
        deleteTree( dest );
      }
    }
  }

  private static void copyChecked( Path from, Path to, String name, String sha ) throws IOException, Mismatch {
    if ( !Files.isRegularFile( from, LinkOption.NOFOLLOW_LINKS ) ) {
      throw new Mismatch( name + " isn't a plain file" );
    }
    Files.createDirectories( to.getParent() );
    MessageDigest md;
    try {
      md = MessageDigest.getInstance( "SHA-256" );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
    try ( InputStream in = new DigestInputStream( Files.newInputStream( from, LinkOption.NOFOLLOW_LINKS ), md );
          OutputStream out = Files.newOutputStream( to ) ) {
      in.transferTo( out );
    }
    if ( !HexFormat.of().formatHex( md.digest() ).equals( sha ) ) {
      throw new Mismatch( name + " changed since the plugin was installed" );
    }
  }

  private static void deleteTree( Path p ) throws IOException {
    if ( !Files.exists( p, LinkOption.NOFOLLOW_LINKS ) ) {
      return;
    }
    if ( Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) ) {
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( p ) ) {
        for ( Path c : s ) {
          deleteTree( c );
        }
      }
    }
    Files.delete( p );
  }
}
