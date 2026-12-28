/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A request for the rows a transformation produces (CWBA-883): data-access uses a stored transformation as a data
 * source. The transformation runs as the current user and stops once enough rows are read.
 *
 * @param source the transformation (a job has no rows)
 * @param parameters the transformation's named parameters; never null
 * @param stepName the step whose output rows are wanted; null for the transformation's only output step (an error
 *   when it has several)
 * @param maxRows the most rows to return, 1 or more
 */
public record DatasetRequest( PipelineSource source, Map<String, String> parameters, String stepName, int maxRows ) {

  public DatasetRequest {
    if ( source == null ) {
      throw new IllegalArgumentException( "A request needs a transformation" );
    }
    if ( source.kind() != PipelineKind.TRANSFORMATION ) {
      throw new IllegalArgumentException( "Only a transformation has rows" );
    }
    if ( maxRows < 1 ) {
      throw new IllegalArgumentException( "maxRows must be 1 or more, not " + maxRows );
    }
    parameters = parameters == null ? Map.of() : Collections.unmodifiableMap( new LinkedHashMap<>( parameters ) );
  }
}
