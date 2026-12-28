/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import java.util.List;

/**
 * The structure of a cube as a query builder needs it (CWBA-891).
 *
 * @param catalog the catalog's name
 * @param name the cube's name
 * @param caption the text to show; the name when the cube has none
 * @param dimensions the dimensions, in order; never null
 * @param measures the measures, in order; never null
 */
public record CubeInfo( String catalog, String name, String caption, List<Dimension> dimensions,
                        List<Measure> measures ) {

  /** A dimension and its hierarchies. */
  public record Dimension( String name, String caption, List<Hierarchy> hierarchies ) {
    public Dimension {
      requireName( name, "dimension" );
      caption = caption == null ? name : caption;
      hierarchies = hierarchies == null ? List.of() : List.copyOf( hierarchies );
    }
  }

  /** A hierarchy and its levels, from the top down. */
  public record Hierarchy( String uniqueName, String caption, List<Level> levels ) {
    public Hierarchy {
      requireName( uniqueName, "hierarchy" );
      caption = caption == null ? uniqueName : caption;
      levels = levels == null ? List.of() : List.copyOf( levels );
    }
  }

  /** A level of a hierarchy. */
  public record Level( String uniqueName, String caption ) {
    public Level {
      requireName( uniqueName, "level" );
      caption = caption == null ? uniqueName : caption;
    }
  }

  /** A measure. {@code formatString} is the engine's format for its values; null when it has none. */
  public record Measure( String uniqueName, String caption, String formatString ) {
    public Measure {
      requireName( uniqueName, "measure" );
      caption = caption == null ? uniqueName : caption;
    }
  }

  public CubeInfo {
    requireName( catalog, "catalog" );
    requireName( name, "cube" );
    caption = caption == null ? name : caption;
    dimensions = dimensions == null ? List.of() : List.copyOf( dimensions );
    measures = measures == null ? List.of() : List.copyOf( measures );
  }

  private static void requireName( String name, String what ) {
    if ( name == null || name.isBlank() ) {
      throw new IllegalArgumentException( "A " + what + " has a name" );
    }
  }
}
