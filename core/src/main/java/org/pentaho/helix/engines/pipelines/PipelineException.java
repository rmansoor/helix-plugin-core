/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

/**
 * A Pipelines call that failed (CWBA-883). The message is safe to show a user and to log: it never holds a password,
 * token or other secret (a connection's password does not appear in the message of a failed connection). The status is
 * the HTTP status a REST endpoint should answer with: 400 for a refused request, 403 for a denied one, 404 for a
 * pipeline or run that does not exist, 409 for a run that is in the wrong state (for example stopping a finished
 * run), 500 for any other failure, 503 when the Pipelines runtime plugin is not installed
 * ({@link PipelineUnavailableException}).
 */
public class PipelineException extends Exception {

  private final int status;

  public PipelineException( int status, String message ) {
    this( status, message, null );
  }

  public PipelineException( int status, String message, Throwable cause ) {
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
