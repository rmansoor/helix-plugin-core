/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
import org.pentaho.helix.plugins.connector.runtime.ConnectorClassLoader;

/**
 * The data folders an administrator chose for connectors on this server (CWBA-1371), such as DuckDB's and SQLite's.
 * The server says where they come from ({@link #use}); a connector asks for its own ({@link #chosen}) each time it
 * opens a connection, so a change applies to new connections without a restart. Outside a Helix server (a Tray or
 * Carte worker, the PDI designer) nothing is chosen.
 *
 * <p>A connector's order stays: its system property, then its environment variable, then the folder chosen here, then
 * its default.
 */
public final class DataFolders {

  private static volatile Function<String, Optional<Path>> source = id -> Optional.empty();

  private DataFolders() {
  }

  /**
   * The folder chosen for the connector {@code connectorId}, or empty. A source that fails counts as nothing chosen.
   */
  public static Optional<Path> chosen( String connectorId ) {
    try {
      Optional<Path> p = source.apply( connectorId );
      return p == null ? Optional.empty() : p;
    } catch ( RuntimeException e ) {
      return Optional.empty();
    }
  }

  /**
   * Called by the server: where chosen folders come from. A connector can't call it: this package is shared with
   * connectors, and one connector must not choose the folders of the others.
   *
   * @throws SecurityException when called from a connector's own classes
   */
  public static void use( Function<String, Optional<Path>> folders ) {
    Class<?> caller = StackWalker.getInstance( StackWalker.Option.RETAIN_CLASS_REFERENCE ).getCallerClass();
    if ( caller.getClassLoader() instanceof ConnectorClassLoader ) {
      throw new SecurityException( "only the server says where connectors' data folders are" );
    }
    source = folders == null ? id -> Optional.empty() : folders;
  }
}
