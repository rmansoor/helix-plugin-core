/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.Rows;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.connector.spi.WriteRequest;
import org.pentaho.helix.connector.spi.WriteResult;

/**
 * The write contract of CWBA-727: a {@link WriteRequest} carries the mode and UPSERT's key columns, and a connector
 * written before it (only the mode form) keeps working through the default.
 */
class WriteRequestContractTest {

  private static final TableSchema SCHEMA = new TableSchema( TableRef.of( "t" ), List.of(
    Column.of( "id", org.pentaho.helix.connector.spi.PortableType.INTEGER ),
    Column.of( "name", org.pentaho.helix.connector.spi.PortableType.STRING ) ) );

  @Test
  void upsertWithoutKeysIsRefusedAsConfig() {
    ConnectorException e = assertThrows( ConnectorException.class, () -> new WriteRequest( WriteMode.UPSERT,
      List.of() ) );
    assertEquals( Reason.CONFIG, e.reason() );
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> WriteRequest.upsert() ).reason() );
  }

  @Test
  void keysAreOnlyForUpsertAndNamedOnce() {
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class,
      () -> new WriteRequest( WriteMode.APPEND, List.of( "id" ) ) ).reason() );
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class,
      () -> new WriteRequest( WriteMode.REPLACE, List.of( "id" ) ) ).reason() );
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> WriteRequest.upsert( "id", "id" ) )
      .reason() );
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> WriteRequest.upsert( " " ) ).reason() );
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> new WriteRequest( null, null ) )
      .reason() );
    assertEquals( List.of(), WriteRequest.of( WriteMode.APPEND ).keys() );
  }

  @Test
  void keysMustBeColumnsOfTheTable() {
    WriteRequest ok = WriteRequest.upsert( "id" );
    assertEquals( ok, ok.checkAgainst( SCHEMA ) );
    ConnectorException e = assertThrows( ConnectorException.class,
      () -> WriteRequest.upsert( "code" ).checkAgainst( SCHEMA ) );
    assertEquals( Reason.CONFIG, e.reason() );
  }

  @Test
  void aConnectorWrittenBeforeTheRequestGetsItsModeThroughTheDefault() {
    OldStyle s = new OldStyle();
    for ( WriteMode m : WriteMode.values() ) {
      WriteRequest r = m == WriteMode.UPSERT ? WriteRequest.upsert( "id" ) : WriteRequest.of( m );
      assertEquals( 1, s.write( SCHEMA.table(), r, rows() ).rowsWritten() );
    }
    assertEquals( List.of( WriteMode.APPEND, WriteMode.REPLACE, WriteMode.UPSERT ), s.modes );
  }

  @Test
  void aConnectorThatCantWriteStillRefusesWithUnsupported() {
    ConnectorSession s = new NoWrite();
    assertEquals( Reason.UNSUPPORTED, assertThrows( ConnectorException.class,
      () -> s.write( SCHEMA.table(), WriteRequest.of( WriteMode.APPEND ), rows() ) ).reason() );
    assertEquals( Reason.UNSUPPORTED, assertThrows( ConnectorException.class,
      () -> s.write( SCHEMA.table(), WriteRequest.upsert( "id" ), rows() ) ).reason() );
  }

  @Test
  void aConnectorThatOverridesTheRequestFormSeesTheKeys() {
    Keyed s = new Keyed();
    s.write( SCHEMA.table(), WriteRequest.upsert( "id", "name" ), rows() );
    assertEquals( List.of( "id", "name" ), s.keys );
  }

  private static RowStream rows() {
    return Rows.of( SCHEMA, List.<Object[]>of( new Object[] { 1L, "a" } ) );
  }

  private static long drain( RowStream rows ) {
    long n = 0;
    try ( rows ) {
      while ( rows.next() != null ) {
        n++;
      }
    }
    return n;
  }

  /** Implements only the read side. */
  private static class NoWrite implements ConnectorSession {
    @Override public void test() { }

    @Override public List<Namespace> namespaces() {
      return List.of( Namespace.DEFAULT );
    }

    @Override public List<TableRef> tables( Namespace namespace ) {
      return List.of( SCHEMA.table() );
    }

    @Override public TableSchema describe( TableRef table ) {
      return SCHEMA;
    }

    @Override public RowStream read( TableRef table, ReadRequest request ) {
      return Rows.of( SCHEMA, List.of() );
    }

    @Override public void close() { }
  }

  /** A connector from before CWBA-727: it overrides only write(table, mode, rows). */
  private static final class OldStyle extends NoWrite {
    final List<WriteMode> modes = new ArrayList<>();

    @Override public WriteResult write( TableRef table, WriteMode mode, RowStream rows ) {
      modes.add( mode );
      return new WriteResult( drain( rows ) );
    }
  }

  /** A connector that honours the keys. */
  private static final class Keyed extends NoWrite {
    List<String> keys;

    @Override public WriteResult write( TableRef table, WriteRequest request, RowStream rows ) {
      keys = request.checkAgainst( SCHEMA ).keys();
      return new WriteResult( drain( rows ) );
    }
  }

}
