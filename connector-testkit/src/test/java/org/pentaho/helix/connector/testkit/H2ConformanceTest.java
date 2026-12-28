/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.h2.tools.Server;
import org.junit.jupiter.api.AfterAll;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.TableRef;

/**
 * The kit on a JDBC connector: H2's driver packaged as a connector plugin, against an H2 TCP server, so the host checks
 * (bad password, wrong host) run as they would on PostgreSQL. The driver in the package is the same jar as the test's
 * H2, yet the connector must use its own copy.
 */
class H2ConformanceTest extends ConnectorConformance {

  private static final String PASSWORD = "kit-H2-secret-" + Long.toHexString( Double.doubleToLongBits( Math.random() ) );
  private static final Namespace PUBLIC = Namespace.of( "PUBLIC" );

  private Server server;
  private Connection keepAlive;
  private Path hpk;
  private int port;

  @Override
  protected String connectorId() {
    return "h2kit";
  }

  @Override
  protected Path pluginPackage() {
    if ( hpk == null ) {
      try {
        Path work = Files.createTempDirectory( "h2kit" );
        Path h2 = TestPackages.codeSource( org.h2.Driver.class );
        String version = org.h2.engine.Constants.VERSION;
        hpk = TestPackages.build( work, "h2kit", """
          { "descriptorVersion": 1, "id": "h2kit", "name": "H2 (kit test)", "category": "database", "kind": "jdbc",
            "jdbc": { "driverClass": "org.h2.Driver", "urlTemplate": "jdbc:h2:tcp://{host}:{port}/mem:{database}",
                      "urlPrefixes": ["jdbc:h2:tcp:"], "validationQuery": "SELECT 1" },
            "properties": [
              { "name": "host", "label": "Host", "type": "string", "required": true },
              { "name": "port", "label": "Port", "type": "int", "required": true },
              { "name": "database", "label": "Database", "type": "string", "required": true },
              { "name": "user", "label": "User", "type": "string" },
              { "name": "password", "label": "Password", "type": "string", "secret": true }
            ],
            "capabilities": ["read", "write", "browse", "test"] }
          """, "{\"type\":\"library\",\"name\":\"h2\",\"version\":\"" + version + "\"}", h2 );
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
        try ( ServerSocket s = new ServerSocket( 0, 1, InetAddress.getLoopbackAddress() ) ) {
          port = s.getLocalPort();
        }
        server = Server.createTcpServer( "-tcpPort", "" + port, "-ifNotExists" ).start();
        keepAlive = DriverManager.getConnection( "jdbc:h2:tcp://127.0.0.1:" + port + "/mem:kit;DB_CLOSE_DELAY=-1",
          "kit", PASSWORD );
        try ( Statement st = keepAlive.createStatement() ) {
          String cols = "(ID BIGINT PRIMARY KEY, NAME VARCHAR(100), AMOUNT DECIMAL(10,2), RATIO DOUBLE PRECISION, "
            + "OK BOOLEAN, ON_DAY DATE, AT_TS TIMESTAMP, AT_TZ TIMESTAMP WITH TIME ZONE, DATA VARBINARY(16))";
          st.execute( "CREATE TABLE KIT_TYPES " + cols );
          st.execute( "CREATE TABLE KIT_WRITE " + cols );
          st.execute( "INSERT INTO KIT_TYPES VALUES (1, 'Zoë – 東京', 12.50, 0.25, TRUE, DATE '2026-12-22', "
            + "TIMESTAMP '2026-12-22 10:15:30', TIMESTAMP WITH TIME ZONE '2026-12-22 10:15:30+05:30', X'00FF10')" );
          st.execute( "INSERT INTO KIT_TYPES VALUES (2, 'plain', -3.00, 1.5, FALSE, DATE '1999-01-01', "
            + "TIMESTAMP '1999-01-01 00:00:00', TIMESTAMP WITH TIME ZONE '1999-01-01 00:00:00+00:00', X'')" );
          st.execute( "INSERT INTO KIT_TYPES VALUES (3, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)" );
        }
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    }
    return new Endpoint( "127.0.0.1", port );
  }

  @Override
  protected Map<String, String> settings( Endpoint e ) {
    return Map.of( "host", e.host(), "port", "" + e.port(), "database", "kit", "user", "kit", "password", PASSWORD );
  }

  @Override
  protected Fixture fixture() {
    endpoint();
    List<Column> columns = List.of( Column.of( "ID", PortableType.INTEGER ), Column.of( "NAME", PortableType.STRING ),
      Column.of( "AMOUNT", PortableType.DECIMAL ), Column.of( "RATIO", PortableType.DOUBLE ),
      Column.of( "OK", PortableType.BOOLEAN ), Column.of( "ON_DAY", PortableType.DATE ),
      Column.of( "AT_TS", PortableType.TIMESTAMP ), Column.of( "AT_TZ", PortableType.TIMESTAMP_TZ ),
      Column.of( "DATA", PortableType.BINARY ) );
    List<Object[]> rows = List.of(
      new Object[] { 1L, "Zoë – 東京", new BigDecimal( "12.5" ), 0.25, true, LocalDate.of( 2026, 12, 22 ),
        LocalDateTime.of( 2026, 12, 22, 10, 15, 30 ), OffsetDateTime.of( 2026, 12, 22, 10, 15, 30, 0,
        ZoneOffset.ofHoursMinutes( 5, 30 ) ), new byte[] { 0, (byte) 0xFF, 0x10 } },
      new Object[] { 2L, "plain", new BigDecimal( "-3" ), 1.5, false, LocalDate.of( 1999, 1, 1 ),
        LocalDateTime.of( 1999, 1, 1, 0, 0 ), OffsetDateTime.of( 1999, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC ),
        new byte[ 0 ] },
      new Object[] { 3L, null, null, null, null, null, null, null, null } );
    return Fixture.of( new TableRef( PUBLIC, "KIT_TYPES" ), columns, rows ).withWriteTable( new TableRef( PUBLIC,
      "KIT_WRITE" ) );
  }

  @AfterAll
  void stopServer() throws IOException {
    try {
      if ( keepAlive != null ) {
        keepAlive.close();
      }
    } catch ( java.sql.SQLException ignored ) {
      // stopping
    }
    if ( server != null ) {
      server.stop();
    }
  }
}
