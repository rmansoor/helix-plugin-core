/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

/**
 * The Reporting runtime plugin is not installed or did not start (CWBA-875). A caller that finds no
 * {@link ReportingService} throws this so the user gets one clear message and status 503.
 */
public class ReportingUnavailableException extends ReportingException {

  public static final String MESSAGE = "The Reporting runtime plugin is not installed";

  public ReportingUnavailableException() {
    super( 503, MESSAGE );
  }
}
