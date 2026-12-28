/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.Objects;

/**
 * A column of a table (CWBA-626). {@code precision} and {@code scale} matter for {@link PortableType#DECIMAL} (and
 * {@code precision} as a maximum length for strings and binary); 0 means unknown.
 */
public record Column( String name, PortableType type, int precision, int scale, boolean nullable ) {

  public Column {
    Objects.requireNonNull( name, "name" );
    Objects.requireNonNull( type, "type" );
    if ( name.isBlank() ) {
      throw new IllegalArgumentException( "a column needs a name" );
    }
    if ( precision < 0 || scale < 0 || precision > 0 && scale > precision ) {
      throw new IllegalArgumentException( "bad precision/scale for " + name + ": " + precision + "," + scale );
    }
  }

  public static Column of( String name, PortableType type ) {
    return new Column( name, type, 0, 0, true );
  }
}
