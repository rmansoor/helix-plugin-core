/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The SPI's portable types, filters and row helpers (CWBA-626). */
class RowsTest {

  static final TableSchema T = new TableSchema( TableRef.of( "t" ), List.of( Column.of( "id", PortableType.INTEGER ),
    Column.of( "name", PortableType.STRING ), new Column( "amount", PortableType.DECIMAL, 10, 2, true ),
    Column.of( "day", PortableType.DATE ) ) );

  static List<Object[]> rows() {
    List<Object[]> r = new ArrayList<>();
    r.add( new Object[] { 1L, "a", new BigDecimal( "1.00" ), LocalDate.of( 2026, 1, 1 ) } );
    r.add( new Object[] { 2L, "b", null, LocalDate.of( 2026, 1, 2 ) } );
    r.add( new Object[] { 3L, null, new BigDecimal( "3.5" ), null } );
    return r;
  }

  static List<Object[]> drain( RowStream s ) {
    List<Object[]> out = new ArrayList<>();
    try ( s ) {
      for ( Object[] r = s.next(); r != null; r = s.next() ) {
        out.add( r );
      }
    }
    return out;
  }

  @Test
  void applyFiltersProjectsAndLimits() {
    List<Object[]> got = drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withColumns( "name", "id" )
      .withFilters( Filter.of( "id", Filter.Op.GT, 1L ) ), 0 ) );
    assertEquals( 2, got.size() );
    assertArrayEquals( new Object[] { "b", 2L }, got.get( 0 ) );
    assertArrayEquals( new Object[] { null, 3L }, got.get( 1 ) );

    assertEquals( 1, drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withFilters(
      Filter.eq( "amount", new BigDecimal( "3.50" ) ) ), 0 ) ).size(), "decimals compare by value" );
    assertEquals( 2, drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withFilters(
      Filter.of( "id", Filter.Op.IN, 1L, 3L ) ), 0 ) ).size() );
    assertEquals( 1, drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withFilters(
      Filter.of( "name", Filter.Op.IS_NULL ) ), 0 ) ).size() );
    assertEquals( 1, drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withFilters(
      Filter.of( "name", Filter.Op.NE, "a" ) ), 0 ) ).size(), "null matches only IS_NULL" );
    assertEquals( 2, drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withLimit( 2 ), 0 ) ).size() );
    assertEquals( 1, drain( Rows.apply( Rows.of( T, rows() ), ReadRequest.ALL.withLimit( 2 ), 1 ) ).size(),
      "the server's cap wins" );
  }

  @Test
  void badRequestsAndBadValuesAreSafeErrors() {
    assertEquals( ConnectorException.Reason.CONFIG, assertThrows( ConnectorException.class, () -> Rows.apply(
      Rows.of( T, rows() ), ReadRequest.ALL.withColumns( "nope" ), 0 ) ).reason() );
    assertEquals( ConnectorException.Reason.CONFIG, assertThrows( ConnectorException.class, () -> Rows.apply(
      Rows.of( T, rows() ), ReadRequest.ALL.withFilters( Filter.eq( "id", "1" ) ), 0 ) ).reason() );
    List<Object[]> wrong = List.<Object[]>of( new Object[] { 1, "a", null, null } ); // Integer, not Long
    RowStream s = Rows.apply( Rows.of( T, wrong ), ReadRequest.ALL, 0 );
    assertEquals( ConnectorException.Reason.DATA, assertThrows( ConnectorException.class, s::next ).reason() );
    assertThrows( IllegalArgumentException.class, () -> Filter.of( "id", Filter.Op.EQ ) );
    assertThrows( IllegalArgumentException.class, () -> new Filter( "id", Filter.Op.EQ, java.util.Arrays.asList(
      (Object) null ) ) );
    assertThrows( IllegalArgumentException.class, () -> new TableSchema( TableRef.of( "x" ), List.of(
      Column.of( "a", PortableType.STRING ), Column.of( "A", PortableType.STRING ) ) ) );
  }

  @Test
  void rowsArePulledOneAtATimeAndCloseAndCancelReachTheSource() {
    AtomicInteger made = new AtomicInteger();
    AtomicInteger closed = new AtomicInteger();
    Iterator<Object[]> endless = new Iterator<>() {
      @Override
      public boolean hasNext() {
        return true;
      }

      @Override
      public Object[] next() {
        return new Object[] { (long) made.incrementAndGet(), null, null, null };
      }
    };
    RowStream s = Rows.apply( Rows.of( T, endless, closed::incrementAndGet ), ReadRequest.ALL.withLimit( 3 ), 0 );
    assertEquals( 3, drain( s ).size() );
    assertEquals( 3, made.get(), "no row is made before it is asked for" );
    assertEquals( 1, closed.get() );

    RowStream c = Rows.of( T, endless, closed::incrementAndGet );
    c.next();
    c.cancel();
    assertEquals( 2, closed.get(), "cancel releases the source" );
    assertEquals( ConnectorException.Reason.CANCELLED, assertThrows( ConnectorException.class, c::next ).reason() );
    c.close();
    assertEquals( 2, closed.get(), "released once" );
  }

  @Test
  void portableTypes() {
    assertEquals( PortableType.TIMESTAMP_TZ, PortableType.fromJson( "timestamp-tz" ) );
    assertNull( PortableType.fromJson( "varchar" ) );
    assertTrue( PortableType.BINARY.accepts( new byte[ 1 ] ) );
    assertFalse( PortableType.INTEGER.accepts( 1 ) );
    assertTrue( PortableType.JSON.accepts( null ) );
    for ( PortableType t : PortableType.values() ) {
      assertEquals( t, PortableType.fromJson( t.json() ) );
    }
  }
}
