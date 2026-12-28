/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.grants;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** CWBA-624d: a worker binds its run's grant once and signs every call; the server checks each one. */
class RunGrantClientTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private HttpServer server;
  private String base;
  private final GrantRequestVerifier verifier = new GrantRequestVerifier();
  /** The fake server's state: the grant it will accept once, and the key it was bound to. */
  private volatile String unusedGrant = "hg1.secret-grant-value";
  private final AtomicReference<PublicKey> bound = new AtomicReference<>();
  private final List<String> grantsSeen = new CopyOnWriteArrayList<>();
  private final List<String> outcomes = new CopyOnWriteArrayList<>();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    server.createContext( "/pentaho/api/grants/v1/bind", ex -> {
      byte[] body = ex.getRequestBody().readAllBytes();
      String grant = ex.getRequestHeaders().getFirst( GrantSignatures.GRANT_HEADER );
      grantsSeen.add( String.valueOf( grant ) );
      if ( grant == null || !grant.equals( unusedGrant ) ) {
        answer( ex, 401, "{\"code\":\"GRANT\",\"message\":\"this run's grant can't be used\"}" );
        return;
      }
      PublicKey key = GrantSignatures.decodeKey( JSON.readTree( body ).get( "publicKey" ).asText() );
      try {
        // proof that the caller has the key's private half
        verifier.verify( key, "POST", ex.getRequestURI().getRawPath(), null,
          ex.getRequestHeaders().getFirst( GrantSignatures.SIGNATURE_HEADER ), GrantSignatures.bodyHash( body ) );
      } catch ( GrantRequestVerifier.Refused e ) {
        answer( ex, 401, "{\"code\":\"GRANT\",\"message\":\"this run's grant can't be used\"}" );
        return;
      }
      unusedGrant = null;
      bound.set( key );
      answer( ex, 200, "{\"grantId\":\"g-1\"}" );
    } );
    server.createContext( "/pentaho/api/grants/v1/echo", ex -> {
      byte[] body = ex.getRequestBody().readAllBytes();
      try {
        if ( !"g-1".equals( ex.getRequestHeaders().getFirst( GrantSignatures.GRANT_ID_HEADER ) ) ) {
          throw new GrantRequestVerifier.Refused( GrantRequestVerifier.Refusal.NO_SIGNATURE );
        }
        String hash = ex.getRequestHeaders().containsKey( "X-Streamed" )
          ? GrantSignatures.unsigned( Long.parseLong( ex.getRequestHeaders().getFirst( "X-Streamed" ) ) )
          : GrantSignatures.bodyHash( body );
        verifier.verify( bound.get(), ex.getRequestMethod(), ex.getRequestURI().getRawPath(),
          ex.getRequestURI().getRawQuery(), ex.getRequestHeaders().getFirst( GrantSignatures.SIGNATURE_HEADER ), hash );
        outcomes.add( "ok" );
        answer( ex, 200, "{\"ok\":true}" );
      } catch ( GrantRequestVerifier.Refused e ) {
        outcomes.add( e.reason().name() );
        answer( ex, 401, "{\"code\":\"GRANT\",\"message\":\"this run's grant can't be used\"}" );
      }
    } );
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort() + "/pentaho";
  }

  @AfterEach
  void stop() {
    server.stop( 0 );
  }

  private static void answer( HttpExchange ex, int status, String body ) throws IOException {
    byte[] b = body.getBytes( StandardCharsets.UTF_8 );
    ex.getResponseHeaders().add( "Content-Type", "application/json" );
    ex.sendResponseHeaders( status, b.length );
    ex.getResponseBody().write( b );
    ex.close();
  }

  @Test
  void bindsOnceThenSignsEveryCall() throws Exception {
    RunGrantClient c = new RunGrantClient( base, "hg1.secret-grant-value" );
    HttpResponse<String> r = c.post( RunGrantClient.API + "echo?x=1", "{\"a\":1}".getBytes( StandardCharsets.UTF_8 ) );
    assertEquals( 200, r.statusCode() );
    c.post( RunGrantClient.API + "echo", "{}".getBytes( StandardCharsets.UTF_8 ) );
    // the grant was sent once, on bind
    assertEquals( List.of( "hg1.secret-grant-value" ), grantsSeen );
    assertEquals( List.of( "ok", "ok" ), outcomes );
    assertFalse( c.toString().contains( "secret" ) );
  }

  @Test
  void aSecondBindWithTheSameGrantIsRefused() throws Exception {
    new RunGrantClient( base, "hg1.secret-grant-value" ).bind();
    RunGrantClient.Refused e = assertThrows( RunGrantClient.Refused.class,
      () -> new RunGrantClient( base, "hg1.secret-grant-value" ).bind() );
    assertEquals( 401, e.status() );
    assertEquals( "GRANT", e.code() );
  }

  @Test
  void aFailedBindNeverSendsTheGrantAgain() {
    unusedGrant = "another";
    RunGrantClient c = new RunGrantClient( base, "hg1.secret-grant-value" );
    assertThrows( RunGrantClient.Refused.class, c::bind );
    assertThrows( RunGrantClient.Refused.class, c::bind );
    assertEquals( 1, grantsSeen.size() );
  }

  @Test
  void streamedBodiesAreSignedAsUnsignedPayloadWithTheirLength() throws Exception {
    RunGrantClient c = new RunGrantClient( base, "hg1.secret-grant-value" );
    URI uri = URI.create( base + "/api/grants/v1/echo" );
    byte[] data = new byte[ 1000 ];
    HttpRequest.Builder b = HttpRequest.newBuilder( uri ).header( "X-Streamed", "1000" )
      .PUT( HttpRequest.BodyPublishers.ofByteArray( data ) );
    c.sign( b, "PUT", uri, GrantSignatures.unsigned( 1000 ) );
    assertEquals( 200, HttpClient.newHttpClient().send( b.build(), HttpResponse.BodyHandlers.ofString() ).statusCode() );
    assertEquals( List.of( "ok" ), outcomes );
  }

  @Test
  void theVerifierRefusesReplaysStaleTimesTamperingAndOtherKeys() throws Exception {
    var g = KeyPairGenerator.getInstance( "Ed25519" );
    var key = g.generateKeyPair();
    long now = Instant.parse( "2026-12-22T20:00:00Z" ).getEpochSecond();
    GrantRequestVerifier v = new GrantRequestVerifier( Clock.fixed( Instant.ofEpochSecond( now ), ZoneOffset.UTC ) );
    String hash = GrantSignatures.bodyHash( "{}".getBytes( StandardCharsets.UTF_8 ) );
    String nonce = "abcdefghijklmnopqrstuv";
    String header = GrantSignatures.header( now, nonce, GrantSignatures.sign( key.getPrivate(),
      GrantSignatures.canonical( "POST", "/p/api/grants/v1/x", null, now, nonce, hash ) ) );
    v.verify( key.getPublic(), "POST", "/p/api/grants/v1/x", null, header, hash );
    assertEquals( GrantRequestVerifier.Refusal.REPLAYED, assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( key.getPublic(), "POST", "/p/api/grants/v1/x", null, header, hash ) ).reason() );
    String other = "zyxwvutsrqponmlkjihgfe";
    String h2 = GrantSignatures.header( now, other, GrantSignatures.sign( key.getPrivate(),
      GrantSignatures.canonical( "POST", "/p/api/grants/v1/x", null, now, other, hash ) ) );
    assertEquals( GrantRequestVerifier.Refusal.BAD_SIGNATURE, assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( key.getPublic(), "POST", "/p/api/grants/v1/y", null, h2, hash ) ).reason() );
    assertEquals( GrantRequestVerifier.Refusal.BAD_SIGNATURE, assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( key.getPublic(), "POST", "/p/api/grants/v1/x", null, h2, GrantSignatures.bodyHash( new byte[ 1 ] ) ) )
      .reason() );
    assertEquals( GrantRequestVerifier.Refusal.BAD_SIGNATURE, assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( g.generateKeyPair().getPublic(), "POST", "/p/api/grants/v1/x", null, h2, hash ) ).reason() );
    long old = now - 600;
    String h3 = GrantSignatures.header( old, other, GrantSignatures.sign( key.getPrivate(),
      GrantSignatures.canonical( "POST", "/p/api/grants/v1/x", null, old, other, hash ) ) );
    assertEquals( GrantRequestVerifier.Refusal.STALE, assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( key.getPublic(), "POST", "/p/api/grants/v1/x", null, h3, hash ) ).reason() );
    assertEquals( GrantRequestVerifier.Refusal.NO_SIGNATURE, assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( key.getPublic(), "POST", "/p/api/grants/v1/x", null, "v1 t=1", hash ) ).reason() );
    assertNull( GrantSignatures.parse( "v2 t=1,n=abcdefghijklmnopqr,s=AA" ).orElse( null ) );
  }

  @Test
  void scopesCoverWhatTheyNameAndWriteCoversRead() {
    GrantScope s = GrantScope.of( Set.of( new GrantScope.Entry( GrantScope.Kind.JDBC, "sales", GrantScope.Access.READ ),
      new GrantScope.Entry( GrantScope.Kind.VFS, "lake", GrantScope.Access.WRITE ) ), List.of( "Table input: ${DB}" ) );
    assertTrue( s.covers( GrantScope.Kind.JDBC, "sales", GrantScope.Access.READ ) );
    assertFalse( s.covers( GrantScope.Kind.JDBC, "sales", GrantScope.Access.WRITE ) );
    assertTrue( s.covers( GrantScope.Kind.VFS, "lake", GrantScope.Access.READ ) );
    assertFalse( s.covers( GrantScope.Kind.NATIVE, "sales", GrantScope.Access.READ ) );
    assertFalse( s.toString().contains( "${DB}" ) );
  }

  @Test
  void onlyHttpServersWithoutAUser() {
    assertThrows( IllegalArgumentException.class, () -> new RunGrantClient( "file:///x", "g" ) );
    assertThrows( IllegalArgumentException.class, () -> new RunGrantClient( "http://u:p@h/x", "g" ) );
    assertThrows( IllegalArgumentException.class, () -> new RunGrantClient( "http://h/x", " " ) );
  }
}
