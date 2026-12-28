/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.Map;
import java.util.Optional;

/**
 * A connection's non-secret settings, by the property names of the connector's descriptor, defaults filled in
 * (CWBA-626). Secrets come from {@link SecretResolver}.
 */
public record ConnectionSettings( Map<String, String> values ) {

  public ConnectionSettings {
    values = Map.copyOf( values );
  }

  public Optional<String> get( String name ) {
    return Optional.ofNullable( values.get( name ) ).filter( v -> !v.isBlank() );
  }

  /**
   * @throws ConnectorException (reason CONFIG) when the setting is missing
   */
  public String required( String name ) {
    return get( name ).orElseThrow( () -> new ConnectorException( ConnectorException.Reason.CONFIG,
      "The connection has no " + name ) );
  }
}
