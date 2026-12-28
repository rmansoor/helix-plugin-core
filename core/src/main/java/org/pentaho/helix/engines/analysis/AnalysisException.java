/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

/**
 * An Analysis call that failed (CWBA-891). The message is safe to show a user and to log: it never holds a password,
 * token or other secret. The status is the HTTP status a REST endpoint should answer with: 400 for a refused request
 * (an MDX error, an unknown cube), 403 for a denied one, 404 for a catalog that does not exist, 409 for a schema that
 * exists already and may not be replaced, 500 for any other failure, 503 when the Analysis runtime plugin is not
 * installed ({@link AnalysisUnavailableException}).
 */
public class AnalysisException extends Exception {

  private final int status;

  public AnalysisException( int status, String message ) {
    this( status, message, null );
  }

  public AnalysisException( int status, String message, Throwable cause ) {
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
