/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

/**
 * How one step (of a transformation) or entry (of a job) is doing (CWBA-883). The row counts are 0 for a job entry.
 *
 * @param name the step's name in the pipeline
 * @param state the engine's word for it ({@code Running}, {@code Finished}, {@code Stopped}, and so on)
 * @param rowsRead rows read from earlier steps
 * @param rowsWritten rows written to later steps
 * @param rowsInput rows read from the outside (a file or a table)
 * @param rowsOutput rows written to the outside
 * @param rowsErrors rows that went to the error output or caused errors
 */
public record StepStatus( String name, String state, long rowsRead, long rowsWritten, long rowsInput, long rowsOutput,
                          long rowsErrors ) {

  public StepStatus {
    if ( name == null || name.isBlank() ) {
      throw new IllegalArgumentException( "A step has a name" );
    }
    state = state == null ? "" : state;
    if ( rowsRead < 0 || rowsWritten < 0 || rowsInput < 0 || rowsOutput < 0 || rowsErrors < 0 ) {
      throw new IllegalArgumentException( "Row counts are 0 or more" );
    }
  }
}
