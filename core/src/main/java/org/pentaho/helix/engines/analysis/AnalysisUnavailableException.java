/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

/**
 * The Analysis runtime plugin is not installed or did not start (CWBA-891). A caller that finds no
 * {@link AnalysisService} throws this so the user gets one clear message and status 503.
 */
public class AnalysisUnavailableException extends AnalysisException {

  public static final String MESSAGE = "The Analysis runtime plugin is not installed";

  public AnalysisUnavailableException() {
    super( 503, MESSAGE );
  }
}
