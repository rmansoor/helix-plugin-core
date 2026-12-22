package org.pentaho.helix.connector.spi;

/**
 * A native connector (CWBA-626): a source that has no good JDBC driver. Its descriptor names the implementing class
 * ({@code native.factoryClass}), which needs a public no-argument constructor; the server makes one per loaded
 * connector, in the connector's own class loader, and may call it from many threads.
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
