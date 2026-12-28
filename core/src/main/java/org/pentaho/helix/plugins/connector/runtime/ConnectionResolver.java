/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Finds a saved connection's details by its name, for code that runs a connection's connector but doesn't hold its
 * settings (CWBA-624b): Kettle in the Helix server, the PDI designer and, later, Carte and Tray workers. A
 * transformation then names only the connection; the host, the user and the secrets come from here, in memory, when a
 * connection is opened.
 *
 * <p>The resolver decides who may use a connection: inside the server, the user the run belongs to.
 */
@FunctionalInterface
public interface ConnectionResolver {

  /**
   * The details of the connection {@code connectionName} of connector {@code connectorId}, for the caller.
   *
   * @return empty when there is no such connection that the caller may use; the caller then uses its own settings
   * @throws org.pentaho.helix.connector.spi.ConnectorException when the connection exists but can't be resolved now
   *                                                             (its connector isn't loaded, its secret can't be read)
   */
  Optional<Resolved> resolve( String connectorId, String connectionName );

  /**
   * A connection's JDBC URL and the properties its driver gets: the user, the password and the connector's other
   * settings, secrets included. Never logged: {@link #toString()} names only the property keys.
   */
  record Resolved( String url, Map<String, String> properties ) {

    public Resolved {
      Objects.requireNonNull( url, "url" );
      properties = Map.copyOf( properties == null ? Map.of() : properties );
    }

    @Override
    public String toString() {
      return "Resolved[properties=" + new java.util.TreeSet<>( properties.keySet() ) + "]";
    }
  }
}
