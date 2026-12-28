/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

/**
 * A connector's failure, with a message that is safe to show an administrator and to log (CWBA-626): it never holds a
 * password, token or other secret, nor a whole URL with credentials in it. The cause, if any, is for the server log
 * only, and a connector must make sure it carries no secret either.
 */
public class ConnectorException extends RuntimeException {

  /** What kind of failure it is, so the server can answer with the right words and status. */
  public enum Reason { CONFIG, AUTH, UNREACHABLE, TIMEOUT, NOT_FOUND, UNSUPPORTED, DATA, CANCELLED, OTHER }

  private final Reason reason;

  public ConnectorException( String safeMessage ) {
    this( Reason.OTHER, safeMessage, null );
  }

  public ConnectorException( Reason reason, String safeMessage ) {
    this( reason, safeMessage, null );
  }

  public ConnectorException( Reason reason, String safeMessage, Throwable cause ) {
    super( safeMessage, cause );
    this.reason = reason == null ? Reason.OTHER : reason;
  }

  public Reason reason() {
    return reason;
  }
}
