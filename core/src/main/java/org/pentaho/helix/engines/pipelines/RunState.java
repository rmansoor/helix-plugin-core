/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

/** Where a run is (CWBA-883). */
public enum RunState {
  /** Accepted, not running yet. */
  WAITING( false ),
  RUNNING( false ),
  /** Ended without error. */
  FINISHED( true ),
  /** Ended with an error; see {@link RunStatus#error()}. */
  FAILED( true ),
  /** Ended because somebody stopped it. */
  STOPPED( true );

  private final boolean ended;

  RunState( boolean ended ) {
    this.ended = ended;
  }

  /** Whether the run is over: it will not change again. */
  public boolean ended() {
    return ended;
  }
}
