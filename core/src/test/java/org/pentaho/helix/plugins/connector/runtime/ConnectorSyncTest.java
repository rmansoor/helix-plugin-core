/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.grants.RunGrantClient;
import org.pentaho.helix.plugins.pkg.InstalledFiles;

/** CWBA-802: a worker fetches a connector it lacks from the server that sent the run, checked, into its cache. */
class ConnectorSyncTest {

  static final String JSON_PATH = "connectors/pg/connector.json";
  static final String JAR_PATH = "connectors/pg/lib/pg-connector.jar";

  @TempDir
  Path work;

  HttpServer server;
  String base;
  volatile String listBody;
  final Map<String, byte[]> files = new ConcurrentHashMap<>();
  final List<String> asked = new CopyOnWriteArrayList<>();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    server.createContext( "/pentaho/api/grants/v1/bind", ex -> {
      ex.getRequestBody().readAllBytes();
      DriverSyncTest.answer( ex, 200, "{\"grantId\":\"g-1\"}".getBytes( StandardCharsets.UTF_8 ) );
    } );
    server.createContext( "/pentaho/api/grants/v1/connectors", ex -> {
      String body = new String( ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
      String path = ex.getRequestURI().getPath();
      asked.add( ex.getRequestMethod() + " " + path + " " + body );
      if ( !"g-1".equals( ex.getRequestHeaders().getFirst( "X-Helix-Grant-Id" ) ) ) {
        DriverSyncTest.answer( ex, 401, "{\"code\":\"GRANT\"}".getBytes( StandardCharsets.UTF_8 ) );
      } else if ( path.endsWith( "/content" ) ) {
        String q = ex.getRequestURI().getRawQuery();
        String file = URLDecoder.decode( q.substring( q.indexOf( "file=" ) + 5 ), StandardCharsets.UTF_8 );
        byte[] b = files.get( file );
        DriverSyncTest.answer( ex, b == null ? 404 : 200,
          b == null ? "{\"code\":\"NOT_FOUND\"}".getBytes( StandardCharsets.UTF_8 ) : b );
      } else {
        DriverSyncTest.answer( ex, 200, listBody.getBytes( StandardCharsets.UTF_8 ) );
      }
    } );
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort() + "/pentaho/";
    serve( "{\"id\":\"pg\"}", "jar-bytes-1" );
  }

  @AfterEach
  void stop() {
    server.stop( 0 );
  }

  void serve( String descriptor, String jar ) throws IOException {
    files.put( JSON_PATH, descriptor.getBytes( StandardCharsets.UTF_8 ) );
    files.put( JAR_PATH, jar.getBytes( StandardCharsets.UTF_8 ) );
    Map<String, String> sums = new TreeMap<>();
    sums.put( JSON_PATH, sha( descriptor ) );
    sums.put( JAR_PATH, sha( jar ) );
    listBody = new ObjectMapper().writeValueAsString( ConnectorSync.answer( "connector-pg", "1.2.0", "pg", sums ) );
  }

  static String sha( String s ) throws IOException {
    Path t = Files.createTempFile( "sha", ".bin" );
    try {
      Files.writeString( t, s );
      return CustomerDrivers.sha256( t );
    } finally {
      Files.delete( t );
    }
  }

  ConnectorSync sync( boolean allowHttp ) {
    return new ConnectorSync( new RunGrantClient( base, "hg1.grant" ), work.resolve( "cache" ), allowHttp );
  }

  @Test
  void fetchesTheServersFilesCheckedAndLaysThemOutAsThePlugin() throws IOException, InstalledFiles.Mismatch {
    ConnectorSync.Fetched f = sync( true ).fetch( "CONNECTOR_PG" );
    assertTrue( f.fetched() );
    assertEquals( "connector-pg", f.pluginFolder().getFileName().toString() );
    assertEquals( "jar-bytes-1", Files.readString( f.pluginFolder().resolve( JAR_PATH ) ) );
    // laid out like an installed plugin: its checksums list exactly the files fetched
    assertEquals( f.listing().files(), InstalledFiles.connectorFiles( f.pluginFolder(), "pg" ) );
    assertTrue( asked.get( 0 ).contains( "{\"type\":\"CONNECTOR_PG\"}" ), asked.toString() );

    asked.clear();
    ConnectorSync.Fetched again = sync( true ).fetch( "CONNECTOR_PG" );
    assertFalse( again.fetched(), "the cache had it" );
    assertEquals( f.pluginFolder(), again.pluginFolder() );
    assertEquals( 0, asked.stream().filter( a -> a.contains( "/content" ) ).count(), asked.toString() );
  }

  @Test
  void aFileThatDoesntMatchItsChecksumKeepsNothing() throws IOException {
    serve( "{\"id\":\"pg\"}", "jar-bytes-1" );
    files.put( JAR_PATH, "tampered".getBytes( StandardCharsets.UTF_8 ) );
    ConnectorSync.Refused e = assertThrows( ConnectorSync.Refused.class, () -> sync( true ).fetch( "CONNECTOR_PG" ) );
    assertTrue( e.getMessage().contains( JAR_PATH ), e.getMessage() );
    try ( var s = Files.walk( work.resolve( "cache" ) ) ) {
      assertTrue( s.noneMatch( p -> p.toString().endsWith( ".jar" ) ), "nothing fetched is kept" );
    }
  }

  @Test
  void aChangedCacheIsFetchedAgain() throws IOException {
    ConnectorSync.Fetched f = sync( true ).fetch( "CONNECTOR_PG" );
    Files.writeString( f.pluginFolder().resolve( JAR_PATH ), "changed on disk" );
    ConnectorSync.Fetched again = sync( true ).fetch( "CONNECTOR_PG" );
    assertTrue( again.fetched() );
    assertEquals( "jar-bytes-1", Files.readString( again.pluginFolder().resolve( JAR_PATH ) ) );
  }

  @Test
  void aNewServerVersionIsAnotherFolder() throws IOException {
    ConnectorSync.Fetched one = sync( true ).fetch( "CONNECTOR_PG" );
    serve( "{\"id\":\"pg\"}", "jar-bytes-2" );
    ConnectorSync.Fetched two = sync( true ).fetch( "CONNECTOR_PG" );
    assertTrue( two.fetched() );
    assertFalse( one.pluginFolder().equals( two.pluginFolder() ) );
    assertEquals( "jar-bytes-2", Files.readString( two.pluginFolder().resolve( JAR_PATH ) ) );
  }

  @Test
  void plainHttpIsRefusedUnlessAllowed() {
    ConnectorSync.Refused e = assertThrows( ConnectorSync.Refused.class, () -> sync( false ).fetch( "CONNECTOR_PG" ) );
    assertTrue( e.getMessage().contains( "plain http" ), e.getMessage() );
    assertTrue( asked.isEmpty(), "the server isn't asked" );
  }

  @Test
  void filesTheConnectorCantHaveAreRefused() throws IOException {
    for ( String bad : List.of( "connectors/pg/../../evil.jar", "connectors/other/connector.json",
      "connectors/pg/lib/sub/x.jar", "connectors/pg/run.sh" ) ) {
      listBody = new ObjectMapper().writeValueAsString( ConnectorSync.answer( "connector-pg", "1.2.0", "pg",
        Map.of( JSON_PATH, sha( "{}" ), bad, sha( "x" ) ) ) );
      assertThrows( ConnectorSync.Refused.class, () -> sync( true ).list( "CONNECTOR_PG" ), bad );
    }
    listBody = new ObjectMapper().writeValueAsString( ConnectorSync.answer( "../x", "1.2.0", "pg",
      Map.of( JSON_PATH, sha( "{}" ) ) ) );
    assertThrows( ConnectorSync.Refused.class, () -> sync( true ).list( "CONNECTOR_PG" ) );
    assertThrows( ConnectorSync.Refused.class, () -> sync( true ).list( "postgresql" ) );
  }
}
