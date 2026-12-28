/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.util.List;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;

/**
 * One connection to the connector's test source, seen the same way for JDBC and native connectors, so each check is
 * written once. Errors come out as the connector throws them ({@code SQLException}, {@code ConnectorException}).
 */
interface Source extends AutoCloseable {

  /** Opens the connection and proves it works: what Test connection does. */
  void test() throws Exception;

  /** Every table, in every namespace. */
  List<TableRef> tables() throws Exception;

  TableSchema describe( TableRef table ) throws Exception;

  List<Object[]> read( TableRef table, ReadRequest request ) throws Exception;

  /** Writes {@code rows}; a connector that can't throws its UNSUPPORTED error. */
  long write( TableSchema schema, WriteMode mode, List<Object[]> rows ) throws Exception;

  @Override
  void close();
}
