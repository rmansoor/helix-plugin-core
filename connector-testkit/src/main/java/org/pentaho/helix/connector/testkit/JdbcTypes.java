/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Locale;
import org.pentaho.helix.connector.spi.PortableType;

/**
 * JDBC column types as portable types (CWBA-626), so a JDBC connector's fixture is checked with the same types as a
 * native one. Types with no portable match give {@code null}; the kit reports them.
 */
public final class JdbcTypes {

  private JdbcTypes() {
  }

  /** SQL Server's own type code for {@code datetimeoffset} ({@code microsoft.sql.Types.DATETIMEOFFSET}). */
  static final int MSSQL_DATETIMEOFFSET = -155;

  /**
   * The portable type of a column of {@code sqlType} (from {@code java.sql.Types}) named {@code typeName}. Several
   * drivers report a timestamp with a time zone as plain {@code TIMESTAMP} or with a code of their own (PostgreSQL's
   * {@code timestamptz}, SQL Server's {@code datetimeoffset}); the type name tells.
   */
  public static PortableType portable( int sqlType, String typeName ) {
    if ( sqlType == MSSQL_DATETIMEOFFSET || withZone( typeName ) ) {
      return PortableType.TIMESTAMP_TZ;
    }
    return switch ( sqlType ) {
      case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.CLOB,
        Types.NCLOB -> PortableType.STRING;
      case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> PortableType.INTEGER;
      case Types.DECIMAL, Types.NUMERIC -> PortableType.DECIMAL;
      case Types.REAL, Types.FLOAT, Types.DOUBLE -> PortableType.DOUBLE;
      case Types.BOOLEAN, Types.BIT -> PortableType.BOOLEAN;
      case Types.DATE -> PortableType.DATE;
      case Types.TIMESTAMP -> PortableType.TIMESTAMP;
      case Types.TIMESTAMP_WITH_TIMEZONE -> PortableType.TIMESTAMP_TZ;
      case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> PortableType.BINARY;
      default -> typeName != null && typeName.toLowerCase( Locale.ROOT ).startsWith( "json" ) ? PortableType.JSON
        : null;
    };
  }

  private static boolean withZone( String typeName ) {
    if ( typeName == null ) {
      return false;
    }
    String t = typeName.toLowerCase( Locale.ROOT ).trim();
    return t.equals( "timestamptz" ) || t.equals( "datetimeoffset" ) || t.startsWith( "timestamp with time zone" )
      || t.startsWith( "timestamp with local time zone" );
  }

  /** Column {@code i} of the current row as a portable value of {@code type}. */
  static Object read( ResultSet rs, int i, PortableType type ) throws SQLException {
    Object v = switch ( type ) {
      case STRING, JSON -> rs.getString( i );
      case INTEGER -> rs.getLong( i );
      case DECIMAL -> rs.getBigDecimal( i );
      case DOUBLE -> rs.getDouble( i );
      case BOOLEAN -> rs.getBoolean( i );
      case DATE -> rs.getObject( i, LocalDate.class );
      case TIMESTAMP -> rs.getObject( i, LocalDateTime.class );
      case TIMESTAMP_TZ -> rs.getObject( i, OffsetDateTime.class );
      case BINARY -> rs.getBytes( i );
    };
    return rs.wasNull() ? null : v;
  }

  static void bind( PreparedStatement ps, int i, Object value ) throws SQLException {
    if ( value == null ) {
      int t = Types.NULL;
      try {
        t = ps.getParameterMetaData().getParameterType( i );
      } catch ( SQLException ignored ) {
        // the driver doesn't tell; a plain null
      }
      ps.setNull( i, t );
    } else {
      ps.setObject( i, value );
    }
  }
}
