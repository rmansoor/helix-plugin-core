package org.pentaho.helix.plugins.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;

/**
 * Reads the plugin catalog and plugin packages from the license portal (CWDI-358) with a server link token. The token
 * goes to the portal only, never to the download host: package links are short-lived signed links that need none.
 */
public final class PortalClient {
  public static final String CATALOG = "/api/v1/plugins/catalog.json";
  public static final String SIGNATURE_HEADER = "X-Catalog-Signature";
  /** The only portal paths a catalog's {@code download} may name. */
  static final String PACKAGES = "/api/v1/plugins/packages/";
  private static final ObjectMapper JSON = new ObjectMapper();

  private final URI portal;
  private final String token;
  private final HttpClient http;

  public PortalClient( URI portal, String token ) {
    this( portal, token, HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 15 ) )
      .followRedirects( HttpClient.Redirect.NEVER ).build() );
  }

  PortalClient( URI portal, String token, HttpClient http ) {
    this.portal = portal;
    this.token = token;
    this.http = http;
  }

  /** The catalog's bytes and their signature, as the portal sent them; check them with {@link PluginCatalog#read}. */
  public record Fetched( byte[] json, byte[] signature ) { }

  public Fetched catalog() throws IOException {
    HttpResponse<byte[]> r = send( get( CATALOG ).header( "Accept", "application/json" ).build() );
    if ( r.statusCode() != 200 ) throw portalError( r );
    String sig = r.headers().firstValue( SIGNATURE_HEADER ).orElse( "" );
    return new Fetched( r.body(), sig.getBytes( StandardCharsets.US_ASCII ) );
  }

  /**
   * Downloads a version's package to {@code target} and checks it is the one the catalog names: its size limit and
   * SHA-256. The package's own signature is checked when it is staged, as for any package file.
   */
  public void download( PluginCatalog.Entry entry, Path target, long maxBytes ) throws IOException,
    PackageRefusedException {
    if ( entry.download() == null || !entry.download().startsWith( PACKAGES )
      || !entry.download().substring( PACKAGES.length() ).matches( "\\d{1,19}" ) ) {
      throw new IOException( entry.pluginId() + " " + entry.version() + " has no download in the catalog"
        + ( entry.withdrawn() ? " (withdrawn)" : "" ) );
    }
    HttpResponse<byte[]> r = send( get( entry.download() ).header( "Accept", "application/json" ).build() );
    if ( r.statusCode() != 200 ) throw portalError( r );
    URI link = URI.create( JSON.readTree( r.body() ).path( "url" ).asText( "" ) );
    boolean local = "localhost".equals( link.getHost() ) || "127.0.0.1".equals( link.getHost() );
    if ( link.getHost() == null || !( "https".equals( link.getScheme() ) || ( local && "http".equals( link.getScheme() ) ) ) ) {
      throw new IOException( "The portal gave a download link that isn't https" );
    }
    HttpResponse<InputStream> d;
    try {
      d = http.send( HttpRequest.newBuilder( link ).timeout( Duration.ofMinutes( 10 ) ).GET().build(),
        HttpResponse.BodyHandlers.ofInputStream() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted", e );
    }
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance( "SHA-256" );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
    boolean complete = false;
    try ( InputStream in = d.body(); OutputStream out = Files.newOutputStream( target ) ) {
      if ( d.statusCode() != 200 ) throw new IOException( "The package download answered HTTP " + d.statusCode() );
      byte[] buffer = new byte[ 65536 ];
      long total = 0;
      for ( int n; ( n = in.read( buffer ) ) > 0; ) {
        total += n;
        if ( total > maxBytes ) {
          throw new PackageRefusedException( Reason.TOO_LARGE, entry.pluginId() + " " + entry.version()
            + " is larger than " + maxBytes + " bytes" );
        }
        digest.update( buffer, 0, n );
        out.write( buffer, 0, n );
      }
      complete = true;
    } finally {
      // a partial or refused download never stays behind
      if ( !complete ) Files.deleteIfExists( target );
    }
    String sha = HexFormat.of().formatHex( digest.digest() );
    if ( !sha.equals( entry.sha256() ) ) {
      Files.deleteIfExists( target );
      throw new PackageRefusedException( Reason.BAD_CHECKSUM, "The downloaded " + entry.pluginId() + " "
        + entry.version() + " isn't the package the catalog names (SHA-256 " + sha + ", the catalog says "
        + entry.sha256() + ")" );
    }
  }

  private HttpRequest.Builder get( String path ) {
    return HttpRequest.newBuilder( URI.create( portal + path ) ).timeout( Duration.ofSeconds( 60 ) )
      .header( "Authorization", "Bearer " + token ).GET();
  }

  private HttpResponse<byte[]> send( HttpRequest request ) throws IOException {
    try {
      return http.send( request, HttpResponse.BodyHandlers.ofByteArray() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted", e );
    }
  }

  /** The portal's own message when it sends one. */
  private IOException portalError( HttpResponse<byte[]> r ) {
    String message = null;
    try {
      JsonNode n = JSON.readTree( r.body() );
      message = n == null ? null : n.path( "error" ).asText( null );
    } catch ( IOException | RuntimeException ignored ) {
      // not JSON
    }
    String hint = switch ( r.statusCode() ) {
      case 401 -> "the portal refused the link token (revoked, expired or wrong): link again with a new server link"
        + " token";
      case 403 -> "the portal refused this token";
      case 404 -> "the portal has no such package now, or the license or trial that downloads it has ended";
      case 503 -> "the portal can't serve the catalog right now";
      default -> "the portal answered HTTP " + r.statusCode();
    };
    return new IOException( message == null ? hint : hint + ": " + message );
  }
}
