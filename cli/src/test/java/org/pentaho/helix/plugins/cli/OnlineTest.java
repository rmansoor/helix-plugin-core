/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Online mode against a small stand-in for the server's Plugin Manager API, with CSRF and Basic sign-in. */
class OnlineTest {

  static final String TOKEN = "hpm_" + "test-token-made-for-this-test";
  static final ObjectMapper JSON = new ObjectMapper();

  @TempDir
  Path dir;

  HttpServer server;
  String url;
  final List<String> seen = new ArrayList<>();
  final Map<String, String> env = new HashMap<>();
  String stdout;
  String stderr;
  String upgradeRefusal = "BAD_CHECKSUM";
  byte[] lastUpload;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
    server.createContext( "/pentaho/api/csrf/token", x -> {
      x.getResponseHeaders().add( "Set-Cookie", "JSESSIONID=s1; Path=/pentaho" );
      x.getResponseHeaders().add( "X-CSRF-TOKEN", "csrf-s1" );
      answer( x, 204, null );
    } );
    server.createContext( "/pentaho/api/plugin-manager/v1", this::api );
    server.start();
    url = "http://127.0.0.1:" + server.getAddress().getPort() + "/pentaho/";
  }

  @AfterEach
  void stop() {
    server.stop( 0 );
  }

  void api( HttpExchange x ) throws IOException {
    String method = x.getRequestMethod();
    String path = x.getRequestURI().getPath().substring( "/pentaho/api/plugin-manager/v1".length() );
    String auth = x.getRequestHeaders().getFirst( "Authorization" );
    byte[] body = x.getRequestBody().readAllBytes();
    if ( !( "Basic " + Base64.getEncoder().encodeToString( ( "deploy-bot:" + TOKEN ).getBytes( StandardCharsets.UTF_8 ) ) )
      .equals( auth ) ) {
      answer( x, 401, null );
      return;
    }
    if ( !method.equals( "GET" ) ) {
      String cookie = String.valueOf( x.getRequestHeaders().getFirst( "Cookie" ) );
      if ( !cookie.contains( "JSESSIONID=s1" ) || !"csrf-s1".equals( x.getRequestHeaders().getFirst( "X-CSRF-TOKEN" ) ) ) {
        answer( x, 403, null );
        return;
      }
    }
    seen.add( method + " " + path );
    switch ( method + " " + path ) {
      case "GET /installed" -> answer( x, 200, "{\"restartNeeded\":true,\"plugins\":[{\"id\":\"sales\",\"name\":\"Sales\","
        + "\"version\":\"1.0.0\",\"status\":\"running\",\"builtIn\":false}],\"pending\":[{\"id\":\"sales\",\"action\":"
        + "\"upgrade\",\"version\":\"1.1.0\",\"stagedBy\":\"script:deploy-bot\",\"stagedAt\":\"2026-12-22T10:00:00Z\"}]}" );
      case "POST /check" -> {
        lastUpload = body;
        answer( x, 200, "{\"id\":\"sales\",\"name\":\"Sales\",\"version\":\"1.1.0\",\"action\":\"upgrade\",\"from\":"
          + "\"1.0.0\",\"sha256\":\"ab\",\"signedBy\":\"k1\",\"requires\":[],\"data\":[],\"signIn\":false,"
          + "\"warnings\":[\"a warning\"]}" );
      }
      case "POST /upgrade" -> {
        if ( upgradeRefusal != null ) {
          answer( x, 422, "{\"refusals\":[{\"reason\":\"" + upgradeRefusal + "\",\"message\":\"no good\"}]}" );
        } else {
          answer( x, 200, "{\"id\":\"sales\",\"version\":\"1.1.0\",\"restartNeeded\":true}" );
        }
      }
      case "POST /plugins/sales/remove" -> {
        lastUpload = body;
        answer( x, 200, "{}" );
      }
      case "DELETE /pending/sales" -> answer( x, 204, null );
      default -> answer( x, 404, null );
    }
  }

  static void answer( HttpExchange x, int status, String json ) throws IOException {
    byte[] b = json == null ? new byte[ 0 ] : json.getBytes( StandardCharsets.UTF_8 );
    if ( json != null ) {
      x.getResponseHeaders().add( "Content-Type", "application/json" );
    }
    x.sendResponseHeaders( status, b.length == 0 ? -1 : b.length );
    if ( b.length > 0 ) {
      x.getResponseBody().write( b );
    }
    x.close();
  }

  int run( String... args ) {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    ByteArrayOutputStream e = new ByteArrayOutputStream();
    Main m = new Main( new PrintStream( o, true, StandardCharsets.UTF_8 ), new PrintStream( e, true,
      StandardCharsets.UTF_8 ), Clock.systemUTC(), home -> Optional.empty(), false,
      new BufferedReader( new StringReader( "" ) ), env );
    int code = m.run( args );
    stdout = o.toString( StandardCharsets.UTF_8 );
    stderr = e.toString( StandardCharsets.UTF_8 );
    assertFalse( stdout.contains( TOKEN ) || stderr.contains( TOKEN ), "the token is never printed" );
    return code;
  }

  Path tokenFile( String perms ) throws IOException {
    Path f = dir.resolve( "token" );
    Files.writeString( f, TOKEN + "\n" );
    if ( FileSystems.getDefault().supportedFileAttributeViews().contains( "posix" ) ) {
      Files.setPosixFilePermissions( f, PosixFilePermissions.fromString( perms ) );
    }
    return f;
  }

  String[] online( String... rest ) throws IOException {
    List<String> a = new ArrayList<>( List.of( "--url", url, "--account", "deploy-bot", "--token-file",
      tokenFile( "rw-------" ).toString() ) );
    a.addAll( List.of( rest ) );
    return a.toArray( String[]::new );
  }

  Path pkg() throws IOException {
    Path p = dir.resolve( "sales-1.1.0.hpk" );
    Files.write( p, new byte[] { 'P', 'K', 1, 2, 3 } );
    return p;
  }

  @Test
  void listShowsPluginsAndWaitingChanges() throws Exception {
    assertEquals( Main.DONE, run( online( "list" ) ) );
    assertTrue( stdout.contains( "sales" ) && stdout.contains( "running" ), stdout );
    assertTrue( stdout.contains( "waiting: upgrade sales 1.1.0 (by script:deploy-bot" ), stdout );
    assertEquals( Main.DONE, run( online( "status", "--json" ) ) );
    JsonNode j = JSON.readTree( stdout );
    assertEquals( "deploy-bot", j.path( "account" ).asText() );
    assertEquals( 1, j.path( "pending" ).size() );
  }

  @Test
  void anUpgradeIsCheckedThenStagedWithTheCsrfTokenAndSessionCookie() throws Exception {
    upgradeRefusal = null;
    assertEquals( Main.RESTART_NEEDED, run( online( "upgrade", pkg().toString(), "--yes" ) ) );
    assertEquals( List.of( "POST /check", "POST /upgrade" ), seen );
    assertTrue( new String( lastUpload, StandardCharsets.ISO_8859_1 ).contains( "filename=\"sales-1.1.0.hpk\"" ) );
    assertTrue( stdout.contains( "Staged on the server: upgrade sales 1.1.0" ), stdout );
    assertTrue( stdout.contains( "warning: a warning" ), stdout );
  }

  @Test
  void withoutATerminalAChangeNeedsYes() throws Exception {
    upgradeRefusal = null;
    assertEquals( Main.ERROR, run( online( "upgrade", pkg().toString() ) ) );
    assertEquals( List.of( "POST /check" ), seen );
    assertTrue( stderr.contains( "--yes" ), stderr );
  }

  @Test
  void serverRefusalsGiveTheSameExitCodesAsOffline() throws Exception {
    assertEquals( Main.SIGNATURE, run( online( "upgrade", pkg().toString(), "--yes" ) ) );
    assertTrue( stderr.contains( "no good" ), stderr );
    upgradeRefusal = "SIGN_IN_SAFETY";
    assertEquals( Main.SAFETY, run( online( "upgrade", pkg().toString(), "--yes" ) ) );
    upgradeRefusal = "CLASH";
    assertEquals( Main.REQUIREMENT, run( online( "upgrade", pkg().toString(), "--yes" ) ) );
  }

  @Test
  void removeCancelAndApply() throws Exception {
    assertEquals( Main.RESTART_NEEDED, run( online( "remove", "sales", "--remove-data", "--yes" ) ) );
    assertEquals( "{\"removeData\":true,\"confirm\":\"sales\"}", new String( lastUpload, StandardCharsets.UTF_8 ) );
    assertEquals( Main.DONE, run( online( "cancel", "sales" ) ) );
    assertEquals( Main.NOTHING_TO_DO, run( online( "cancel", "other" ) ) );
    assertEquals( Main.ERROR, run( online( "apply" ) ) );
    assertTrue( stderr.contains( "offline only" ), stderr );
  }

  @Test
  void aWrongTokenIsRefusedWithoutShowingIt() throws Exception {
    env.put( Online.TOKEN_ENV, "hpm_wrong" );
    assertEquals( Main.ERROR, run( "--url", url, "--account", "deploy-bot", "list" ) );
    assertTrue( stderr.contains( "refused the token for deploy-bot" ), stderr );
    assertFalse( stderr.contains( "hpm_wrong" ) );
    env.put( Online.TOKEN_ENV, TOKEN );
    assertEquals( Main.DONE, run( "--url", url, "--account", "deploy-bot", "list" ) );
  }

  @Test
  void aTokenFileOthersCanReadIsRefused() throws Exception {
    assumeTrue( FileSystems.getDefault().supportedFileAttributeViews().contains( "posix" ) );
    Path f = tokenFile( "rw-r--r--" );
    assertEquals( Main.ERROR, run( "--url", url, "--account", "deploy-bot", "--token-file", f.toString(), "list" ) );
    assertTrue( stderr.contains( "chmod 600" ), stderr );
    assertTrue( seen.isEmpty() );
  }

  @Test
  void optionsThatWouldLeakTheTokenAreRefused() throws Exception {
    assertEquals( Main.ERROR, run( "--url", url, "--account", "deploy-bot", "--token", TOKEN, "list" ) );
    assertEquals( Main.ERROR, run( "--url", "http://helix.example.com/pentaho", "--account", "deploy-bot",
      "--token-file", tokenFile( "rw-------" ).toString(), "list" ) );
    assertTrue( stderr.contains( "plain HTTP" ), stderr );
    assertEquals( Main.ERROR, run( "--url", "https://u:p@helix.example.com/pentaho", "--account", "deploy-bot",
      "--token-file", tokenFile( "rw-------" ).toString(), "list" ) );
    assertEquals( Main.ERROR, run( "--url", url, "--account", "Deploy Bot", "--token-file",
      tokenFile( "rw-------" ).toString(), "list" ) );
    assertEquals( Main.ERROR, run( "--url", url, "--server", dir.toString(), "--account", "deploy-bot",
      "--token-file", tokenFile( "rw-------" ).toString(), "list" ) );
    env.put( Online.TOKEN_ENV, "hlx_not-a-plugin-manager-token" );
    assertEquals( Main.ERROR, run( "--url", url, "--account", "deploy-bot", "list" ) );
    assertTrue( stderr.contains( "not a Plugin Manager token" ), stderr );
    assertTrue( seen.isEmpty() );
  }
}
