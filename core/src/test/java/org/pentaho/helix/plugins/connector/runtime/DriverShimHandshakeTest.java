/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.connector.ConnectorReader;

/** CWBA-636: a driver without a sign-in timeout gets one through its read timeout, put back after the sign-in. */
class DriverShimHandshakeTest {

  final List<String> seen = new ArrayList<>();
  final List<Integer> network = new ArrayList<>();

  Driver fake() {
    return new Driver() {
      public Connection connect( String url, Properties info ) {
        seen.add( info.getProperty( "socketTimeout" ) );
        return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
          ( p, m, a ) -> {
            if ( m.getName().equals( "setNetworkTimeout" ) ) {
              network.add( (Integer) a[ 1 ] );
            }
            return null;
          } );
      }
      public boolean acceptsURL( String url ) { return true; }
      public DriverPropertyInfo[] getPropertyInfo( String url, Properties info ) { return new DriverPropertyInfo[ 0 ]; }
      public int getMajorVersion() { return 1; }
      public int getMinorVersion() { return 0; }
      public boolean jdbcCompliant() { return false; }
      public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
    };
  }

  @Test
  void theSignInIsBoundedAndTheReadTimeoutPutBack() throws Exception {
    DriverShim shim = new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(), this::fake,
      "socketTimeout", 15_000 );
    Properties none = new Properties();
    shim.connect( "jdbc:x:db", none );
    Properties given = new Properties();
    given.setProperty( "socketTimeout", "600000" );
    shim.connect( "jdbc:x:db", given );
    Properties shortOne = new Properties();
    shortOne.setProperty( "socketTimeout", "5000" );
    shim.connect( "jdbc:x:db", shortOne );
    assertEquals( List.of( "15000", "15000", "5000" ), seen );
    assertEquals( List.of( 0, 600000, 5000 ), network );
    assertNull( none.getProperty( "socketTimeout" ), "the caller's properties are not changed" );
  }

  @Test
  void withoutTheSettingTheShimPassesThrough() throws Exception {
    new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(), this::fake ).connect( "jdbc:x:db",
      new Properties() );
    assertEquals( java.util.Collections.singletonList( null ), seen );
    assertEquals( List.of(), network );
  }

  @Test
  void theDescriptorNamesTheProperty() throws Exception {
    String json = FakeDrivers.descriptor( "vendor", FakeDrivers.DRIVER ).replace( "\"urlPrefixes\"",
      "\"handshakeTimeoutProperty\":\"socketTimeout\",\"urlPrefixes\"" );
    assertEquals( "socketTimeout", ConnectorReader.read( new ByteArrayInputStream( json.getBytes(
      StandardCharsets.UTF_8 ) ), "c" ).jdbc().handshakeTimeoutProperty() );
  }
}
