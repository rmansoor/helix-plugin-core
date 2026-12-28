/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.Rows;
import org.pentaho.helix.connector.spi.SecretResolver;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/** One connection's session (CWBA-626 sample). Rows are parsed as they arrive; nothing waits for the whole file. */
final class CsvHttpSession implements ConnectorSession {

  private final URI base;
  private final List<String> tables;
  private final SecretResolver secrets;
  private final ConnectorContext context;
  private final HttpClient http;

  CsvHttpSession( URI base, List<String> tables, SecretResolver secrets, ConnectorContext context ) {
    this.base = base;
    this.tables = List.copyOf( tables );
    this.secrets = secrets;
    this.context = context;
    // redirects are not followed: a redirect could take the token to another host
    this.http = HttpClient.newBuilder().connectTimeout( context.timeout() ).followRedirects( HttpClient.Redirect.NEVER )
      .build();
  }

  @Override
  public void test() {
    describe( TableRef.of( tables.get( 0 ) ) );
  }

  @Override
  public List<Namespace> namespaces() {
    return List.of( Namespace.DEFAULT );
  }

  @Override
  public List<TableRef> tables( Namespace namespace ) {
    if ( !namespace.path().isEmpty() ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no namespace " + namespace );
    }
    return tables.stream().map( TableRef::of ).toList();
  }

  @Override
  public TableSchema describe( TableRef table ) {
    try ( Open o = open( table ) ) {
      return o.schema;
    }
  }

  @Override
  public RowStream read( TableRef table, ReadRequest request ) {
    Open o = open( table );
    Iterator<Object[]> rows = new Iterator<>() {
      private Object[] next;
      private long line = 1;

      @Override
      public boolean hasNext() {
        if ( next == null ) {
          List<String> fields;
          do {
            try {
              fields = o.csv.next();
            } catch ( UncheckedIOException e ) {
              throw new ConnectorException( Reason.UNREACHABLE, "The connection broke while reading " + table );
            }
            line++;
          } while ( fields != null && fields.size() == 1 && fields.get( 0 ).isEmpty() ); // blank lines
          next = fields == null ? null : convert( o.schema, fields, line );
        }
        return next != null;
      }

      @Override
      public Object[] next() {
        if ( !hasNext() ) {
          throw new NoSuchElementException();
        }
        Object[] r = next;
        next = null;
        return r;
      }
    };
    return Rows.apply( Rows.of( o.schema, rows, o::close ), request, context.maxRows() );
  }

  @Override
  public void close() {
    // nothing held between calls
  }

  /** An open response: its header read, the body still streaming. */
  private static final class Open implements AutoCloseable {
    final InputStream body;
    final CsvReader csv;
    final TableSchema schema;

    Open( InputStream body, CsvReader csv, TableSchema schema ) {
      this.body = body;
      this.csv = csv;
      this.schema = schema;
    }

    @Override
    public void close() {
      try {
        body.close();
      } catch ( IOException ignored ) {
        // closing only
      }
    }
  }

  private Open open( TableRef table ) {
    if ( !table.namespace().path().isEmpty() || !tables.contains( table.name() ) ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no table " + table );
    }
    String b = base.toString();
    URI uri = URI.create( ( b.endsWith( "/" ) ? b : b + "/" ) + table.name() + ".csv" );
    HttpRequest.Builder rq = HttpRequest.newBuilder( uri ).timeout( context.timeout() ).GET()
      .header( "Accept", "text/csv" );
    String token = secrets.secret( "token" );
    if ( token != null && !token.isEmpty() ) {
      rq.header( "Authorization", "Bearer " + token );
    }
    HttpResponse<InputStream> rs;
    try {
      rs = http.send( rq.build(), HttpResponse.BodyHandlers.ofInputStream() );
    } catch ( HttpTimeoutException e ) {
      throw new ConnectorException( Reason.TIMEOUT, "The server didn't answer within " + context.timeout().toSeconds()
        + " s" );
    } catch ( ConnectException e ) {
      throw new ConnectorException( Reason.UNREACHABLE, "The server can't be reached" );
    } catch ( IOException e ) {
      throw new ConnectorException( Reason.UNREACHABLE, "The server can't be reached: " + e.getClass().getSimpleName() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new ConnectorException( Reason.CANCELLED, "Cancelled" );
    }
    int status = rs.statusCode();
    if ( status != 200 ) {
      try {
        rs.body().close();
      } catch ( IOException ignored ) {
        // closing only
      }
      throw switch ( status ) {
        case 401, 403 -> new ConnectorException( Reason.AUTH, "The server refused the token (HTTP " + status + ")" );
        case 404 -> new ConnectorException( Reason.NOT_FOUND, "The table " + table + " isn't on the server (HTTP 404)" );
        default -> new ConnectorException( Reason.OTHER, "The server answered HTTP " + status + " for " + table );
      };
    }
    CsvReader csv = new CsvReader( new InputStreamReader( rs.body(), StandardCharsets.UTF_8 ) );
    try {
      List<String> header = csv.next();
      if ( header == null ) {
        throw new ConnectorException( Reason.DATA, "The file for " + table + " is empty" );
      }
      List<Column> columns = new ArrayList<>();
      for ( String h : header ) {
        String name = h.trim();
        PortableType type = PortableType.STRING;
        int colon = name.lastIndexOf( ':' );
        if ( colon > 0 ) {
          type = PortableType.fromJson( name.substring( colon + 1 ) );
          if ( type == null ) {
            throw new ConnectorException( Reason.DATA, "The column " + name.substring( 0, colon ) + " of " + table
              + " has an unknown type" );
          }
          name = name.substring( 0, colon ).trim();
        }
        columns.add( Column.of( name, type ) );
      }
      return new Open( rs.body(), csv, new TableSchema( table, columns ) );
    } catch ( RuntimeException e ) {
      try {
        rs.body().close();
      } catch ( IOException ignored ) {
        // closing only
      }
      if ( e instanceof ConnectorException ce ) {
        throw ce;
      }
      if ( e instanceof IllegalArgumentException ) {
        throw new ConnectorException( Reason.DATA, "The header of " + table + " is not valid: " + e.getMessage() );
      }
      throw new ConnectorException( Reason.DATA, "The file for " + table + " could not be read" );
    }
  }

  static Object[] convert( TableSchema schema, List<String> fields, long line ) {
    List<Column> cols = schema.columns();
    if ( fields.size() != cols.size() ) {
      throw new ConnectorException( Reason.DATA, "Line " + line + " of " + schema.table() + " has " + fields.size()
        + " fields for " + cols.size() + " columns" );
    }
    Object[] row = new Object[ cols.size() ];
    for ( int i = 0; i < row.length; i++ ) {
      String v = fields.get( i );
      if ( v.isEmpty() ) {
        continue;
      }
      try {
        row[ i ] = switch ( cols.get( i ).type() ) {
          case STRING, JSON -> v;
          case INTEGER -> Long.valueOf( v.trim() );
          case DECIMAL -> new BigDecimal( v.trim() );
          case DOUBLE -> Double.valueOf( v.trim() );
          case BOOLEAN -> parseBoolean( v.trim() );
          case DATE -> LocalDate.parse( v.trim() );
          case TIMESTAMP -> LocalDateTime.parse( v.trim() );
          case TIMESTAMP_TZ -> OffsetDateTime.parse( v.trim() );
          case BINARY -> Base64.getDecoder().decode( v.trim() );
        };
      } catch ( RuntimeException e ) {
        throw new ConnectorException( Reason.DATA, "Line " + line + " of " + schema.table() + ": the "
          + cols.get( i ).name() + " value isn't a " + cols.get( i ).type().json() );
      }
    }
    return row;
  }

  private static Boolean parseBoolean( String v ) {
    return switch ( v.toLowerCase( java.util.Locale.ROOT ) ) {
      case "true", "yes", "1" -> Boolean.TRUE;
      case "false", "no", "0" -> Boolean.FALSE;
      default -> throw new IllegalArgumentException( v );
    };
  }
}
