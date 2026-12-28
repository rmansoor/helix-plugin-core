/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

/** How rows are written to a table (CWBA-626); a connector lists the ones it can do in its descriptor. */
public enum WriteMode {
  /** Add the rows. */
  APPEND,
  /**
   * Replace the table's rows with these (the {@code replace} capability). A connector that also declares {@code
   * transactions} promises the replace is atomic: anyone reading the table sees the old rows or the new ones, never an
   * empty or half-written table, and a failed replace leaves the old rows. Helix replaces only through connectors that
   * declare both; one that declares only {@code replace} gets APPEND.
   */
  REPLACE,
  /**
   * Insert or update (the {@code upsert} capability): a row whose key values match a row in the table replaces it, any
   * other row is added. The key columns come with the {@link WriteRequest}.
   */
  UPSERT
}
