/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import java.util.Locale;

/**
 * An MDX query to run as the current user (CWBA-891).
 *
 * @param catalog the catalog to run it in
 * @param mdx the query text
 * @param locale the locale for captions and formats; null for the server's default
 * @param maxCells the most cells to return, 1 or more; the result says when it was cut
 */
public record MdxRequest( String catalog, String mdx, Locale locale, int maxCells ) {

  public MdxRequest {
    if ( catalog == null || catalog.isBlank() ) {
      throw new IllegalArgumentException( "A query needs a catalog" );
    }
    if ( mdx == null || mdx.isBlank() ) {
      throw new IllegalArgumentException( "A query needs MDX text" );
    }
    if ( maxCells < 1 ) {
      throw new IllegalArgumentException( "maxCells must be 1 or more, not " + maxCells );
    }
  }
}
