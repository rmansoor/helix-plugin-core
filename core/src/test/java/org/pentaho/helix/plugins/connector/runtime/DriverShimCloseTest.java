/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** CWBA-645: a driver that keeps threads (Trino's HTTP client) is closed when its connector unloads. */
class DriverShimCloseTest {

  final List<ClassLoader> closedWith = new ArrayList<>();

  class Closing implements Driver, AutoCloseable {
    public void close() {
      closedWith.add( Thread.currentThread().getContextClassLoader() );
    }
    public Connection connect( String url, Properties info ) {
      return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
        ( p, m, a ) -> null );
    }
    public boolean acceptsURL( String url ) { return true; }
    public DriverPropertyInfo[] getPropertyInfo( String url, Properties info ) { return new DriverPropertyInfo[ 0 ]; }
    public int getMajorVersion() { return 1; }
    public int getMinorVersion() { return 0; }
    public boolean jdbcCompliant() { return false; }
    public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
  }

  @Test
  void anAutoCloseableDriverIsClosedWithItsLoaderOnUnload() throws Exception {
    ClassLoader mine = new ClassLoader( getClass().getClassLoader() ) { };
    DriverShim shim = new DriverShim( "x", List.of( "jdbc:x:" ), mine, Closing::new );
    shim.connect( "jdbc:x:db", new Properties() );
    shim.close( true );
    assertEquals( List.of( mine ), closedWith );
    assertThrows( SQLException.class, () -> shim.connect( "jdbc:x:db", new Properties() ) );
  }

  @Test
  void aNativeDriverAndANeverLoadedOneAreLeftAlone() throws Exception {
    DriverShim kept = new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(), Closing::new );
    kept.connect( "jdbc:x:db", new Properties() );
    kept.close( false );
    DriverShim never = new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(), Closing::new );
    never.close( true );
    assertEquals( List.of(), closedWith );
  }
}
