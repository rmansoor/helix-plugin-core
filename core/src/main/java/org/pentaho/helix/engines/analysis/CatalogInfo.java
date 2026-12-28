/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import java.util.List;

/**
 * A catalog (a published schema) the current user may see (CWBA-891).
 *
 * @param name the catalog's name
 * @param dataSource the name of the data source its cubes read from; null when it has none
 * @param cubes the names of its cubes the user may see, in order; never null
 */
public record CatalogInfo( String name, String dataSource, List<String> cubes ) {

  public CatalogInfo {
    if ( name == null || name.isBlank() ) {
      throw new IllegalArgumentException( "A catalog has a name" );
    }
    cubes = cubes == null ? List.of() : List.copyOf( cubes );
  }
}
