/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.util.List;

/**
 * The parameters of a report for the values given so far (CWBA-875).
 *
 * @param parameters the report's parameters in prompt order; never null
 * @param ready true when the values given are enough to run the report
 * @param errors problems with the values as a whole (a single parameter's problem is in
 *   {@link ReportParameter#error()}); never null
 */
public record ParameterSet( List<ReportParameter> parameters, boolean ready, List<String> errors ) {

  public ParameterSet {
    parameters = parameters == null ? List.of() : List.copyOf( parameters );
    errors = errors == null ? List.of() : List.copyOf( errors );
  }
}
