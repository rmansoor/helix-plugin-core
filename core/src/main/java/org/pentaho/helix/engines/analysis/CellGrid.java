/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import java.util.List;

/**
 * The result of an MDX query as plain values (CWBA-891).
 *
 * <p>Each axis has positions; a position is a tuple of members. {@code cells} are in the order of the engine's cell
 * set: the first axis varies fastest. A query with no axes has one cell. When {@code truncated} is true there are fewer
 * cells than the axes describe (the query asked for more than {@code maxCells}); the cells that are there are the
 * first ones in that order.
 *
 * @param axes the axes in order (columns, rows, pages, and so on); never null
 * @param cells the cells; never null
 * @param truncated true when cells were left out
 */
public record CellGrid( List<Axis> axes, List<Cell> cells, boolean truncated ) {

  /** One axis: its positions in order. */
  public record Axis( List<Position> positions ) {
    public Axis {
      positions = positions == null ? List.of() : List.copyOf( positions );
    }
  }

  /** A position on an axis: one member for each hierarchy on the axis. */
  public record Position( List<Member> members ) {
    public Position {
      members = members == null ? List.of() : List.copyOf( members );
      if ( members.isEmpty() ) {
        throw new IllegalArgumentException( "A position has at least one member" );
      }
    }
  }

  /** A member: its unique name, the text to show, and the name of its level. */
  public record Member( String uniqueName, String caption, String level ) {
    public Member {
      if ( uniqueName == null || uniqueName.isBlank() ) {
        throw new IllegalArgumentException( "A member has a unique name" );
      }
      caption = caption == null ? uniqueName : caption;
    }
  }

  /** A cell: the value (a JDK type: number, text, boolean or null for an empty cell) and its formatted text. */
  public record Cell( Object value, String formatted ) { }

  public CellGrid {
    axes = axes == null ? List.of() : List.copyOf( axes );
    cells = cells == null ? List.of() : List.copyOf( cells );
    long expected = 1;
    for ( Axis axis : axes ) {
      expected *= axis.positions().size();
    }
    if ( truncated ? cells.size() >= expected && expected > 0 : cells.size() != expected ) {
      throw new IllegalArgumentException( truncated
        ? "A grid that was cut has fewer cells than its axes describe (" + expected + ")"
        : "A grid has one cell for each combination of positions (" + expected + "), not " + cells.size() );
    }
  }
}
