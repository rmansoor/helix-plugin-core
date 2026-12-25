package org.pentaho.helix.plugins.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.pentaho.helix.plugins.sign.TrustedKeys;
import org.pentaho.helix.plugins.stage.Layout;

/**
 * Where an installation keeps what it needs to read the portal's plugin catalog (CWBA-588), in {@code .plugin-manager/}
 * next to the Plugin Manager's other files, so the server and the command line read the same:
 * <ul>
 *   <li>{@value #CATALOG_KEYS}: the keys catalogs must be signed with, in the trusted-keys format. It ships with the
 *   product, apart from {@code trusted-keys.json} (packages), and never holds the license key.</li>
 *   <li>{@value #LINK}: the portal the installation is linked to, when and by whom.</li>
 *   <li>{@value #LINK_TOKEN}: the portal's server link token, readable by its owner only.</li>
 * </ul>
 * An installation without a link has no catalog: it keeps using package files and bundles.
 */
public final class CatalogFiles {
  public static final String CATALOG_KEYS = "catalog-keys.json";
  public static final String LINK = "portal-link.json";
  public static final String LINK_TOKEN = "portal-link.token";
  /** What a portal API token starts with. */
  public static final String TOKEN_PREFIX = "pdil_";
  private static final ObjectMapper JSON = new ObjectMapper();

  /** The portal an installation is linked to. */
  public record Link( URI portal, Instant linkedAt, String linkedBy ) { }

  private CatalogFiles() {
  }

  /** The catalog keys; none when the file is missing, so every catalog is refused. */
  public static TrustedKeys catalogKeys( Layout layout ) throws IOException {
    Path f = layout.root().resolve( CATALOG_KEYS );
    return Files.isRegularFile( f ) ? TrustedKeys.read( f ) : TrustedKeys.of( List.of() );
  }

  public static Optional<Link> link( Layout layout ) throws IOException {
    Path f = layout.root().resolve( LINK );
    if ( !Files.isRegularFile( f ) ) return Optional.empty();
    JsonNode n = JSON.readTree( Files.readAllBytes( f ) );
    URI portal = portalUri( n.path( "portal" ).asText( "" ) );
    String at = n.path( "linkedAt" ).asText( null );
    return Optional.of( new Link( portal, at == null ? null : Instant.parse( at ), n.path( "linkedBy" ).asText( null ) ) );
  }

  /** The link token. Refused when group or others may read the file, like an ssh key. */
  public static String token( Layout layout ) throws IOException {
    Path f = layout.root().resolve( LINK_TOKEN );
    if ( !Files.isRegularFile( f ) ) {
      throw new IOException( "This installation is linked to the portal but has no " + LINK_TOKEN + ": link it again" );
    }
    if ( posix() ) {
      Set<PosixFilePermission> p = Files.getPosixFilePermissions( f );
      if ( p.stream().anyMatch( x -> x.name().startsWith( "GROUP" ) || x.name().startsWith( "OTHERS" ) ) ) {
        throw new IOException( f + " can be read by other users: chmod 600 it, or link again" );
      }
    }
    return checkToken( Files.readString( f, StandardCharsets.UTF_8 ) );
  }

  /** Links the installation: the portal address, and the token in a file only its owner can read. */
  public static Link writeLink( Layout layout, URI portal, String token, String who, Instant now ) throws IOException {
    URI p = portalUri( portal.toString() );
    String t = checkToken( token );
    Files.createDirectories( layout.root() );
    Path tokenFile = layout.root().resolve( LINK_TOKEN );
    Path tmp = layout.root().resolve( LINK_TOKEN + ".tmp" );
    Files.deleteIfExists( tmp );
    if ( posix() ) {
      Files.createFile( tmp, PosixFilePermissions.asFileAttribute( PosixFilePermissions.fromString( "rw-------" ) ) );
    } else {
      Files.createFile( tmp );
    }
    Files.writeString( tmp, t + "\n", StandardCharsets.UTF_8 );
    Files.move( tmp, tokenFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    ObjectNode n = JSON.createObjectNode();
    n.put( "portal", p.toString() );
    n.put( "linkedAt", now.toString() );
    n.put( "linkedBy", who );
    Path linkTmp = layout.root().resolve( LINK + ".tmp" );
    Files.write( linkTmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes( n ) );
    Files.move( linkTmp, layout.root().resolve( LINK ), StandardCopyOption.REPLACE_EXISTING,
      StandardCopyOption.ATOMIC_MOVE );
    return new Link( p, now, who );
  }

  /** Unlinks: deletes the address and the token. True when there was a link. */
  public static boolean unlink( Layout layout ) throws IOException {
    boolean a = Files.deleteIfExists( layout.root().resolve( LINK_TOKEN ) );
    boolean b = Files.deleteIfExists( layout.root().resolve( LINK ) );
    return a || b;
  }

  /** A portal address: https, or http to this computer only; no user info, query or fragment. */
  public static URI portalUri( String text ) throws IOException {
    URI u;
    try {
      u = URI.create( text.trim().replaceAll( "/+$", "" ) );
    } catch ( IllegalArgumentException e ) {
      throw new IOException( "\"" + text + "\" is not a portal address" );
    }
    boolean local = "localhost".equals( u.getHost() ) || "127.0.0.1".equals( u.getHost() );
    if ( u.getHost() == null || u.getUserInfo() != null || u.getQuery() != null || u.getFragment() != null
      || !( "https".equals( u.getScheme() ) || ( "http".equals( u.getScheme() ) && local ) ) ) {
      throw new IOException( "The portal address must be https://host[/path] (http only to this computer): " + text );
    }
    return u;
  }

  static String checkToken( String token ) throws IOException {
    String t = token == null ? "" : token.trim();
    if ( !t.startsWith( TOKEN_PREFIX ) || t.length() > 100 || !t.matches( "[A-Za-z0-9_-]+" ) ) {
      throw new IOException( "That isn't a portal API token (they start with " + TOKEN_PREFIX + "); create a server"
        + " link token under API tokens in the portal" );
    }
    return t;
  }

  private static boolean posix() {
    return FileSystems.getDefault().supportedFileAttributeViews().contains( "posix" );
  }
}
