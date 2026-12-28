/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

/**
 * Rows, one at a time (CWBA-626). The reader pulls: a connector reads from its source only as fast as {@link #next()}
 * is called, so a big table never sits in memory (back-pressure). {@link #cancel()} may be called from another thread;
 * the stream then stops early, and {@link #next()} throws {@link ConnectorException} with reason CANCELLED. Always
 * close it.
 */
public interface RowStream extends AutoCloseable {

  /** The columns of the rows, in order. */
  TableSchema schema();

  /** The next row (values in {@link #schema()} order, each of its column's type), or {@code null} at the end. */
  Object[] next();

  /** Asks the stream to stop; safe from any thread, more than once. */
  void cancel();

  @Override
  void close();
}
