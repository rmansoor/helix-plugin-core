/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

/**
 * A native connector (CWBA-626): a source that has no good JDBC driver. Its descriptor names the implementing class
 * ({@code native.factoryClass}), which needs a public no-argument constructor; the server makes one per loaded
 * connector, in the connector's own class loader, and may call it from many threads.
 *
 * <p>An implementation that is also {@link AutoCloseable} is closed when the connector unloads (CWBA-649), after its
 * sessions: the place to stop threads or pools its client library keeps for the whole JVM, which would otherwise keep
 * the connector's class loader in memory.
 */
public interface SourceConnector {

  /**
   * Opens a session on one connection. Opening checks the settings but needn't reach the source; {@link
   * ConnectorSession#test()} does.
   *
   * @throws ConnectorException with a safe message
   */
  ConnectorSession open( ConnectionSettings settings, SecretResolver secrets, ConnectorContext context );
}
