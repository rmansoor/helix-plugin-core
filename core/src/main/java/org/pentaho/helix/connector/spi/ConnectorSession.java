/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.List;

/**
 * One connection's session with a native connector (CWBA-626). Used by one thread at a time; close it when done. Every
 * method throws {@link ConnectorException} with a safe message.
 */
public interface ConnectorSession extends AutoCloseable {

  /** Reaches the source and checks the settings and credentials. */
  void test();

  /** The namespaces with tables; a source with only one gives {@link Namespace#DEFAULT}. */
  List<Namespace> namespaces();

  /** The tables of a namespace. */
  List<TableRef> tables( Namespace namespace );

  /** A table's columns with their portable types. */
  TableSchema describe( TableRef table );

  /**
   * Reads a table. The rows hold exactly the requested columns (all when none), pass every filter and are no more than
   * the limit; a connector that can't push something down applies it with {@link Rows#apply}.
   */
  RowStream read( TableRef table, ReadRequest request );

  /**
   * Writes rows to a table. A connector without the {@code write} capability (or the one {@code mode} needs) throws
   * with reason UNSUPPORTED; that is the default.
   *
   * <p>The server calls {@link #write(TableRef, WriteRequest, RowStream)}, which comes here by default. A connector
   * that only overrides this method gets the mode and not the key columns: for UPSERT it matches on the table's own
   * key, as before CWBA-727. Override the {@code WriteRequest} form to honour the requested keys.
   */
  default WriteResult write( TableRef table, WriteMode mode, RowStream rows ) {
    throw new ConnectorException( ConnectorException.Reason.UNSUPPORTED, "This connector can't write" );
  }

  /**
   * Writes rows to a table as {@code request} says (CWBA-727): the mode, and for UPSERT the key columns rows are
   * matched on. The default calls {@link #write(TableRef, WriteMode, RowStream)} with the request's mode, so a
   * connector written before this method behaves as it did. A connector that declares {@code upsert} should override
   * this one, check the keys with {@link WriteRequest#checkAgainst} and match on them.
   *
   * <p>REPLACE through a connector that declares {@code transactions} must be atomic: readers see the old rows or the
   * new ones, and a failure leaves the old rows. See {@link WriteMode#REPLACE}.
   */
  default WriteResult write( TableRef table, WriteRequest request, RowStream rows ) {
    return write( table, request.mode(), rows );
  }

  @Override
  void close();
}
