/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.util.List;

/**
 * What a report file says about itself, read without running it (CWBA-875): used when a report is imported.
 *
 * @param title the report's title; null when the file has none
 * @param description the report's description; null when the file has none
 * @param author the report's author; null when the file has none
 * @param locale the report's language tag (such as {@code en-US}); null when the file has none
 * @param parameterNames the names of the parameters it declares, in order; never null
 */
public record ReportInfo( String title, String description, String author, String locale, List<String> parameterNames ) {

  public ReportInfo {
    parameterNames = parameterNames == null ? List.of() : List.copyOf( parameterNames );
  }
}
