/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What to run (CWBA-883). The run is made as the current user.
 *
 * @param source the pipeline
 * @param parameters the pipeline's named parameters by name; both name and value are text; never null
 * @param variables variables to set for this run only, by name; never null
 * @param logLevel how much to log; null for the server's default
 */
public record RunRequest( PipelineSource source, Map<String, String> parameters, Map<String, String> variables,
                          LogLevel logLevel ) {

  public RunRequest {
    if ( source == null ) {
      throw new IllegalArgumentException( "A request needs a pipeline" );
    }
    parameters = copy( parameters, "parameter" );
    variables = copy( variables, "variable" );
  }

  private static Map<String, String> copy( Map<String, String> in, String what ) {
    if ( in == null ) {
      return Map.of();
    }
    Map<String, String> out = new LinkedHashMap<>();
    for ( Map.Entry<String, String> e : in.entrySet() ) {
      if ( e.getKey() == null || e.getKey().isBlank() ) {
        throw new IllegalArgumentException( "A " + what + " has a name" );
      }
      out.put( e.getKey(), e.getValue() );
    }
    return Collections.unmodifiableMap( out );
  }

  /** A run of {@code source} with no parameters or variables and the default log level. */
  public static RunRequest of( PipelineSource source ) {
    return new RunRequest( source, Map.of(), Map.of(), null );
  }

  /** The same request with these parameter values. */
  public RunRequest withParameters( Map<String, String> values ) {
    return new RunRequest( source, values, variables, logLevel );
  }
}
