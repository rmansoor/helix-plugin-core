/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.List;
import java.util.Optional;

/** A table's columns, in order (CWBA-626). Rows are {@code Object[]} in this order. */
public record TableSchema( TableRef table, List<Column> columns ) {

  public TableSchema {
    columns = List.copyOf( columns );
    java.util.Set<String> seen = new java.util.HashSet<>();
    for ( Column c : columns ) {
      if ( !seen.add( c.name().toLowerCase( java.util.Locale.ROOT ) ) ) {
        throw new IllegalArgumentException( "column " + c.name() + " is there twice in " + table );
      }
    }
  }

  /** The index of the column of that name (case ignored), or -1. */
  public int indexOf( String name ) {
    for ( int i = 0; i < columns.size(); i++ ) {
      if ( columns.get( i ).name().equalsIgnoreCase( name ) ) {
        return i;
      }
    }
    return -1;
  }

  public Optional<Column> column( String name ) {
    int i = indexOf( name );
    return i < 0 ? Optional.empty() : Optional.of( columns.get( i ) );
  }

  /**
   * The schema of the named columns, in that order; all columns when {@code names} is empty.
   *
   * @throws ConnectorException when a name isn't a column
   */
  public TableSchema project( List<String> names ) {
    if ( names == null || names.isEmpty() ) {
      return this;
    }
    List<Column> out = new java.util.ArrayList<>();
    for ( String n : names ) {
      out.add( column( n ).orElseThrow( () -> new ConnectorException( ConnectorException.Reason.CONFIG,
        "The table " + table + " has no column " + n ) ) );
    }
    return new TableSchema( table, out );
  }
}
