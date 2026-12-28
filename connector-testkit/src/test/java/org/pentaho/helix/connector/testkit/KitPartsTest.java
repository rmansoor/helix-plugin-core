/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.TableRef;

/** The kit's own parts, so a check that passes is known to be able to fail. */
class KitPartsTest {

  @Test
  void theSecretWatchFindsASecretInOutputLogsAndErrors() {
    String secret = "s3cr3t-value";
    try ( SecretWatch w = new SecretWatch() ) {
      assertEquals( List.of(), w.leaks( List.of( secret ) ) );
      System.out.println( "connecting with password=" + secret );
      assertEquals( 1, w.leaks( List.of( secret ) ).size(), "standard out" );
    }
    try ( SecretWatch w = new SecretWatch() ) {
      Logger.getLogger( "some.driver" ).fine( "auth " + secret );
      assertEquals( 1, w.leaks( List.of( secret ) ).size(), "java.util.logging, even below INFO" );
    }
    try ( SecretWatch w = new SecretWatch() ) {
      w.saw( new RuntimeException( "outer", new IllegalStateException( "bad password " + secret ) ) );
      assertEquals( 1, w.leaks( List.of( secret ) ).size(), "an exception's cause" );
      assertEquals( List.of(), w.leaks( List.of( "abc" ) ), "values under four characters aren't looked for" );
    }
  }

  @Test
  void rowsCompareInAnyOrderWithNumbersByValue() {
    List<Object[]> want = List.of( new Object[] { 1L, new BigDecimal( "1.5" ), new byte[] { 1 } },
      new Object[] { 2L, null, null } );
    assertNull( Values.rowsDiffer( want, List.of( new Object[] { 2L, null, null },
      new Object[] { 1L, new BigDecimal( "1.50" ), new byte[] { 1 } } ) ) );
    assertNotNull( Values.rowsDiffer( want, List.<Object[]>of( new Object[] { 2L, null, null } ) ) );
    assertNotNull( Values.rowsDiffer( want, List.of( new Object[] { 2L, null, null }, new Object[] { 1, new BigDecimal(
      "1.5" ), new byte[] { 1 } } ) ), "an Integer isn't the portable Long" );
  }

  @Test
  void aFixtureNeedsAKeyAndTwoRows() {
    List<Column> cols = List.of( Column.of( "k", PortableType.INTEGER ) );
    assertThrows( IllegalArgumentException.class, () -> Fixture.of( TableRef.of( "t" ), cols, List.<Object[]>of(
      new Object[] { 1L } ) ) );
    assertThrows( IllegalArgumentException.class, () -> Fixture.of( TableRef.of( "t" ), cols, List.of(
      new Object[] { 1L }, new Object[] { 1L } ) ) );
    assertThrows( IllegalArgumentException.class, () -> Fixture.of( TableRef.of( "t" ), cols, List.of(
      new Object[] { 1L }, new Object[] { "two" } ) ), "values must be of the column's portable type" );
  }

  @Test
  void jdbcTypesMapToPortableOnes() {
    assertEquals( PortableType.INTEGER, JdbcTypes.portable( Types.SMALLINT, "SMALLINT" ) );
    assertEquals( PortableType.TIMESTAMP_TZ, JdbcTypes.portable( Types.TIMESTAMP_WITH_TIMEZONE, "TIMESTAMPTZ" ) );
    assertEquals( PortableType.JSON, JdbcTypes.portable( Types.OTHER, "jsonb" ) );
    // drivers that report a zoned timestamp as TIMESTAMP or with a code of their own (CWBA-635, CWBA-637)
    assertEquals( PortableType.TIMESTAMP_TZ, JdbcTypes.portable( Types.TIMESTAMP, "timestamptz" ) );
    assertEquals( PortableType.TIMESTAMP_TZ, JdbcTypes.portable( -155, "datetimeoffset" ) );
    assertEquals( PortableType.TIMESTAMP_TZ, JdbcTypes.portable( Types.TIMESTAMP, "TIMESTAMP WITH TIME ZONE" ) );
    assertEquals( PortableType.TIMESTAMP, JdbcTypes.portable( Types.TIMESTAMP, "timestamp" ) );
    assertNull( JdbcTypes.portable( Types.OTHER, "geometry" ) );
    assertTrue( JdbcTypes.portable( Types.ARRAY, "ARRAY" ) == null );
  }
}
