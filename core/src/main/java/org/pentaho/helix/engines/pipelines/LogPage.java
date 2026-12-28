/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.util.List;

/**
 * A part of a run's log (CWBA-883). Ask again with {@code nextLine} to get what came after.
 *
 * @param runId the run's id
 * @param fromLine the number of the first line in {@code lines}, counted from 0
 * @param lines the lines; never null
 * @param nextLine the number to ask for next: {@code fromLine} plus the lines returned
 * @param ended true when the run is over and there is no more log after these lines
 */
public record LogPage( String runId, long fromLine, List<String> lines, long nextLine, boolean ended ) {

  public LogPage {
    if ( fromLine < 0 ) {
      throw new IllegalArgumentException( "fromLine is 0 or more" );
    }
    lines = lines == null ? List.of() : List.copyOf( lines );
    if ( nextLine != fromLine + lines.size() ) {
      throw new IllegalArgumentException( "nextLine is fromLine plus the number of lines" );
    }
  }
}
