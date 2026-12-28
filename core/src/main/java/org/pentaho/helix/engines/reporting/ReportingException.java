/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

/**
 * A Reporting call that failed (CWBA-875). The message is safe to show a user and to log: it never holds a password,
 * token or other secret. The status is the HTTP status a REST endpoint should answer with: 400 for a request the
 * engine refused, 403 for a denied one, 404 for a report that does not exist, 500 for any other failure, 503 when the
 * Reporting runtime plugin is not installed ({@link ReportingUnavailableException}).
 */
public class ReportingException extends Exception {

  private final int status;

  public ReportingException( int status, String message ) {
    this( status, message, null );
  }

  public ReportingException( int status, String message, Throwable cause ) {
    super( message, cause );
    if ( status < 400 || status > 599 ) {
      throw new IllegalArgumentException( "The status of a failure is an HTTP error status (400 to 599), not " + status );
    }
    this.status = status;
  }

  /** The HTTP status to answer with, 400 to 599. */
  public int status() {
    return status;
  }
}
