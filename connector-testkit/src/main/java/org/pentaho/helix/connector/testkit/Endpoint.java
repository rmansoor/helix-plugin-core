/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

/**
 * Where a connector's test source listens. The kit also gives the connector two endpoints of its own: one where
 * nothing listens (a wrong host) and one that accepts and never answers (a timeout).
 */
public record Endpoint( String host, int port ) {

  public Endpoint {
    if ( host == null || host.isBlank() || port <= 0 || port > 65535 ) {
      throw new IllegalArgumentException( "an endpoint needs a host and a port" );
    }
  }
}
