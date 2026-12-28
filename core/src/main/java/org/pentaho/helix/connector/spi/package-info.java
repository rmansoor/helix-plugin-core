/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

/**
 * The native connector SPI (CWBA-626): for sources that have no good JDBC driver (REST, files in cloud storage, Kafka,
 * MongoDB, SaaS apps). A connector plugin's {@code connector.json} with {@code "kind": "native"} names a
 * {@link org.pentaho.helix.connector.spi.SourceConnector}; the server loads it in the connector's own class loader,
 * where this package is the only server code it sees. Values use a fixed set of
 * {@link org.pentaho.helix.connector.spi.PortableType portable types}; rows stream one at a time.
 */
package org.pentaho.helix.connector.spi;
