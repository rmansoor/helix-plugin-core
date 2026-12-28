/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.testkit.ConnectorConformance;
import org.pentaho.helix.connector.testkit.Endpoint;
import org.pentaho.helix.connector.testkit.Fixture;

/**
 * The kit on a native connector: the CSV-over-HTTP sample, packaged as it would be, against a local HTTP server that
 * wants a bearer token. The sample doesn't write, so the kit checks that it refuses to.
 */
class CsvHttpConformanceTest extends ConnectorConformance {

  private static final String TOKEN = "kit-token-" + Long.toHexString( Double.doubleToLongBits( Math.random() ) );

  private HttpServer server;
  private Path hpk;

  @Override
  protected String connectorId() {
    return "csv-http";
  }

  @Override
  protected Duration timeout() {
    return Duration.ofSeconds( 2 );
  }

  /** The built package when the workflow gives one ({@value #HPK}); otherwise one made here from the classes. */
  @Override
  protected Path pluginPackage() {
    String given = System.getProperty( HPK );
    if ( given != null && !given.isBlank() ) {
      return Path.of( given );
    }
    if ( hpk == null ) {
      try {
        Path work = Files.createTempDirectory( "csvkit" );
        Path classes = Path.of( CsvHttpConnector.class.getProtectionDomain().getCodeSource().getLocation().toURI() );
        Path jar = classes;
        if ( Files.isDirectory( classes ) ) {
          jar = work.resolve( "csv-http-sample.jar" );
          CsvHttpInRegistryTest.jar( classes, jar );
        }
        String sha = org.pentaho.helix.plugins.pkg.PluginPackage.sha256( Files.readAllBytes( jar ) );
        String descriptor = Files.readString( Path.of( "src/main/connector/connector.json" ) );
        Path server = Files.createDirectories( work.resolve( "server/connectors/csv-http/lib" ) ).getParent()
          .getParent().getParent();
        Files.writeString( server.resolve( "connectors/csv-http/connector.json" ), descriptor );
        Files.copy( Path.of( "src/main/hpk/plugin.xml" ), server.resolve( "plugin.xml" ) );
        Files.copy( jar, server.resolve( "connectors/csv-http/lib/" + jar.getFileName() ) );
        Path sbom = Files.writeString( work.resolve( "sbom.json" ), "{\"bomFormat\":\"CycloneDX\",\"specVersion\":"
          + "\"1.5\",\"components\":[{\"type\":\"library\",\"name\":\"csv-http-sample\",\"hashes\":[{\"alg\":"
          + "\"SHA-256\",\"content\":\"" + sha + "\"}]}]}" );
        hpk = org.pentaho.helix.plugins.pkg.PackageWriter.manifest( Path.of( "src/main/hpk/helix-plugin.json" ) )
          .server( server ).sbom( sbom ).writeTo( work.resolve( "out" ) );
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    }
    return hpk;
  }

  @Override
  protected Endpoint endpoint() {
    if ( server == null ) {
      try {
        server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
        String b64 = Base64.getEncoder().encodeToString( new byte[] { 0, (byte) 0xFF, 0x10 } );
        byte[] csv = ( "id:integer,name,amount:decimal,day:date,at_tz:timestamp-tz,data:binary\n"
          + "1,\"Zoë, 東京\",12.50,2026-12-22,2026-12-22T10:15:30+05:30," + b64 + "\n"
          + "2,plain,-3,1999-01-01,1999-01-01T00:00:00Z,\n"
          + "3,,,,,\n" ).getBytes( StandardCharsets.UTF_8 );
        server.createContext( "/t/kit.csv", x -> {
          boolean ok = ( "Bearer " + TOKEN ).equals( x.getRequestHeaders().getFirst( "Authorization" ) );
          byte[] body = ok ? csv : new byte[ 0 ];
          x.sendResponseHeaders( ok ? 200 : 401, body.length == 0 ? -1 : body.length );
          try ( OutputStream o = x.getResponseBody() ) {
            o.write( body );
          }
        } );
        server.start();
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    }
    return new Endpoint( "127.0.0.1", server.getAddress().getPort() );
  }

  @Override
  protected Map<String, String> settings( Endpoint e ) {
    return Map.of( "url", "http://" + e.host() + ":" + e.port() + "/t", "tables", "kit", "token", TOKEN );
  }

  @Override
  protected Fixture fixture() {
    List<Column> columns = List.of( Column.of( "id", PortableType.INTEGER ), Column.of( "name", PortableType.STRING ),
      Column.of( "amount", PortableType.DECIMAL ), Column.of( "day", PortableType.DATE ),
      Column.of( "at_tz", PortableType.TIMESTAMP_TZ ), Column.of( "data", PortableType.BINARY ) );
    List<Object[]> rows = List.of(
      new Object[] { 1L, "Zoë, 東京", new BigDecimal( "12.5" ), LocalDate.of( 2026, 12, 22 ), OffsetDateTime.of( 2026,
        12, 22, 10, 15, 30, 0, ZoneOffset.ofHoursMinutes( 5, 30 ) ), new byte[] { 0, (byte) 0xFF, 0x10 } },
      new Object[] { 2L, "plain", new BigDecimal( "-3" ), LocalDate.of( 1999, 1, 1 ), OffsetDateTime.of( 1999, 1, 1, 0,
        0, 0, 0, ZoneOffset.UTC ), null },
      new Object[] { 3L, null, null, null, null, null } );
    return Fixture.of( TableRef.of( "kit" ), columns, rows );
  }

  @AfterAll
  void stopServer() {
    if ( server != null ) {
      server.stop( 0 );
    }
  }
}
