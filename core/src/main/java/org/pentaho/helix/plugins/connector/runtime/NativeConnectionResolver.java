/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Finds a native connector connection by name, for the "Connector input" and "Connector output" steps (CWBA-624e):
 * which connector opens it, its settings and its secrets. Inside the Helix server the server answers as the user the
 * transformation runs as, for connections shared with that user for that access; on a worker the server answers
 * through the run's grant; in the PDI designer through the repository's server.
 */
@FunctionalInterface
public interface NativeConnectionResolver {

  /** What a step does with the connection. */
  enum Access { READ, WRITE }

  /**
   * @return empty when there is no such connection that the caller may use for {@code access}
   * @throws org.pentaho.helix.connector.spi.ConnectorException when it exists but can't be resolved now
   */
  Optional<Resolved> resolve( String connectionName, Access access );

  /**
   * A native connection as its connector opens it. Never logged: {@link #toString()} names the connector and the
   * setting names only.
   */
  record Resolved( String connectorId, Map<String, String> settings, Map<String, String> secrets ) {
    public Resolved {
      Objects.requireNonNull( connectorId, "connectorId" );
      settings = Map.copyOf( settings == null ? Map.of() : settings );
      secrets = Map.copyOf( secrets == null ? Map.of() : secrets );
    }

    @Override
    public String toString() {
      return "Resolved[connector=" + connectorId + ", settings=" + new TreeSet<>( settings.keySet() ) + ", secrets="
        + new TreeSet<>( secrets.keySet() ) + "]";
    }
  }
}
