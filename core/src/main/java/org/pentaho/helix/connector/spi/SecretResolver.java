/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

/**
 * Gives a connector the secret settings of its connection, decrypted only when asked (CWBA-626, CWBA-620). A connector
 * keeps them no longer than it needs them and never puts them in a message, log line or exception.
 */
@FunctionalInterface
public interface SecretResolver {

  /** The secret setting of that name, or {@code null} when the connection has none. */
  String secret( String name );

  SecretResolver NONE = name -> null;
}
