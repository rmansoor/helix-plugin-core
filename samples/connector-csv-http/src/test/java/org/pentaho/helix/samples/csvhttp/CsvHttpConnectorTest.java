/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.connector.spi.ConnectionSettings;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Filter;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.SecretResolver;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;

/** The CSV-over-HTTP sample against a local HTTP server (CWBA-626). */
class CsvHttpConnectorTest {

  static final String TOKEN = "s3cr3t-T0KEN-value";
  static final String ORDERS = "id:integer,customer,amount:decimal,shipped:date,paid:boolean,at:timestamp-tz\n"
    + "1,Ann,10.50,2026-01-02,true,2026-01-02T10:00:00+01:00\n"
    + "2,\"Bob, Jr\",7,2026-01-03,false,\n"
    + "3,Cé,,,,2026-01-04T00:00:00Z\n";

  HttpServer server;
  String base;
  final CountDownLatch release = new CountDownLatch( 1 );

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    server.createContext( "/data/orders.csv", x -> send( x, 200, ORDERS ) );
    server.createContext( "/secure/orders.csv", x -> {
      if ( ( "Bearer " + TOKEN ).equals( x.getRequestHeaders().getFirst( "Authorization" ) ) ) {
        send( x, 200, ORDERS );
      } else {
        send( x, 401, "no" );
      }
    } );
    server.createContext( "/slow/orders.csv", x -> {
      try {
        Thread.sleep( 3000 );
      } catch ( InterruptedException ignored ) {
        // the test is over
      }
      send( x, 200, ORDERS );
    } );
    // a long file that is written only as fast as it is read, and waits halfway for the test
    server.createContext( "/big/numbers.csv", x -> {
      x.sendResponseHeaders( 200, 0 );
      try ( OutputStream o = x.getResponseBody() ) {
        o.write( "n:integer\n".getBytes( StandardCharsets.UTF_8 ) );
        for ( int i = 0; i < 200_000; i++ ) {
          o.write( ( i + "\n" ).getBytes( StandardCharsets.UTF_8 ) );
          if ( i == 1000 ) {
            o.flush();
            release.await( 10, TimeUnit.SECONDS );
          }
        }
      } catch ( Exception ignored ) {
        // the reader went away
      }
    } );
    server.setExecutor( java.util.concurrent.Executors.newCachedThreadPool() );
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void stop() {
    release.countDown();
    server.stop( 0 );
  }

  static void send( com.sun.net.httpserver.HttpExchange x, int status, String body ) throws java.io.IOException {
    byte[] b = body.getBytes( StandardCharsets.UTF_8 );
    x.sendResponseHeaders( status, b.length );
    try ( OutputStream o = x.getResponseBody() ) {
      o.write( b );
    }
  }

  ConnectorSession session( String path, String tables, String token, Duration timeout ) {
    return new CsvHttpConnector().open( new ConnectionSettings( Map.of( "url", base + path, "tables", tables ) ),
      name -> "token".equals( name ) ? token : null, ConnectorContext.of( timeout ) );
  }

  ConnectorSession session( String path ) {
    return session( path, "orders", null, Duration.ofSeconds( 5 ) );
  }

  static List<Object[]> all( RowStream s ) {
    List<Object[]> out = new java.util.ArrayList<>();
    try ( s ) {
      for ( Object[] r = s.next(); r != null; r = s.next() ) {
        out.add( r );
      }
    }
    return out;
  }

  @Test
  void browsesAndDescribesWithPortableTypes() {
    try ( ConnectorSession s = session( "/data/" ) ) {
      s.test();
      assertEquals( List.of( Namespace.DEFAULT ), s.namespaces() );
      assertEquals( List.of( TableRef.of( "orders" ) ), s.tables( Namespace.DEFAULT ) );
      TableSchema t = s.describe( TableRef.of( "orders" ) );
      assertEquals( List.of( "id", "customer", "amount", "shipped", "paid", "at" ),
        t.columns().stream().map( c -> c.name() ).toList() );
      assertEquals( List.of( PortableType.INTEGER, PortableType.STRING, PortableType.DECIMAL, PortableType.DATE,
        PortableType.BOOLEAN, PortableType.TIMESTAMP_TZ ), t.columns().stream().map( c -> c.type() ).toList() );
    }
  }

  @Test
  void readsAllRowsWithTypedValuesAndNulls() {
    try ( ConnectorSession s = session( "/data" ) ) {
      List<Object[]> rows = all( s.read( TableRef.of( "orders" ), ReadRequest.ALL ) );
      assertEquals( 3, rows.size() );
      assertArrayEquals( new Object[] { 1L, "Ann", new BigDecimal( "10.50" ), LocalDate.of( 2026, 1, 2 ), true,
        OffsetDateTime.parse( "2026-01-02T10:00:00+01:00" ) }, rows.get( 0 ) );
      assertEquals( "Bob, Jr", rows.get( 1 )[ 1 ] );
      assertNull( rows.get( 1 )[ 5 ] );
      assertArrayEquals( new Object[] { 3L, "Cé", null, null, null, OffsetDateTime.parse( "2026-01-04T00:00:00Z" ) },
        rows.get( 2 ) );
    }
  }

  @Test
  void projectionFiltersAndLimit() {
    try ( ConnectorSession s = session( "/data" ) ) {
      RowStream r = s.read( TableRef.of( "orders" ), ReadRequest.ALL.withColumns( "customer", "id" )
        .withFilters( Filter.of( "id", Filter.Op.GE, 2L ), Filter.of( "paid", Filter.Op.IS_NULL ) ) );
      assertEquals( List.of( "customer", "id" ), r.schema().columns().stream().map( c -> c.name() ).toList() );
      List<Object[]> rows = all( r );
      assertEquals( 1, rows.size() );
      assertArrayEquals( new Object[] { "Cé", 3L }, rows.get( 0 ) );

      assertEquals( 2, all( s.read( TableRef.of( "orders" ), ReadRequest.ALL.withLimit( 2 ) ) ).size() );
      ConnectorException bad = assertThrows( ConnectorException.class,
        () -> s.read( TableRef.of( "orders" ), ReadRequest.ALL.withColumns( "nope" ) ) );
      assertEquals( Reason.CONFIG, bad.reason() );
    }
  }

  @Test
  void streamsWithoutWaitingForTheWholeFile() throws Exception {
    try ( ConnectorSession s = session( "/big", "numbers", null, Duration.ofSeconds( 5 ) );
          RowStream r = s.read( TableRef.of( "numbers" ), ReadRequest.ALL ) ) {
      // the server holds the rest of the file until the first rows have been read
      for ( long i = 0; i <= 1000; i++ ) {
        assertEquals( i, r.next()[ 0 ] );
      }
      release.countDown();
      long n = 1001;
      for ( Object[] row = r.next(); row != null; row = r.next() ) {
        assertEquals( n++, row[ 0 ] );
      }
      assertEquals( 200_000, n );
    }
  }

  @Test
  void cancelStopsAReadThatIsWaitingOnTheServer() throws Exception {
    try ( ConnectorSession s = session( "/big", "numbers", null, Duration.ofSeconds( 5 ) ) ) {
      RowStream r = s.read( TableRef.of( "numbers" ), ReadRequest.ALL );
      for ( int i = 0; i <= 1000; i++ ) {
        r.next();
      }
      Thread canceller = new Thread( () -> {
        try {
          Thread.sleep( 300 );
        } catch ( InterruptedException ignored ) {
          // stop
        }
        r.cancel();
      } );
      canceller.start();
      long t0 = System.nanoTime();
      ConnectorException e = assertThrows( ConnectorException.class, () -> {
        while ( r.next() != null ) {
          // blocks once the server pauses
        }
      } );
      assertEquals( Reason.CANCELLED, e.reason() );
      assertTrue( System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos( 5 ), "cancel didn't wait for the server" );
      r.close();
      canceller.join();
    }
  }

  @Test
  void aTokenIsSentButNeverShown() {
    ConnectorException refused = assertThrows( ConnectorException.class,
      () -> session( "/secure", "orders", "wrong-" + TOKEN, Duration.ofSeconds( 5 ) ).test() );
    assertEquals( Reason.AUTH, refused.reason() );
    assertFalse( refused.getMessage().contains( TOKEN ) );
    session( "/secure", "orders", TOKEN, Duration.ofSeconds( 5 ) ).test();
  }

  @Test
  void safeFailuresForMissingTablesUnreachableServersAndTimeouts() throws Exception {
    ConnectorException missing = assertThrows( ConnectorException.class,
      () -> session( "/nothing" ).describe( TableRef.of( "orders" ) ) );
    assertEquals( Reason.NOT_FOUND, missing.reason() );
    assertEquals( Reason.NOT_FOUND, assertThrows( ConnectorException.class,
      () -> session( "/data" ).describe( TableRef.of( "other" ) ) ).reason() );

    int closed;
    try ( ServerSocket s = new ServerSocket( 0 ) ) {
      closed = s.getLocalPort();
    }
    String was = base;
    base = "http://127.0.0.1:" + closed;
    assertEquals( Reason.UNREACHABLE, assertThrows( ConnectorException.class, () -> session( "/data" ).test() )
      .reason() );
    base = was;

    ConnectorException slow = assertThrows( ConnectorException.class,
      () -> session( "/slow", "orders", null, Duration.ofMillis( 300 ) ).test() );
    assertEquals( Reason.TIMEOUT, slow.reason() );
  }

  @Test
  void settingsAreChecked() {
    for ( String url : List.of( "ftp://h/x", "http://user:pw@h/x", "http://h/x?a=b", "not a url" ) ) {
      ConnectorException e = assertThrows( ConnectorException.class, () -> new CsvHttpConnector().open(
        new ConnectionSettings( Map.of( "url", url, "tables", "orders" ) ), SecretResolver.NONE,
        ConnectorContext.of( Duration.ofSeconds( 1 ) ) ) );
      assertEquals( Reason.CONFIG, e.reason() );
      assertFalse( e.getMessage().contains( "pw" ), e.getMessage() );
    }
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> new CsvHttpConnector().open(
      new ConnectionSettings( Map.of( "url", "http://h/", "tables", "../etc/passwd" ) ), SecretResolver.NONE,
      ConnectorContext.of( Duration.ofSeconds( 1 ) ) ) ).reason() );
  }
}
