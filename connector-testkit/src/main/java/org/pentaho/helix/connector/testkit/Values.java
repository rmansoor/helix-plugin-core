/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/** Comparing portable values and rows the way a reader expects: 1.50 is 1.5, and rows come in any order. */
final class Values {

  private Values() {
  }

  static boolean same( Object a, Object b ) {
    if ( a == null || b == null ) {
      return a == b;
    }
    if ( a instanceof byte[] x && b instanceof byte[] y ) {
      return Arrays.equals( x, y );
    }
    if ( a instanceof BigDecimal x && b instanceof BigDecimal y ) {
      return x.compareTo( y ) == 0;
    }
    if ( a instanceof OffsetDateTime x && b instanceof OffsetDateTime y ) {
      return x.isEqual( y );
    }
    return a.equals( b );
  }

  static boolean sameRow( Object[] a, Object[] b ) {
    if ( a.length != b.length ) {
      return false;
    }
    for ( int i = 0; i < a.length; i++ ) {
      if ( !same( a[ i ], b[ i ] ) ) {
        return false;
      }
    }
    return true;
  }

  /** What's wrong when {@code actual} isn't {@code expected} in some order, or null when it is. */
  static String rowsDiffer( List<Object[]> expected, List<Object[]> actual ) {
    List<Object[]> left = new ArrayList<>( actual );
    List<Object[]> missing = new ArrayList<>();
    for ( Object[] e : expected ) {
      int at = -1;
      for ( int i = 0; i < left.size() && at < 0; i++ ) {
        if ( sameRow( e, left.get( i ) ) ) {
          at = i;
        }
      }
      if ( at < 0 ) {
        missing.add( e );
      } else {
        left.remove( at );
      }
    }
    if ( missing.isEmpty() && left.isEmpty() ) {
      return null;
    }
    return "expected " + expected.size() + " rows, got " + actual.size() + "; missing: " + show( missing )
      + "; not expected: " + show( left );
  }

  static String show( List<Object[]> rows ) {
    return rows.stream().limit( 5 ).map( Values::show ).collect( Collectors.joining( ", ", "[", rows.size() > 5
      ? ", ...]" : "]" ) );
  }

  static String show( Object[] row ) {
    return Arrays.stream( row ).map( v -> v == null ? "null" : v instanceof byte[] b ? "bytes" + Arrays.toString( b )
      : v.getClass().getSimpleName() + ":" + v ).collect( Collectors.joining( ", ", "(", ")" ) );
  }
}
