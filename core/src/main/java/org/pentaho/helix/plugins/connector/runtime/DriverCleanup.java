package org.pentaho.helix.plugins.connector.runtime;

import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

/**
 * Deregisters the JDBC drivers a connector's own jars registered with {@link DriverManager} (many drivers register
 * themselves when their class loads). DriverManager only lets code that can see a driver's class deregister it, so
 * {@link ConnectorClassLoader} defines a copy of this class inside each connector's loader and the registry calls
 * {@link #deregisterAll()} on that copy when the connector is unloaded. Without it, DriverManager would keep the
 * connector's class loader alive.
 *
 * <p>Uses only JDK classes: it runs inside the connector's loader, which can't see the server's.
 */
public final class DriverCleanup {

  private DriverCleanup() {
  }

  /** Deregisters every driver whose class this copy's loader defined; returns how many. */
  public static int deregisterAll() {
    ClassLoader mine = DriverCleanup.class.getClassLoader();
    int n = 0;
    List<Driver> drivers = Collections.list( DriverManager.getDrivers() );
    for ( Driver d : drivers ) {
      if ( d.getClass().getClassLoader() == mine ) {
        try {
          DriverManager.deregisterDriver( d );
          n++;
        } catch ( SQLException | SecurityException ignored ) {
          // nothing else can be done; the loader may then stay in memory
        }
      }
    }
    return n;
  }
}
