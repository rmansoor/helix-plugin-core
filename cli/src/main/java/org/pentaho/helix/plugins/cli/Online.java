/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.pentaho.helix.plugins.Refusal;

/**
 * {@code helix-plugins --url}: online mode (CWBA-565). Talks to a running server's Plugin Manager API as a script
 * account with a Plugin Manager token, made in Administration > Plugins > Tokens for scripts. Changes are staged on
 * the server and apply at its next start; {@code apply} is offline only.
 * <p>
 * The token comes from {@code --token-file} (which, like an ssh key, must not be readable by group or others) or the
 * {@code HELIX_PLUGINS_TOKEN} environment variable; never from the command line, where other users could see it.
 * Plain HTTP is refused except to this computer, unless {@code --allow-http}.
 */
final class Online {

  static final String TOKEN_ENV = "HELIX_PLUGINS_TOKEN";
  static final String TOKEN_PREFIX = "hpm_";
  static final String API = "/api/plugin-manager/v1";

  private static final ObjectMapper JSON = new ObjectMapper();

  /** Where and as whom. */
  record Connection( URI base, String account, String token ) {
    @Override
    public String toString() {
      return account + " at " + base; // never the token
    }
  }

  /** The connection from the options and environment; refuses what would leak the token. */
  static Connection connect( Main.Args a, Map<String, String> env ) throws IOException {
    if ( a.server != null || a.pdi != null ) {
      throw new IllegalArgumentException( "--url talks to a running server; leave out --server and --pdi" );
    }
    if ( a.account == null || !a.account.matches( "[a-z][a-z0-9-]{1,39}" ) ) {
      throw new IllegalArgumentException( "--url needs --account <script account> (lower-case letters, digits and "
        + "-, as made in Administration > Plugins > Tokens for scripts)" );
    }
    URI base = base( a.url, a.allowHttp );
    String token;
    if ( a.tokenFile != null ) {
      token = readTokenFile( Path.of( a.tokenFile ) );
    } else if ( env.get( TOKEN_ENV ) != null && !env.get( TOKEN_ENV ).isBlank() ) {
      token = env.get( TOKEN_ENV ).trim();
    } else {
      throw new IllegalArgumentException( "--url needs a token: --token-file <file> or " + TOKEN_ENV );
    }
    if ( !token.startsWith( TOKEN_PREFIX ) || token.chars().anyMatch( c -> c <= ' ' ) ) {
      throw new IllegalArgumentException( "that is not a Plugin Manager token (they start with " + TOKEN_PREFIX
        + ")" );
    }
    return new Connection( base, a.account, token );
  }

  static URI base( String url, boolean allowHttp ) {
    URI u;
    try {
      u = URI.create( url.endsWith( "/" ) ? url.substring( 0, url.length() - 1 ) : url );
    } catch ( IllegalArgumentException e ) {
      throw new IllegalArgumentException( "--url " + url + " is not an address" );
    }
    if ( u.getHost() == null || u.getUserInfo() != null || u.getQuery() != null || u.getFragment() != null
      || !( "https".equals( u.getScheme() ) || "http".equals( u.getScheme() ) ) ) {
      throw new IllegalArgumentException( "--url takes the server's address, such as https://helix.example.com/pentaho" );
    }
    if ( "http".equals( u.getScheme() ) && !allowHttp && !loopback( u.getHost() ) ) {
      throw new IllegalArgumentException( "--url " + url + " is plain HTTP, which would send the token unencrypted. "
        + "Use https, or add --allow-http on a network you trust" );
    }
    return u;
  }

  private static boolean loopback( String host ) {
    try {
      return InetAddress.getByName( host ).isLoopbackAddress();
    } catch ( UnknownHostException e ) {
      return false;
    }
  }

  /** The token in a file only its owner can read (where the file system says). */
  static String readTokenFile( Path f ) throws IOException {
    if ( !Files.isRegularFile( f ) ) {
      throw new IllegalArgumentException( "--token-file " + f + " is not a file" );
    }
    try {
      Set<PosixFilePermission> p = Files.getPosixFilePermissions( f, LinkOption.NOFOLLOW_LINKS );
      for ( PosixFilePermission x : p ) {
        if ( x.name().startsWith( "GROUP_" ) || x.name().startsWith( "OTHERS_" ) ) {
          throw new IllegalArgumentException( "--token-file " + f + " can be used by others than you; make it "
            + "yours only (chmod 600 " + f + ")" );
        }
      }
    } catch ( UnsupportedOperationException e ) {
      // no POSIX permissions here (Windows): the file's ACL is up to its owner
    }
    String s = Files.readString( f, StandardCharsets.UTF_8 ).trim();
    if ( s.isEmpty() ) {
      throw new IllegalArgumentException( "--token-file " + f + " is empty" );
    }
    return s;
  }

  private final Connection c;
  private final HttpClient http;

  Online( Connection c ) {
    this.c = c;
    CookieManager cookies = new CookieManager( null, CookiePolicy.ACCEPT_ORIGINAL_SERVER );
    this.http = HttpClient.newBuilder().cookieHandler( cookies ).followRedirects( HttpClient.Redirect.NEVER )
      .connectTimeout( Duration.ofSeconds( 20 ) ).build();
  }

  // ---- commands ----

  int run( String command, Main.Args a, Main.Report r, Main.Asker ask ) throws IOException, Main.Refused {
    r.json.put( "server", c.base().toString() );
    r.json.put( "account", c.account() );
    return switch ( command ) {
      case "list" -> list( r );
      case "status", "plan" -> {
        if ( a.words.size() > 1 ) {
          throw new IllegalArgumentException( "plan <plugins.yaml> works on the installation's folders: use --server" );
        }
        yield status( r );
      }
      case "verify" -> verify( r, Main.file( a ) );
      case "install", "upgrade" -> stage( r, a, command, ask );
      case "remove" -> remove( r, a, ask );
      case "rollback" -> rollback( r, a, ask );
      case "cancel" -> cancel( r, Main.id( a ) );
      case "apply" -> throw new Main.Refused( Main.ERROR, "apply is offline only. On a running server, waiting "
        + "changes apply at its next start" );
      default -> throw new IllegalArgumentException( "unknown command " + command );
    };
  }

  private JsonNode installed() throws IOException, Main.Refused {
    return json( call( "GET", "/installed", null, null, Map.of() ) );
  }

  private int list( Main.Report r ) throws IOException, Main.Refused {
    JsonNode body = installed();
    ArrayNode plugins = r.json.putArray( "plugins" );
    for ( JsonNode p : body.path( "plugins" ) ) {
      plugins.add( p );
      r.line( String.format( "%-32s %-12s %-15s %s", p.path( "id" ).asText(), p.path( "version" ).asText( "-" ),
        p.path( "status" ).asText(), p.path( "name" ).asText() ) );
    }
    pendingInto( body, r );
    return Main.DONE;
  }

  private int status( Main.Report r ) throws IOException, Main.Refused {
    JsonNode body = installed();
    int waiting = pendingInto( body, r );
    boolean restart = body.path( "restartNeeded" ).asBoolean( false );
    r.json.put( "restartNeeded", restart );
    if ( waiting == 0 && !restart ) {
      r.line( "Nothing waiting for the next start." );
      return Main.NOTHING_TO_DO;
    }
    if ( waiting == 0 ) {
      r.line( "The server needs a restart for changes made earlier." );
    }
    return Main.DONE;
  }

  private static int pendingInto( JsonNode body, Main.Report r ) {
    ArrayNode pending = r.json.putArray( "pending" );
    for ( JsonNode p : body.path( "pending" ) ) {
      pending.add( p );
      r.line( "waiting: " + p.path( "action" ).asText() + " " + p.path( "id" ).asText()
        + ( p.path( "version" ).isTextual() ? " " + p.path( "version" ).asText() : "" ) + " (by "
        + p.path( "stagedBy" ).asText( "?" ) + ", " + p.path( "stagedAt" ).asText( "?" ) + ")" );
    }
    return pending.size();
  }

  private JsonNode check( Main.Report r, Path f ) throws IOException, Main.Refused {
    JsonNode p = json( upload( "/check", f ) );
    r.json.put( "id", p.path( "id" ).asText() );
    r.json.put( "version", p.path( "version" ).asText() );
    r.json.put( "sha256", p.path( "sha256" ).asText( null ) );
    r.json.put( "signedBy", p.path( "signedBy" ).asText( null ) );
    p.path( "warnings" ).forEach( w -> r.warning( w.asText() ) );
    return p;
  }

  private int verify( Main.Report r, String file ) throws IOException, Main.Refused {
    JsonNode p = check( r, packageFile( file ) );
    r.line( p.path( "id" ).asText() + " " + p.path( "version" ).asText() + " can be installed on the server ("
      + p.path( "action" ).asText() + ( p.path( "signedBy" ).isTextual() ? ", signed by "
      + p.path( "signedBy" ).asText() : ", unsigned" ) + ")" );
    return Main.DONE;
  }

  private int stage( Main.Report r, Main.Args a, String action, Main.Asker ask ) throws IOException, Main.Refused {
    Path f = packageFile( Main.file( a ) );
    JsonNode p = check( r, f );
    String id = p.path( "id" ).asText();
    String change = p.path( "from" ).isTextual() ? p.path( "from" ).asText() + " -> " + p.path( "version" ).asText()
      : "new, " + p.path( "version" ).asText();
    ask.confirm( action + " " + id + " (" + change + ") on " + c.base().getHost() + " at its next start?" );
    JsonNode s = json( upload( "/" + action, f ) );
    r.json.put( "staged", action );
    r.line( "Staged on the server: " + action + " " + s.path( "id" ).asText( id ) + " "
      + s.path( "version" ).asText() + ". It applies at the server's next start." );
    return Main.RESTART_NEEDED;
  }

  private int remove( Main.Report r, Main.Args a, Main.Asker ask ) throws IOException, Main.Refused {
    String id = Main.id( a );
    if ( a.removeData ) {
      ask.confirmTyped( id, "Type the plugin id (" + id + ") to remove it with its data on " + c.base().getHost()
        + ":" );
    } else {
      ask.confirm( "remove " + id + " on " + c.base().getHost() + " at its next start? Its data folders are kept." );
    }
    ObjectNode body = JSON.createObjectNode().put( "removeData", a.removeData ).put( "confirm", a.removeData ? id
      : "" );
    json( call( "POST", "/plugins/" + segment( id ) + "/remove", JSON.writeValueAsBytes( body ), "application/json",
      Map.of() ) );
    r.json.put( "staged", "remove" );
    r.line( "Staged on the server: remove " + id + ( a.removeData ? " with its data" : "" )
      + ". It applies at the server's next start." );
    return Main.RESTART_NEEDED;
  }

  private int rollback( Main.Report r, Main.Args a, Main.Asker ask ) throws IOException, Main.Refused {
    String id = Main.id( a );
    ask.confirm( "put the kept previous version of " + id + " back on " + c.base().getHost() + " at its next start?" );
    JsonNode s = json( call( "POST", "/plugins/" + segment( id ) + "/rollback", null, null, Map.of() ) );
    r.json.put( "staged", "rollback" );
    r.line( "Staged on the server: roll back " + id + ( s.path( "version" ).isTextual() ? " to "
      + s.path( "version" ).asText() : "" ) + ". It applies at the server's next start." );
    return Main.RESTART_NEEDED;
  }

  private int cancel( Main.Report r, String id ) throws IOException, Main.Refused {
    HttpResponse<byte[]> res = send( "DELETE", "/pending/" + segment( id ), null, null, Map.of() );
    if ( res.statusCode() == 404 ) {
      r.line( "No change of " + id + " is waiting." );
      return Main.NOTHING_TO_DO;
    }
    ok( res );
    r.line( "Cancelled the waiting change of " + id + "." );
    return Main.DONE;
  }

  // ---- HTTP ----

  private static Path packageFile( String file ) {
    Path f = Path.of( file );
    if ( !Files.isRegularFile( f ) ) {
      throw new IllegalArgumentException( file + " is not a file" );
    }
    return f;
  }

  private static String segment( String id ) {
    if ( !id.matches( "[a-z][a-z0-9-]{1,63}" ) ) {
      throw new IllegalArgumentException( id + " is not a plugin id" );
    }
    return id;
  }

  private HttpResponse<byte[]> upload( String path, Path f ) throws IOException, Main.Refused {
    String boundary = "helix-" + UUID.randomUUID();
    String name = f.getFileName().toString().replaceAll( "[\"\\r\\n\\\\]", "_" );
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    body.writeBytes( ( "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
      + "\"\r\nContent-Type: application/octet-stream\r\n\r\n" ).getBytes( StandardCharsets.UTF_8 ) );
    body.writeBytes( Files.readAllBytes( f ) );
    body.writeBytes( ( "\r\n--" + boundary + "--\r\n" ).getBytes( StandardCharsets.UTF_8 ) );
    return call( "POST", path, body.toByteArray(), "multipart/form-data; boundary=" + boundary, Map.of() );
  }

  private HttpResponse<byte[]> call( String method, String path, byte[] body, String type, Map<String, String> h )
    throws IOException, Main.Refused {
    return ok( send( method, path, body, type, h ) );
  }

  private HttpResponse<byte[]> send( String method, String path, byte[] body, String type, Map<String, String> h )
    throws IOException {
    URI uri = URI.create( c.base() + API + path );
    HttpRequest.Builder b = HttpRequest.newBuilder( uri ).timeout( Duration.ofMinutes( 5 ) )
      .header( "Authorization", "Basic " + Base64.getEncoder().encodeToString( ( c.account() + ":" + c.token() )
        .getBytes( StandardCharsets.UTF_8 ) ) )
      .header( "Accept", "application/json" );
    h.forEach( b::header );
    if ( !"GET".equals( method ) ) {
      String csrf = csrfToken( uri );
      if ( csrf != null ) {
        b.header( "X-CSRF-TOKEN", csrf );
      }
    }
    if ( type != null ) {
      b.header( "Content-Type", type );
    }
    b.method( method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(
      body ) );
    return exchange( b.build() );
  }

  /** The CSRF token for a write, bound to the session cookie it sets; null when the server doesn't ask for one. */
  private String csrfToken( URI write ) throws IOException {
    URI uri = URI.create( c.base() + "/api/csrf/token?url=" + URLEncoder.encode( write.toString(),
      StandardCharsets.UTF_8 ) );
    HttpResponse<byte[]> res = exchange( HttpRequest.newBuilder( uri ).timeout( Duration.ofSeconds( 30 ) ).GET()
      .build() );
    return res.headers().firstValue( "X-CSRF-TOKEN" ).orElse( null );
  }

  private HttpResponse<byte[]> exchange( HttpRequest req ) throws IOException {
    try {
      return http.send( req, HttpResponse.BodyHandlers.ofByteArray() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted" );
    } catch ( IOException e ) {
      throw new IOException( "can't reach " + c.base() + ": " + ( e.getMessage() == null ? e : e.getMessage() ) );
    }
  }

  private HttpResponse<byte[]> ok( HttpResponse<byte[]> res ) throws IOException, Main.Refused {
    int s = res.statusCode();
    if ( s >= 200 && s < 300 ) {
      return res;
    }
    if ( s == 401 ) {
      throw new Main.Refused( Main.ERROR, "the server refused the token for " + c.account() + ": wrong, expired or "
        + "revoked (after 10 failures in 15 minutes it also refuses for a while)" );
    }
    if ( s == 403 ) {
      throw new Main.Refused( Main.ERROR, "the server didn't allow this (403). Tokens work on the Plugin Manager "
        + "only; check the address" );
    }
    if ( s == 422 ) {
      JsonNode body = JSON.readTree( res.body().length == 0 ? "{}".getBytes( StandardCharsets.UTF_8 ) : res.body() );
      int code = Main.REQUIREMENT;
      StringBuilder msg = new StringBuilder();
      for ( JsonNode x : body.path( "refusals" ) ) {
        String reason = x.path( "reason" ).asText();
        code = Math.max( code, exitCode( reason ) );
        msg.append( msg.length() == 0 ? "" : " " ).append( x.path( "message" ).asText( reason ) );
      }
      throw new Main.Refused( code, "refused by the server: " + ( msg.length() == 0 ? "422" : msg ) );
    }
    throw new Main.Refused( Main.ERROR, "the server answered " + s + " for " + res.request().method() + " "
      + res.request().uri().getPath() );
  }

  /** The command line's exit code for a server refusal reason. */
  static int exitCode( String reason ) {
    if ( reason.startsWith( "SIGN_IN" ) ) {
      return Main.SAFETY;
    }
    try {
      return Refusal.Reason.valueOf( reason ).exitCode();
    } catch ( IllegalArgumentException e ) {
      return Main.REQUIREMENT;
    }
  }

  private static JsonNode json( HttpResponse<byte[]> res ) throws IOException {
    return res.body().length == 0 ? JSON.createObjectNode() : JSON.readTree( res.body() );
  }
}
