/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.time.Instant;
import java.util.List;

/**
 * Where a run is and what it has done so far (CWBA-883).
 *
 * @param runId the run's id
 * @param state the state
 * @param startedAt when the run started
 * @param finishedAt when it ended; null while it has not
 * @param steps the steps or entries, in the pipeline's order; never null
 * @param error the first error's message when the state is FAILED, safe to show; null otherwise
 */
public record RunStatus( String runId, RunState state, Instant startedAt, Instant finishedAt, List<StepStatus> steps,
                         String error ) {

  public RunStatus {
    if ( runId == null || runId.isBlank() ) {
      throw new IllegalArgumentException( "A run has an id" );
    }
    if ( state == null ) {
      throw new IllegalArgumentException( "A run has a state" );
    }
    if ( state.ended() != ( finishedAt != null ) ) {
      throw new IllegalArgumentException( "A run has an end time exactly when its state is an end state" );
    }
    steps = steps == null ? List.of() : List.copyOf( steps );
  }
}
