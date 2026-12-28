/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.time.Instant;

/**
 * A run that was started (CWBA-883): ask {@link PipelineService#status} with its id.
 *
 * @param runId the run's id, unique on this server for as long as the server keeps the run's history
 * @param startedAt when the server accepted the run
 */
public record RunHandle( String runId, Instant startedAt ) {

  public RunHandle {
    if ( runId == null || runId.isBlank() ) {
      throw new IllegalArgumentException( "A run has an id" );
    }
    if ( startedAt == null ) {
      throw new IllegalArgumentException( "A run has a start time" );
    }
  }
}
