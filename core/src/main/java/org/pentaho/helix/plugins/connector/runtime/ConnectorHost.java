/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What the program that loaded the connectors offers code it hosts (CWBA-624b). The Helix server sets it when it loads
 * its connectors, and the Kettle bridge (helix-connectors-kettle) running inside the server then uses the server's
 * connectors and connections instead of loading its own. In the PDI designer and on workers nothing sets it, unless
 * the bridge sets its own.
 *
 * <p>This class must be loaded once per program: where the bridge runs inside a host, helix-plugin-core comes from the
 * host's class loader (Kettle's plugin class loaders ask their parent first).
 */
public final class ConnectorHost {

  private static volatile ConnectorRegistry registry;
  private static volatile ConnectionResolver resolver;
  private static volatile NativeConnectionResolver nativeResolver;
  private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

  private ConnectorHost() {
  }

  /** The host's connectors; replaces what was set before. Null clears it. */
  public static void setRegistry( ConnectorRegistry r ) {
    registry = r;
    changed();
  }

  /**
   * Tells the listeners that the host's connectors changed: a new registry, or connectors added to it while the host
   * runs. A listener that fails doesn't stop the others.
   */
  public static void changed() {
    for ( Runnable l : listeners ) {
      try {
        l.run();
      } catch ( RuntimeException | LinkageError e ) {
        // the listener logs its own failures; the host goes on
      }
    }
  }

  /** Runs {@code listener} after each {@link #changed()}, for code that keeps its own view of the connectors. */
  public static void addListener( Runnable listener ) {
    listeners.add( listener );
  }

  public static void removeListener( Runnable listener ) {
    listeners.remove( listener );
  }

  /** How the host finds a connection's details by name; replaces what was set before. Null clears it. */
  public static void setResolver( ConnectionResolver r ) {
    resolver = r;
  }

  /** How the host finds a native connection by name (CWBA-624e); replaces what was set before. Null clears it. */
  public static void setNativeResolver( NativeConnectionResolver r ) {
    nativeResolver = r;
  }

  /** The host's native connection resolver, if a host set one. */
  public static Optional<NativeConnectionResolver> nativeResolver() {
    return Optional.ofNullable( nativeResolver );
  }

  /** The host's connectors, if a host set them. */
  public static Optional<ConnectorRegistry> registry() {
    return Optional.ofNullable( registry );
  }

  /** The host's connection resolver, if a host set one. */
  public static Optional<ConnectionResolver> resolver() {
    return Optional.ofNullable( resolver );
  }
}
