/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** What the server gives a connector besides its settings (CWBA-626). */
public interface ConnectorContext {

  /** How long one call to the source may take; a connector stops with reason TIMEOUT after it. */
  Duration timeout();

  /** Most rows a single read may give, whatever the request says (0 = no cap). */
  default long maxRows() {
    return 0;
  }

  /**
   * The files of the VFS connection the connection names, as the acting user (CWBA-652), when the connector has a
   * {@code vfs-connection} property and the host can give them. Empty otherwise: on a host without VFS connections, or
   * (in Helix 1.1) on a Tray or Carte worker.
   */
  default Optional<ConnectorFiles> files() {
    return Optional.empty();
  }

  static ConnectorContext of( Duration timeout ) {
    return () -> timeout;
  }

  /** A context with these files (the host's, or a test's). */
  static ConnectorContext of( Duration timeout, ConnectorFiles files ) {
    Objects.requireNonNull( timeout, "timeout" );
    Objects.requireNonNull( files, "files" );
    return new ConnectorContext() {
      @Override
      public Duration timeout() {
        return timeout;
      }

      @Override
      public Optional<ConnectorFiles> files() {
        return Optional.of( files );
      }
    };
  }
}
