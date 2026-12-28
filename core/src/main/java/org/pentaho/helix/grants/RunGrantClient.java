/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.grants;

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
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * A worker's side of a run grant (CWBA-624d): what a plugin on a Tray or Carte worker uses to call the Helix server for
 * the run it belongs to. It has no Kettle dependency; Kettle plugins make one per run from the run's variables
 * ({@code HELIX_RUN_GRANT}, {@code HELIX_SERVER_URL}) and keep it for that run only.
 *
 * <p>On first use it makes an Ed25519 key pair for the run and binds the grant to its public key
 * ({@code POST api/grants/v1/bind}). Binding consumes the grant: the server refuses a second bind, so the grant is
 * worth nothing once this run has it. Every later call is signed with the run's key (see {@link GrantSignatures}).
 * The grant, the key and the answers are never logged; {@link #toString()} names the server only.
 */
public final class RunGrantClient {

  public static final String API = "api/grants/v1/";
  public static final String BIND = API + "bind";
  public static final String RENEW = API + "renew";
  static final Duration TIMEOUT = Duration.ofSeconds( 30 );
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final SecureRandom RANDOM = new SecureRandom();

  private final URI server;
  private final HttpClient http;
  private final Clock clock;
  private String grant;
  private KeyPair key;
  private String grantId;

  public RunGrantClient( String server, String grant ) {
    this( server, grant, HttpClient.newBuilder().connectTimeout( TIMEOUT )
      .followRedirects( HttpClient.Redirect.NEVER ).build(), Clock.systemUTC() );
  }

  public RunGrantClient( String server, String grant, HttpClient http, Clock clock ) {
    this.server = base( server );
    this.grant = Objects.requireNonNull( grant, "grant" );
    if ( grant.isBlank() ) {
      throw new IllegalArgumentException( "no grant" );
    }
    this.http = http;
    this.clock = clock;
  }

  static URI base( String server ) {
    if ( server == null || server.isBlank() ) {
      throw new IllegalArgumentException( "no server URL" );
    }
    URI u = URI.create( server.endsWith( "/" ) ? server : server + "/" );
    if ( !"http".equalsIgnoreCase( u.getScheme() ) && !"https".equalsIgnoreCase( u.getScheme() ) ) {
      throw new IllegalArgumentException( "the server URL must be http or https" );
    }
    if ( u.getRawUserInfo() != null ) {
      throw new IllegalArgumentException( "the server URL must not carry a user" );
    }
    return u;
  }

  /** The server's base URL. */
  public URI server() {
    return server;
  }

  /** The server refused a call: its status and its safe reason. */
  public static final class Refused extends IOException {
    private final int status;
    private final String code;

    public Refused( int status, String code, String message ) {
      super( message );
      this.status = status;
      this.code = code;
    }

    public int status() {
      return status;
    }

    /** The server's code ({@code GRANT}, {@code NOT_COVERED}, {@code SERVER_ONLY}, …), or null. */
    public String code() {
      return code;
    }
  }

  /** Binds the grant to this run's key, once; later calls do nothing. */
  public synchronized void bind() throws IOException {
    if ( grantId != null ) {
      return;
    }
    if ( grant == null ) {
      throw new Refused( 401, "GRANT", "this run's grant can't be used" );
    }
    try {
      KeyPairGenerator g = KeyPairGenerator.getInstance( GrantSignatures.ALGORITHM );
      key = g.generateKeyPair();
    } catch ( GeneralSecurityException e ) {
      throw new IOException( "Ed25519 isn't available", e );
    }
    byte[] body = JSON.writeValueAsBytes( Map.of( "publicKey", GrantSignatures.encodeKey( key.getPublic() ) ) );
    HttpRequest.Builder req = request( BIND, body ).header( GrantSignatures.GRANT_HEADER, grant );
    // the grant goes once: whatever the answer, this client never sends it again
    grant = null;
    HttpResponse<String> res = send( req.build() );
    JsonNode answer = parse( res.body() );
    if ( res.statusCode() != 200 || answer == null || !answer.path( "grantId" ).isTextual() ) {
      key = null;
      throw refused( res.statusCode(), answer );
    }
    grantId = answer.get( "grantId" ).asText();
  }

  /** A signed POST of a JSON body to a path under the server, after binding. */
  public HttpResponse<String> post( String path, byte[] body ) throws IOException {
    bind();
    return send( request( path, body ).build() );
  }

  /**
   * Signs a request the caller builds itself, after binding: for streamed bodies use
   * {@link GrantSignatures#unsigned(long)} as the body hash, for others {@link GrantSignatures#bodyHash(byte[])}.
   */
  public HttpRequest.Builder sign( HttpRequest.Builder builder, String method, URI uri, String bodyHash )
    throws IOException {
    bind();
    return signed( builder, method, uri, bodyHash ).header( GrantSignatures.GRANT_ID_HEADER, grantId );
  }

  /**
   * A signed GET of a file under the server (path with its query), written to {@code target}: at most
   * {@code maxBytes}, else the file is deleted and the call fails. Anything but 200 is {@link Refused}.
   */
  public void download( String path, Path target, long maxBytes ) throws IOException {
    bind();
    URI uri = server.resolve( path );
    HttpRequest.Builder b = HttpRequest.newBuilder( uri ).timeout( Duration.ofMinutes( 10 ) ).GET()
      .header( "Accept", "application/octet-stream" );
    HttpRequest req = sign( b, "GET", uri, GrantSignatures.bodyHash( new byte[ 0 ] ) ).build();
    HttpResponse<InputStream> res;
    try {
      res = http.send( req, HttpResponse.BodyHandlers.ofInputStream() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted", e );
    }
    try ( InputStream in = res.body() ) {
      if ( res.statusCode() != 200 ) {
        byte[] head = in.readNBytes( 64 * 1024 );
        throw refused( res.statusCode(), parse( new String( head, StandardCharsets.UTF_8 ) ) );
      }
      try ( OutputStream out = Files.newOutputStream( target ) ) {
        byte[] buf = new byte[ 64 * 1024 ];
        long total = 0;
        for ( int n; ( n = in.read( buf ) ) > 0; ) {
          total += n;
          if ( total > maxBytes ) {
            throw new IOException( "the file is larger than " + maxBytes + " bytes" );
          }
          out.write( buf, 0, n );
        }
      } catch ( IOException e ) {
        Files.deleteIfExists( target );
        throw e;
      }
    }
  }

  /** Extends the grant while the run is active; the server decides by how much. */
  public void renew() throws IOException {
    HttpResponse<String> res = post( RENEW, "{}".getBytes( StandardCharsets.UTF_8 ) );
    if ( res.statusCode() != 200 ) {
      throw refused( res.statusCode(), parse( res.body() ) );
    }
  }

  /** Throws {@link Refused} for an answer that isn't 2xx, with the server's code and message. */
  public static void check( HttpResponse<String> res ) throws Refused {
    if ( res.statusCode() / 100 != 2 ) {
      throw refused( res.statusCode(), parse( res.body() ) );
    }
  }

  private HttpRequest.Builder request( String path, byte[] body ) throws IOException {
    URI uri = server.resolve( path );
    HttpRequest.Builder b = HttpRequest.newBuilder( uri ).timeout( TIMEOUT )
      .header( "Content-Type", "application/json" ).header( "Accept", "application/json" )
      .POST( HttpRequest.BodyPublishers.ofByteArray( body ) );
    signed( b, "POST", uri, GrantSignatures.bodyHash( body ) );
    if ( grantId != null ) {
      b.header( GrantSignatures.GRANT_ID_HEADER, grantId );
    }
    return b;
  }

  private HttpRequest.Builder signed( HttpRequest.Builder b, String method, URI uri, String bodyHash )
    throws IOException {
    long t = clock.millis() / 1000;
    byte[] n = new byte[ 18 ];
    RANDOM.nextBytes( n );
    String nonce = GrantSignatures.b64( n );
    try {
      byte[] sig = GrantSignatures.sign( key.getPrivate(),
        GrantSignatures.canonical( method, uri.getRawPath(), uri.getRawQuery(), t, nonce, bodyHash ) );
      return b.header( GrantSignatures.SIGNATURE_HEADER, GrantSignatures.header( t, nonce, sig ) );
    } catch ( GeneralSecurityException e ) {
      throw new IOException( "the call can't be signed", e );
    }
  }

  private HttpResponse<String> send( HttpRequest req ) throws IOException {
    try {
      return http.send( req, HttpResponse.BodyHandlers.ofString() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted", e );
    }
  }

  private static JsonNode parse( String body ) {
    try {
      return body == null || body.isBlank() ? null : JSON.readTree( body );
    } catch ( IOException e ) {
      return null;
    }
  }

  private static Refused refused( int status, JsonNode answer ) {
    String code = answer != null && answer.path( "code" ).isTextual() ? answer.get( "code" ).asText() : null;
    String message = answer != null && answer.path( "message" ).isTextual() ? answer.get( "message" ).asText()
      : "the server answered " + status;
    return new Refused( status, code, message );
  }

  @Override
  public String toString() {
    return "RunGrantClient[" + server + "]";
  }
}
