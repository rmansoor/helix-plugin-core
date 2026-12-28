/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.pentaho.helix.connector.spi.ConnectionSettings;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.Rows;
import org.pentaho.helix.connector.spi.SecretResolver;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.connector.spi.WriteRequest;

/** A native connector through its SPI, made in the connector's own class loader by the registry. */
final class NativeSource implements Source {

  private final SourceConnector connector;
  private final ConnectionSettings settings;
  private final SecretResolver secrets;
  private final ConnectorContext context;
  private ConnectorSession session;

  NativeSource( SourceConnector connector, Map<String, String> settings, Map<String, String> secrets,
                ConnectorContext context ) {
    this.connector = connector;
    this.settings = new ConnectionSettings( settings );
    this.secrets = secrets::get;
    this.context = context;
  }

  private ConnectorSession session() {
    if ( session == null ) {
      session = connector.open( settings, secrets, context );
    }
    return session;
  }

  @Override
  public void test() {
    session().test();
  }

  @Override
  public List<TableRef> tables() {
    List<TableRef> out = new ArrayList<>();
    for ( Namespace n : session().namespaces() ) {
      out.addAll( session().tables( n ) );
    }
    return out;
  }

  @Override
  public TableSchema describe( TableRef table ) {
    return session().describe( table );
  }

  @Override
  public List<Object[]> read( TableRef table, ReadRequest request ) {
    List<Object[]> rows = new ArrayList<>();
    try ( RowStream s = session().read( table, request ) ) {
      for ( Object[] r = s.next(); r != null; r = s.next() ) {
        Rows.check( s.schema(), r );
        rows.add( r );
      }
    }
    return rows;
  }

  @Override
  public long write( TableSchema schema, WriteMode mode, List<Object[]> rows ) {
    // UPSERT matches on the fixture's key, its first column (CWBA-727).
    WriteRequest request = mode == WriteMode.UPSERT
      ? WriteRequest.upsert( schema.columns().get( 0 ).name() ).checkAgainst( schema )
      : WriteRequest.of( mode );
    return session().write( schema.table(), request, Rows.of( schema, rows ) ).rowsWritten();
  }

  @Override
  public void close() {
    if ( session != null ) {
      session.close();
      session = null;
    }
  }
}
