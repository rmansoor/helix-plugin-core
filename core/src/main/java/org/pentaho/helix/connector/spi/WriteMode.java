package org.pentaho.helix.connector.spi;

/** How rows are written to a table (CWBA-626); a connector lists the ones it can do in its descriptor. */
public enum WriteMode {
  /** Add the rows. */
  APPEND,
  /** Replace the table's rows with these. */
  REPLACE,
  /** Insert or update by the table's key (the connector's {@code upsert} capability). */
  UPSERT
}
