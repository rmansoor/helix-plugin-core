/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.Filter;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;

/**
 * A JDBC connector reached the way the platform reaches it: through the registry's connector (never DriverManager or
 * Class.forName), with the URL from the descriptor's template and the user, password and other settings as properties.
 * Reads are plain SELECTs with quoted names; replace is a delete (with a WHERE clause, which some databases, ClickHouse
 * among them, require) and insert in one transaction. Upsert is dialect SQL
 * the platform owns, so it's left to the platform's checks.
 */
final class JdbcSource implements Source {

  private final ConnectorRegistry.Connector connector;
  private final String url;
  private final Properties properties;
  private final String validationQuery;
  private Connection connection;

  JdbcSource( ConnectorRegistry.Connector connector, String url, Properties properties ) {
    this.connector = connector;
    this.url = url;
    this.properties = properties;
    this.validationQuery = connector.descriptor().jdbc().validationQuery();
  }

  private Connection connection() throws SQLException {
    if ( connection == null ) {
      connection = connector.connect( url, properties );
      if ( connection == null ) {
        throw new SQLException( "the driver doesn't accept the URL its own template made" );
      }
    }
    return connection;
  }

  @Override
  public void test() throws SQLException {
    Connection c = connection();
    if ( validationQuery != null && !validationQuery.isBlank() ) {
      try ( Statement s = c.createStatement(); ResultSet rs = s.executeQuery( validationQuery ) ) {
        if ( !rs.next() ) {
          throw new SQLException( "the validation query gave no row" );
        }
      }
    } else if ( !c.isValid( 10 ) ) {
      throw new SQLException( "the connection isn't valid" );
    }
  }

  @Override
  public List<TableRef> tables() throws SQLException {
    List<TableRef> out = new ArrayList<>();
    try ( ResultSet rs = connection().getMetaData().getTables( null, null, "%", new String[] { "TABLE", "VIEW" } ) ) {
      while ( rs.next() ) {
        String schema = rs.getString( "TABLE_SCHEM" );
        out.add( new TableRef( schema == null || schema.isEmpty() ? Namespace.DEFAULT : Namespace.of( schema ),
          rs.getString( "TABLE_NAME" ) ) );
      }
    }
    return out;
  }

  @Override
  public TableSchema describe( TableRef table ) throws SQLException {
    List<Column> columns = new ArrayList<>();
    try ( ResultSet rs = connection().getMetaData().getColumns( null, schema( table ), table.name(), "%" ) ) {
      while ( rs.next() ) {
        String name = rs.getString( "COLUMN_NAME" );
        PortableType type = JdbcTypes.portable( rs.getInt( "DATA_TYPE" ), rs.getString( "TYPE_NAME" ) );
        if ( type == null ) {
          throw new ConnectorException( ConnectorException.Reason.UNSUPPORTED, "column " + name + " has type "
            + rs.getString( "TYPE_NAME" ) + ", which has no portable type" );
        }
        int precision = type == PortableType.DECIMAL ? Math.max( 0, rs.getInt( "COLUMN_SIZE" ) ) : 0;
        int scale = type == PortableType.DECIMAL ? Math.max( 0, rs.getInt( "DECIMAL_DIGITS" ) ) : 0;
        columns.add( new Column( name, type, precision, Math.min( scale, precision ), rs.getInt( "NULLABLE" )
          != DatabaseMetaData.columnNoNulls ) );
      }
    }
    if ( columns.isEmpty() ) {
      throw new ConnectorException( ConnectorException.Reason.NOT_FOUND, "no table " + table );
    }
    return new TableSchema( table, columns );
  }

  @Override
  public List<Object[]> read( TableRef table, ReadRequest request ) throws SQLException {
    TableSchema full = describe( table );
    TableSchema schema = request.columns().isEmpty() ? full : full.project( request.columns() );
    String q = quote();
    StringBuilder sql = new StringBuilder( "SELECT " )
      .append( schema.columns().stream().map( c -> q + c.name() + q ).collect( Collectors.joining( ", " ) ) )
      .append( " FROM " ).append( name( table, q ) );
    List<Object> params = new ArrayList<>();
    for ( int i = 0; i < request.filters().size(); i++ ) {
      Filter f = request.filters().get( i );
      sql.append( i == 0 ? " WHERE " : " AND " ).append( q ).append( f.column() ).append( q );
      switch ( f.op() ) {
        case IS_NULL -> sql.append( " IS NULL" );
        case IS_NOT_NULL -> sql.append( " IS NOT NULL" );
        case IN -> sql.append( f.values().stream().map( v -> "?" ).collect( Collectors.joining( ", ", " IN (", ")" ) ) );
        default -> sql.append( switch ( f.op() ) {
          case EQ -> " = ?";
          case NE -> " <> ?";
          case LT -> " < ?";
          case LE -> " <= ?";
          case GT -> " > ?";
          default -> " >= ?";
        } );
      }
      if ( f.op() != Filter.Op.IS_NULL && f.op() != Filter.Op.IS_NOT_NULL ) {
        params.addAll( f.values() );
      }
    }
    List<Object[]> rows = new ArrayList<>();
    try ( PreparedStatement ps = connection().prepareStatement( sql.toString() ) ) {
      for ( int i = 0; i < params.size(); i++ ) {
        JdbcTypes.bind( ps, i + 1, params.get( i ) );
      }
      if ( request.limit() > 0 ) {
        ps.setMaxRows( (int) Math.min( Integer.MAX_VALUE, request.limit() ) );
      }
      try ( ResultSet rs = ps.executeQuery() ) {
        while ( rs.next() ) {
          Object[] row = new Object[ schema.columns().size() ];
          for ( int i = 0; i < row.length; i++ ) {
            row[ i ] = JdbcTypes.read( rs, i + 1, schema.columns().get( i ).type() );
          }
          rows.add( row );
        }
      }
    }
    return rows;
  }

  @Override
  public long write( TableSchema schema, WriteMode mode, List<Object[]> rows ) throws SQLException {
    if ( mode == WriteMode.UPSERT ) {
      throw new ConnectorException( ConnectorException.Reason.UNSUPPORTED, "upsert through JDBC is the platform's" );
    }
    Connection c = connection();
    String q = quote();
    String insert = "INSERT INTO " + name( schema.table(), q ) + " (" + schema.columns().stream()
      .map( col -> q + col.name() + q ).collect( Collectors.joining( ", " ) ) + ") VALUES (" + schema.columns()
      .stream().map( col -> "?" ).collect( Collectors.joining( ", " ) ) + ")";
    boolean auto = c.getAutoCommit();
    c.setAutoCommit( false );
    try {
      if ( mode == WriteMode.REPLACE ) {
        try ( Statement s = c.createStatement() ) {
          s.executeUpdate( "DELETE FROM " + name( schema.table(), q ) + " WHERE 1 = 1" );
        }
      }
      long n = 0;
      try ( PreparedStatement ps = c.prepareStatement( insert ) ) {
        for ( Object[] row : rows ) {
          for ( int i = 0; i < row.length; i++ ) {
            JdbcTypes.bind( ps, i + 1, row[ i ] );
          }
          n += ps.executeUpdate();
        }
      }
      c.commit();
      return n;
    } catch ( SQLException | RuntimeException e ) {
      c.rollback();
      throw e;
    } finally {
      c.setAutoCommit( auto );
    }
  }

  private String quote() throws SQLException {
    String q = connection().getMetaData().getIdentifierQuoteString();
    return q == null || q.isBlank() ? "" : q.trim();
  }

  private static String schema( TableRef t ) {
    return t.namespace().path().isEmpty() ? null : t.namespace().path().get( t.namespace().path().size() - 1 );
  }

  private static String name( TableRef t, String q ) {
    String s = schema( t );
    return ( s == null ? "" : q + s + q + "." ) + q + t.name() + q;
  }

  @Override
  public void close() {
    if ( connection != null ) {
      try {
        connection.close();
      } catch ( SQLException ignored ) {
        // closing
      }
      connection = null;
    }
  }
}
