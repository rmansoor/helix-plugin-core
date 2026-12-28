/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * How to write rows to a table (CWBA-727): the mode, and for {@link WriteMode#UPSERT} the key columns a row is matched
 * on. A row whose key values match a row already in the table replaces it; any other row is added.
 *
 * <p>Key columns are required for UPSERT and refused for the other modes; each is named once and none is blank. A bad
 * request is refused with reason {@link ConnectorException.Reason#CONFIG}, before anything is written.
 *
 * @param mode how the rows are written
 * @param keys the key columns, in order; empty unless the mode is UPSERT
 */
public record WriteRequest( WriteMode mode, List<String> keys ) {

  public WriteRequest {
    if ( mode == null ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "Choose how to write the rows" );
    }
    keys = keys == null ? List.of() : List.copyOf( keys );
    Set<String> seen = new HashSet<>();
    for ( String k : keys ) {
      if ( k == null || k.isBlank() ) {
        throw new ConnectorException( ConnectorException.Reason.CONFIG, "A key column has no name" );
      }
      if ( !seen.add( k ) ) {
        throw new ConnectorException( ConnectorException.Reason.CONFIG, "The key column " + k + " is named twice" );
      }
    }
    if ( mode == WriteMode.UPSERT && keys.isEmpty() ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG,
        "UPSERT needs the key columns that rows are matched on" );
    }
    if ( mode != WriteMode.UPSERT && !keys.isEmpty() ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "Key columns are only for UPSERT" );
    }
  }

  /** An APPEND or REPLACE request. */
  public static WriteRequest of( WriteMode mode ) {
    return new WriteRequest( mode, List.of() );
  }

  /** An UPSERT matched on {@code keys}. */
  public static WriteRequest upsert( String... keys ) {
    return new WriteRequest( WriteMode.UPSERT, List.of( keys ) );
  }

  /**
   * Checks that every key column is a column of {@code schema}, so a connector (or the server) can refuse a request
   * with reason CONFIG before it writes anything.
   */
  public WriteRequest checkAgainst( TableSchema schema ) {
    for ( String k : keys ) {
      if ( schema.columns().stream().noneMatch( c -> c.name().equals( k ) ) ) {
        throw new ConnectorException( ConnectorException.Reason.CONFIG, "The key column " + k + " isn't a column of "
          + schema.table() );
      }
    }
    return this;
  }
}
