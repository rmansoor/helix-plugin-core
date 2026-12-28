/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.util.ArrayList;
import java.util.List;

/**
 * Rows a transformation produced (CWBA-883).
 *
 * @param columns the columns in order
 * @param rows the rows; each row has one value per column; a value is a JDK type (text, number, date, boolean, byte
 *   array) or null; never null
 * @param truncated true when the transformation had more rows than {@code maxRows}
 */
public record RowPage( List<Column> columns, List<List<Object>> rows, boolean truncated ) {

  /** A column: its name and the Java class name of its values ({@code java.lang.String}, {@code java.util.Date}, ...). */
  public record Column( String name, String type ) {
    public Column {
      if ( name == null || name.isBlank() ) {
        throw new IllegalArgumentException( "A column has a name" );
      }
      if ( type == null || type.isBlank() ) {
        throw new IllegalArgumentException( "The column " + name + " has no type" );
      }
    }
  }

  public RowPage {
    columns = columns == null ? List.of() : List.copyOf( columns );
    List<List<Object>> copy = new ArrayList<>();
    if ( rows != null ) {
      for ( List<Object> row : rows ) {
        if ( row == null || row.size() != columns.size() ) {
          throw new IllegalArgumentException( "Every row has one value per column (" + columns.size() + ")" );
        }
        copy.add( java.util.Collections.unmodifiableList( new ArrayList<>( row ) ) );
      }
    }
    rows = java.util.Collections.unmodifiableList( copy );
  }
}
