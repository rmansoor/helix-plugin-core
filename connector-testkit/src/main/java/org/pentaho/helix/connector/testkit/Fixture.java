/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;

/**
 * The table a connector's test source holds for the kit: its name, its columns with the portable type each must map to,
 * and its rows as portable values (see {@link PortableType}; {@code null} for SQL null).
 *
 * <p>Make it with one row per type the source supports: strings with Unicode, decimals, dates, timestamps with and
 * without a zone, nulls, binary. The first column must be a key: no nulls and no repeats. The read checks filter on it.
 *
 * @param table      where the table is, as the connector names it
 * @param columns    every column, in table order, with its expected portable type
 * @param rows       every row, in any order
 * @param writeTable an empty table with the same columns that the write checks may fill and empty, or {@code null}
 *                   when the connector doesn't write
 */
public record Fixture( TableRef table, List<Column> columns, List<Object[]> rows, TableRef writeTable ) {

  public Fixture {
    Objects.requireNonNull( table, "table" );
    columns = List.copyOf( columns );
    rows = List.copyOf( rows );
    if ( columns.isEmpty() ) {
      throw new IllegalArgumentException( "a fixture needs columns" );
    }
    if ( rows.size() < 2 ) {
      throw new IllegalArgumentException( "a fixture needs at least two rows, so filters and limits show" );
    }
    TableSchema schema = new TableSchema( table, columns );
    List<Object> keys = new ArrayList<>();
    for ( Object[] row : rows ) {
      if ( row.length != columns.size() ) {
        throw new IllegalArgumentException( "a fixture row has " + row.length + " values for " + columns.size()
          + " columns" );
      }
      try {
        org.pentaho.helix.connector.spi.Rows.check( schema, row );
      } catch ( org.pentaho.helix.connector.spi.ConnectorException e ) {
        throw new IllegalArgumentException( "a fixture row doesn't fit its columns: " + e.getMessage(), e );
      }
      if ( row[ 0 ] == null || keys.stream().anyMatch( k -> Values.same( k, row[ 0 ] ) ) ) {
        throw new IllegalArgumentException( "the first column is the key: no nulls and no repeats" );
      }
      keys.add( row[ 0 ] );
    }
  }

  public static Fixture of( TableRef table, List<Column> columns, List<Object[]> rows ) {
    return new Fixture( table, columns, rows, null );
  }

  public Fixture withWriteTable( TableRef writeTable ) {
    return new Fixture( table, columns, rows, writeTable );
  }

  public TableSchema schema() {
    return new TableSchema( table, columns );
  }

  public List<String> names() {
    return columns.stream().map( Column::name ).toList();
  }
}
