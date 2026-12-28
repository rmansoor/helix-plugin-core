/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.connector.spi.ConnectionSettings;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.SecretResolver;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.plugins.connector.runtime.ConnectorClassLoader;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;

/**
 * The sample as the server loads it (CWBA-626): a plugin folder with its descriptor and its jar, loaded by the
 * registry in the connector's own class loader, where only the SPI package comes from the server.
 */
class CsvHttpInRegistryTest {

  @TempDir
  Path tmp;

  /** The sample's classes (target/classes) as a jar in the plugin's lib/. */
  static void jar( Path classes, Path jar ) throws Exception {
    try ( JarOutputStream out = new JarOutputStream( Files.newOutputStream( jar ) ); Stream<Path> files =
      Files.walk( classes ) ) {
      for ( Path p : files.filter( Files::isRegularFile ).toList() ) {
        out.putNextEntry( new JarEntry( classes.relativize( p ).toString().replace( '\\', '/' ) ) );
        out.write( Files.readAllBytes( p ) );
        out.closeEntry();
      }
    }
  }

  @Test
  void loadsInItsOwnClassLoaderAndReads() throws Exception {
    Path classes = Path.of( CsvHttpConnector.class.getProtectionDomain().getCodeSource().getLocation().toURI() );
    Path folder = Files.createDirectories( tmp.resolve( "system/connector-csv-http/connectors/csv-http/lib" ) )
      .getParent();
    Files.copy( Path.of( "src/main/connector/connector.json" ), folder.resolve( "connector.json" ) );
    jar( classes, folder.resolve( "lib/csv-http.jar" ) );

    HttpServer server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    server.createContext( "/t/a.csv", x -> {
      byte[] b = "k:integer,v\n1,one\n2,two\n".getBytes( StandardCharsets.UTF_8 );
      x.sendResponseHeaders( 200, b.length );
      try ( OutputStream o = x.getResponseBody() ) {
        o.write( b );
      }
    } );
    server.start();
    try ( ConnectorRegistry r = ConnectorRegistry.load( tmp.resolve( "system" ), new ConnectorRegistry.Options(
      getClass().getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertEquals( List.of(), r.problems() );
      ConnectorRegistry.Connector c = r.connector( "csv-http" ).orElseThrow();
      assertTrue( c.driver().isEmpty() );
      SourceConnector source = c.source().orElseThrow();
      assertSame( source, c.source().orElseThrow(), "made once" );
      assertTrue( source.getClass().getClassLoader() instanceof ConnectorClassLoader );
      assertNotSame( CsvHttpConnector.class, source.getClass(), "not the test class path's copy" );
      // the SPI is the server's: the same class on both sides
      assertSame( SourceConnector.class, source.getClass().getClassLoader()
        .loadClass( SourceConnector.class.getName() ) );
      // nothing else of the server is visible to the connector
      assertThrows( ClassNotFoundException.class, () -> source.getClass().getClassLoader()
        .loadClass( ConnectorRegistry.class.getName() ) );

      try ( ConnectorSession s = source.open( new ConnectionSettings( Map.of( "url", "http://127.0.0.1:"
        + server.getAddress().getPort() + "/t", "tables", "a" ) ), SecretResolver.NONE,
        ConnectorContext.of( Duration.ofSeconds( 5 ) ) ) ) {
        List<Object[]> rows = CsvHttpConnectorTest.all( s.read( TableRef.of( "a" ), ReadRequest.ALL ) );
        assertEquals( 2, rows.size() );
        assertEquals( 2L, rows.get( 1 )[ 0 ] );
        assertEquals( "two", rows.get( 1 )[ 1 ] );
      }
    } finally {
      server.stop( 0 );
    }
  }
}
