/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.grants.RunGrantClient;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.Options;

/** CWBA-772: a worker fetches a waiting connector's driver from its server, with the run's grant, and loads it. */
class DriverSyncTest {

  @TempDir
  Path work;

  final DriverStoreTest store = new DriverStoreTest();
  HttpServer server;
  String base;
  /** What the fake server answers: the list body and each file's bytes. */
  volatile String listBody;
  volatile int listStatus = 200;
  final Map<String, byte[]> files = new ConcurrentHashMap<>();
  final List<String> asked = new CopyOnWriteArrayList<>();

  @BeforeEach
  void start() throws IOException {
    store.work = work;
    server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    server.createContext( "/pentaho/api/grants/v1/bind", ex -> {
      ex.getRequestBody().readAllBytes();
      answer( ex, 200, "{\"grantId\":\"g-1\"}".getBytes( StandardCharsets.UTF_8 ) );
    } );
    server.createContext( "/pentaho/api/grants/v1/drivers", ex -> {
      String body = new String( ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
      String path = ex.getRequestURI().getPath();
      asked.add( ex.getRequestMethod() + " " + path + ( ex.getRequestURI().getRawQuery() == null ? ""
        : "?" + ex.getRequestURI().getRawQuery() ) + " " + body );
      if ( !"g-1".equals( ex.getRequestHeaders().getFirst( "X-Helix-Grant-Id" ) ) ) {
        answer( ex, 401, "{\"code\":\"GRANT\"}".getBytes( StandardCharsets.UTF_8 ) );
      } else if ( path.endsWith( "/content" ) ) {
        String q = ex.getRequestURI().getQuery();
        String file = q.substring( q.indexOf( "file=" ) + 5 );
        byte[] b = files.get( file );
        answer( ex, b == null ? 404 : 200, b == null ? "{\"code\":\"NOT_FOUND\"}".getBytes( StandardCharsets.UTF_8 ) : b );
      } else {
        answer( ex, listStatus, listBody.getBytes( StandardCharsets.UTF_8 ) );
      }
    } );
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort() + "/pentaho/";
  }

  @AfterEach
  void stop() {
    server.stop( 0 );
  }

  static void answer( HttpExchange ex, int status, byte[] body ) throws IOException {
    ex.sendResponseHeaders( status, body.length );
    ex.getResponseBody().write( body );
    ex.close();
  }

  void serve( String file, Path jar ) throws IOException {
    files.put( file, Files.readAllBytes( jar ) );
    listBody = "{\"connector\":\"vendor\",\"files\":[{\"file\":\"" + file + "\",\"sha256\":\""
      + CustomerDrivers.sha256( jar ) + "\",\"version\":\"2.4.0\"}]}";
  }

  DriverSync sync( Path drivers ) {
    return new DriverSync( new RunGrantClient( base, "hg1.grant" ), drivers, DriverStoreTest.CLOCK );
  }

  @Test
  void aWaitingConnectorGetsItsDriverFromTheServerAndLoads() throws Exception {
    Path system = store.system();
    Path drivers = system.resolve( CustomerDrivers.FOLDER );
    serve( "vendordb-2.4.jar", store.jar( "vendordb-2.4.jar", 2, "2.4.0" ) );
    try ( ConnectorRegistry r = ConnectorRegistry.load( system, new Options( getClass().getClassLoader(),
      ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertEquals( List.of( "vendor" ), r.waiting().stream().map( w -> w.descriptor().id() ).toList() );
      assertTrue( r.loadWaiting( "vendor" ).isEmpty(), "nothing loads before the driver is there" );

      List<DriverStore.Change> changes = sync( drivers ).fetch( store.d(), "Shop DB" );
      assertEquals( List.of( "added" ), changes.stream().map( DriverStore.Change::action ).toList() );
      assertTrue( changes.get( 0 ).line().contains( "source=server" ), changes.get( 0 ).line() );
      DriverStore.Entry e = new DriverStore( drivers, DriverStoreTest.CLOCK ).record( "vendor" )
        .entry( "vendordb-2.4.jar" ).orElseThrow();
      assertEquals( "server", e.source() );
      assertEquals( "server 127.0.0.1", e.installedBy() );
      assertTrue( asked.get( 0 ).startsWith( "POST /pentaho/api/grants/v1/drivers {" ), asked.get( 0 ) );
      assertTrue( asked.get( 0 ).contains( "\"name\":\"Shop DB\"" ), asked.get( 0 ) );
      assertEquals( "GET /pentaho/api/grants/v1/drivers/content?connector=vendor&name=Shop+DB&file=vendordb-2.4.jar ",
        asked.get( 1 ) );

      ConnectorRegistry.Connector c = r.loadWaiting( "vendor" ).orElseThrow();
      assertEquals( List.of(), r.waiting() );
      assertTrue( r.problems().stream().noneMatch( p -> p.connectorId().equals( "vendor" ) ) );
      try ( var con = c.connect( "jdbc:fakedb:vendor:x", ConnectorRegistryTest.props( "a" ) ) ) {
        assertEquals( "2", con.getCatalog() );
      }
      assertTrue( r.loadWaiting( "vendor" ).isEmpty(), "a loaded connector isn't loaded twice" );
    }

    asked.clear();
    assertEquals( List.of(), sync( drivers ).fetch( store.d(), "Shop DB" ), "a file it has is not fetched again" );
    assertEquals( 1, asked.size() );
  }

  @Test
  void aFileWhoseShaIsNotTheOneTheServerNamedIsNotKept() throws Exception {
    Path drivers = work.resolve( "drivers" );
    serve( "vendordb-2.4.jar", store.jar( "vendordb-2.4.jar", 2, "2.4.0" ) );
    files.put( "vendordb-2.4.jar", Files.readAllBytes( store.jar( "vendordb-2.4.jar", 3, "2.4.0" ) ) );
    DriverStore.RefusedChange e = assertThrows( DriverStore.RefusedChange.class,
      () -> sync( drivers ).fetch( store.d(), "Shop DB" ) );
    assertTrue( e.getMessage().contains( "SHA-256" ), e.getMessage() );
    try ( var s = Files.list( drivers.resolve( "vendor" ) ) ) {
      assertEquals( List.of(), s.toList(), "nothing is left behind" );
    }
  }

  @Test
  void aJarTheChecksRefuseIsNotKept() throws Exception {
    Path drivers = work.resolve( "drivers" );
    serve( "vendordb-1.0.jar", store.jar( "vendordb-1.0.jar", 1, "1.0.0" ) );
    DriverStore.RefusedChange e = assertThrows( DriverStore.RefusedChange.class,
      () -> sync( drivers ).fetch( store.d(), "Shop DB" ) );
    assertTrue( e.getMessage().contains( "1.0.0" ), e.getMessage() );
    assertFalse( Files.exists( drivers.resolve( "vendor/vendordb-1.0.jar" ) ) );
  }

  @Test
  void aDifferentJarPutHereByHandIsLeftAlone() throws Exception {
    Path drivers = work.resolve( "drivers" );
    Path mine = Files.createDirectories( drivers.resolve( "vendor" ) ).resolve( "vendordb-2.4.jar" );
    Files.copy( store.jar( "vendordb-2.4.jar", 3, "2.4.0" ), mine );
    serve( "vendordb-2.4.jar", store.jar( "vendordb-2.4.jar", 2, "2.4.0" ) );
    DriverStore.RefusedChange e = assertThrows( DriverStore.RefusedChange.class,
      () -> sync( drivers ).fetch( store.d(), "Shop DB" ) );
    assertTrue( e.conflict() );
    assertTrue( e.getMessage().contains( "by hand" ), e.getMessage() );
  }

  @Test
  void anOlderCopyFromTheServerIsReplaced() throws Exception {
    Path drivers = work.resolve( "drivers" );
    serve( "vendordb-2.4.jar", store.jar( "vendordb-2.4.jar", 3, "2.4.0" ) );
    sync( drivers ).fetch( store.d(), "Shop DB" );
    Path newer = store.jar( "vendordb-2.4.jar", 2, "2.4.0" );
    serve( "vendordb-2.4.jar", newer );
    List<DriverStore.Change> changes = sync( drivers ).fetch( store.d(), "Shop DB" );
    assertEquals( List.of( "added" ), changes.stream().map( DriverStore.Change::action ).toList() );
    assertEquals( CustomerDrivers.sha256( newer ), CustomerDrivers.sha256( drivers.resolve( "vendor/vendordb-2.4.jar" ) ) );
  }

  @Test
  void theServerMayNotNameAFileTheConnectorDoesntUse() throws Exception {
    listBody = "{\"files\":[{\"file\":\"../evil.jar\",\"sha256\":\"" + "0".repeat( 64 ) + "\"}]}";
    IOException e = assertThrows( IOException.class, () -> sync( work.resolve( "d" ) ).fetch( store.d(), "x" ) );
    assertTrue( e.getMessage().contains( "doesn't use" ), e.getMessage() );
  }

  @Test
  void aRefusalIsTheServersAnswer() throws Exception {
    listStatus = 403;
    listBody = "{\"code\":\"SERVER_ONLY\",\"message\":\"the connection x is kept on the server\"}";
    RunGrantClient.Refused e = assertThrows( RunGrantClient.Refused.class,
      () -> sync( work.resolve( "d" ) ).fetch( store.d(), "x" ) );
    assertEquals( 403, e.status() );
    assertEquals( "SERVER_ONLY", e.code() );
  }
}
