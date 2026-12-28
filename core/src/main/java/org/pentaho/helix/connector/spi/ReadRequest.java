/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.List;

/**
 * What to read (CWBA-626): the columns (all when empty), filters combined with AND, and the most rows (0 = all). A
 * connector that can push some of it down to the source does so; {@link Rows#apply} does the rest, so every connector
 * gives the same rows for the same request.
 */
public record ReadRequest( List<String> columns, List<Filter> filters, long limit ) {

  public static final ReadRequest ALL = new ReadRequest( List.of(), List.of(), 0 );

  public ReadRequest {
    columns = columns == null ? List.of() : List.copyOf( columns );
    filters = filters == null ? List.of() : List.copyOf( filters );
    if ( limit < 0 ) {
      throw new IllegalArgumentException( "limit can't be negative" );
    }
  }

  public ReadRequest withColumns( String... names ) {
    return new ReadRequest( List.of( names ), filters, limit );
  }

  public ReadRequest withFilters( Filter... f ) {
    return new ReadRequest( columns, List.of( f ), limit );
  }

  public ReadRequest withLimit( long n ) {
    return new ReadRequest( columns, filters, n );
  }
}
