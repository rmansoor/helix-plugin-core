/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.List;
import java.util.Objects;

/**
 * A simple filter on one column (CWBA-626). Values are of the column's {@link PortableType}. Filters in a
 * {@link ReadRequest} are combined with AND. A null column value matches only {@link Op#IS_NULL}.
 */
public record Filter( String column, Op op, List<Object> values ) {

  public enum Op { EQ, NE, LT, LE, GT, GE, IN, IS_NULL, IS_NOT_NULL }

  public Filter {
    Objects.requireNonNull( column, "column" );
    Objects.requireNonNull( op, "op" );
    values = values == null ? List.of() : java.util.Collections.unmodifiableList( new java.util.ArrayList<>( values ) );
    int want = switch ( op ) {
      case IS_NULL, IS_NOT_NULL -> 0;
      case IN -> -1;
      default -> 1;
    };
    if ( want >= 0 && values.size() != want || want < 0 && values.isEmpty() ) {
      throw new IllegalArgumentException( op + " on " + column + " takes " + ( want < 0 ? "one or more" : want )
        + " value(s)" );
    }
    if ( values.contains( null ) ) {
      throw new IllegalArgumentException( "a filter value can't be null; use IS_NULL" );
    }
  }

  public static Filter eq( String column, Object value ) {
    return new Filter( column, Op.EQ, List.of( value ) );
  }

  public static Filter of( String column, Op op, Object... values ) {
    return new Filter( column, op, List.of( values ) );
  }

  /** Whether {@code value} (of the column's type) passes. */
  @SuppressWarnings( { "unchecked", "rawtypes" } )
  public boolean test( Object value ) {
    return switch ( op ) {
      case IS_NULL -> value == null;
      case IS_NOT_NULL -> value != null;
      case IN -> value != null && values.stream().anyMatch( v -> same( value, v ) );
      case EQ -> value != null && same( value, values.get( 0 ) );
      case NE -> value != null && !same( value, values.get( 0 ) );
      default -> {
        if ( value == null || !( value instanceof Comparable ) ) {
          yield false;
        }
        int c = ( (Comparable) value ).compareTo( values.get( 0 ) );
        yield switch ( op ) {
          case LT -> c < 0;
          case LE -> c <= 0;
          case GT -> c > 0;
          default -> c >= 0;
        };
      }
    };
  }

  private static boolean same( Object a, Object b ) {
    if ( a instanceof java.math.BigDecimal x && b instanceof java.math.BigDecimal y ) {
      return x.compareTo( y ) == 0;
    }
    if ( a instanceof byte[] x && b instanceof byte[] y ) {
      return java.util.Arrays.equals( x, y );
    }
    return a.equals( b );
  }
}
