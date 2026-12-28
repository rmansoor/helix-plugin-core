/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.util.List;

/**
 * What a pipeline file says about itself, read without running it (CWBA-883): used to place a run on a worker that has
 * the step plugins, to show a parameter prompt, and when a file is imported.
 *
 * @param kind transformation or job
 * @param name the pipeline's name; null when the file has none
 * @param description the description; null when the file has none
 * @param parameters the named parameters it declares, in order; never null
 * @param stepPluginIds the ids of the step and job entry plugins it uses (each once), so a worker without one can be
 *   told apart; never null
 */
public record PipelineInfo( PipelineKind kind, String name, String description, List<Parameter> parameters,
                            List<String> stepPluginIds ) {

  /** A named parameter of a pipeline. */
  public record Parameter( String name, String defaultValue, String description ) {
    public Parameter {
      if ( name == null || name.isBlank() ) {
        throw new IllegalArgumentException( "A parameter has a name" );
      }
    }
  }

  public PipelineInfo {
    if ( kind == null ) {
      throw new IllegalArgumentException( "A pipeline has a kind" );
    }
    parameters = parameters == null ? List.of() : List.copyOf( parameters );
    stepPluginIds = stepPluginIds == null ? List.of() : List.copyOf( stepPluginIds );
  }
}
