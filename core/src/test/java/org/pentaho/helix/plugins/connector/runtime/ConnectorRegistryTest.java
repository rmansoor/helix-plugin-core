/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.Connector;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.Options;

/** CWBA-618: connectors load in their own class loaders, reach DriverManager through a shim and unload cleanly. */
class ConnectorRegistryTest {

  @TempDir
  Path work;

  final List<ConnectorRegistry> opened = new ArrayList<>();

  @AfterEach
  void closeAll() {
    opened.forEach( ConnectorRegistry::close );
  }

  ConnectorRegistry load( Path system ) throws Exception {
    return load( system, Options.defaults() );
  }

  ConnectorRegistry load( Path system, Options options ) throws Exception {
    ConnectorRegistry r = ConnectorRegistry.load( system, options );
    opened.add( r );
    return r;
  }

  Path system() throws Exception {
    return Files.createDirectories( work.resolve( "system" ) );
  }

  static Properties props( String user ) {
    Properties p = new Properties();
    p.setProperty( "user", user );
    return p;
  }

  @Test
  void loadsAConnectorAndConnectsThroughIt() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    ConnectorRegistry r = load( system );
    assertEquals( List.of(), r.problems() );
    Connector c = r.connector( "fake-one" ).orElseThrow();
    assertEquals( "connector-fake", c.pluginId() );
    try ( Connection con = c.connect( "jdbc:fakedb:fake-one:sales", props( "suzy" ) ) ) {
      assertEquals( "1", con.getCatalog() );
      assertEquals( "suzy", con.getSchema(), "the caller's properties reach the driver" );
    }
  }

  @Test
  void twoConnectorsCarryDifferentVersionsOfTheSameLibrary() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-one", "fake-one", 1 );
    FakeDrivers.install( work, system, "connector-two", "fake-two", 2 );
    ConnectorRegistry r = load( system );
    try ( Connection one = DriverManager.getConnection( "jdbc:fakedb:fake-one:x", props( "a" ) );
          Connection two = DriverManager.getConnection( "jdbc:fakedb:fake-two:x", props( "a" ) ) ) {
      assertEquals( "1", one.getCatalog() );
      assertEquals( "2", two.getCatalog() );
    }
    assertEquals( 2, r.connectors().size() );
    assertEquals( List.of( "fake-two" ), r.forUrl( "jdbc:fakedb:fake-two:db" ).stream().map( Connector::id ).toList() );
    assertTrue( r.forUrl( "jdbc:h2:mem:x" ).isEmpty() );
  }

  @Test
  void theDriverAndTheServerCannotSeeEachOther() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    List<String> shared = new ArrayList<>( ConnectorRegistry.SHARED_PACKAGES );
    shared.add( "org.pentaho.helix.plugins.version." );
    ConnectorRegistry r = load( system, new Options( getClass().getClassLoader(), shared, true ) );
    assertThrows( ClassNotFoundException.class, () -> Class.forName( FakeDrivers.DRIVER ),
      "the driver is not on the server's class path" );
    try ( Connection con = r.connector( "fake-one" ).orElseThrow().connect( "jdbc:fakedb:fake-one:x", props( "a" ) ) ) {
      assertEquals( "false", con.getClientInfo( ConnectorRegistry.class.getName() ), "server classes are hidden" );
      assertEquals( "false", con.getClientInfo( "com.fasterxml.jackson.databind.ObjectMapper" ),
        "the server's libraries are hidden" );
      assertEquals( "false", con.getClientInfo( "org.junit.jupiter.api.Test" ) );
      assertEquals( "true", con.getClientInfo( "org.pentaho.helix.plugins.version.Version" ), "shared packages are seen" );
      assertEquals( "true", con.getClientInfo( "java.sql.Driver" ), "the JDK is seen" );
      assertEquals( "true", con.getClientInfo( "com.example.shared.Lib" ), "its own jars are seen" );
    }
    ClassLoader loader = r.connector( "fake-one" ).orElseThrow().classLoader();
    assertSame( getClass().getClassLoader().loadClass( "org.pentaho.helix.plugins.version.Version" ),
      loader.loadClass( "org.pentaho.helix.plugins.version.Version" ), "a shared class is the server's own class" );
    assertTrue( loader.getResource( "fakedb.properties" ) != null );
    assertNull( loader.getResource( "org/pentaho/helix/plugins/schema/connector.schema.json" ) );
  }

  @Test
  void theDriverLoadsOnFirstUseWithItsOwnContextClassLoader() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    ConnectorRegistry r = load( system );
    Driver shim = r.connector( "fake-one" ).orElseThrow().driver().orElseThrow();
    assertTrue( Collections.list( DriverManager.getDrivers() ).contains( shim ) );
    assertEquals( 0, shim.getMajorVersion(), "not loaded yet" );
    ClassLoader before = Thread.currentThread().getContextClassLoader();
    try ( Connection con = shim.connect( "jdbc:fakedb:fake-one:x", props( "a" ) ) ) {
      assertEquals( "1", con.getCatalog(), "the fake driver refuses to connect without its own context loader" );
    }
    assertSame( before, Thread.currentThread().getContextClassLoader(), "the context class loader is put back" );
    assertEquals( 1, shim.getMajorVersion() );
  }

  @Test
  void aConnectorOnlyTakesItsOwnUrls() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-one", "fake-one", 1 );
    FakeDrivers.install( work, system, "connector-two", "fake-two", 2 );
    ConnectorRegistry r = load( system );
    Connector one = r.connector( "fake-one" ).orElseThrow();
    SQLException e = assertThrows( SQLException.class, () -> one.connect( "jdbc:fakedb:fake-two:x", props( "a" ) ) );
    assertTrue( e.getMessage().contains( "jdbc:fakedb:fake-one:" ) );
    assertThrows( SQLException.class, () -> one.connect( "jdbc:fakedb:x", props( "a" ) ) );
    Driver shim = one.driver().orElseThrow();
    assertNull( shim.connect( "jdbc:fakedb:fake-two:x", props( "a" ) ), "not its URL: the JDBC answer is null" );
    assertFalse( shim.acceptsURL( "jdbc:fakedb:fake-two:x" ) );
    assertTrue( shim.acceptsURL( "jdbc:fakedb:fake-one:x" ) );
  }

  @Test
  void driverErrorsCarryNoConnectionSettings() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    ConnectorRegistry r = load( system );
    Properties p = props( "a" );
    p.setProperty( "password", "s3cr3t-value" );
    p.setProperty( "mode", "fail" );
    SQLException e = assertThrows( SQLException.class,
      () -> r.connector( "fake-one" ).orElseThrow().connect( "jdbc:fakedb:fake-one:x", p ) );
    assertFalse( String.valueOf( e.getMessage() ).contains( "s3cr3t" ) );
  }

  @Test
  void connectorsThatCannotBeUsedAreLeftOutAndTheRestLoad() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-good", "fake-one", 1 );
    // the same id in two plugins: neither is used
    FakeDrivers.install( work, system, "connector-a", "twice", 1 );
    FakeDrivers.install( work, system, "connector-b", "twice", 2 );
    // a broken descriptor
    Path broken = Files.createDirectories( system.resolve( "connector-c/connectors/broken" ) );
    Files.writeString( broken.resolve( "connector.json" ), "{\"descriptorVersion\":1}" );
    // an id that isn't its folder's name
    Path renamed = Files.createDirectories( system.resolve( "connector-d/connectors/renamed" ) );
    Files.writeString( renamed.resolve( "connector.json" ), FakeDrivers.descriptor( "other", FakeDrivers.DRIVER ) );
    // no jar
    Path empty = Files.createDirectories( system.resolve( "connector-e/connectors/nojar" ) );
    Files.writeString( empty.resolve( "connector.json" ), FakeDrivers.descriptor( "nojar", FakeDrivers.DRIVER ) );
    // no descriptor
    Files.createDirectories( system.resolve( "connector-f/connectors/nothing" ) );
    // a customer-supplied driver (CWBA-623)
    Path customer = Files.createDirectories( system.resolve( "connector-g/connectors/vendor" ) );
    Files.writeString( customer.resolve( "connector.json" ), FakeDrivers.descriptor( "vendor", FakeDrivers.DRIVER )
      .replace( "\"properties\"", "\"driver\":{\"source\":\"customer\",\"files\":[\"v*.jar\"],"
        + "\"accepted\":{\"versions\":\">=1.0.0\"}},\"properties\"" ) );
    // the Plugin Manager's own folder is not a plugin
    FakeDrivers.install( work, system, ".plugin-manager", "hidden", 1 );

    ConnectorRegistry r = load( system );
    assertEquals( List.of( "fake-one" ), r.connectors().stream().map( Connector::id ).toList() );
    List<String> left = r.problems().stream().map( ConnectorRegistry.Problem::connectorId ).sorted().toList();
    assertEquals( List.of( "broken", "nojar", "nothing", "renamed", "twice", "twice", "vendor" ), left );
    // the customer-supplied one waits for its driver and says so (CWBA-623)
    assertEquals( List.of( "vendor" ), r.waiting().stream().map( w -> w.descriptor().id() ).toList() );
    r.problems().forEach( p -> assertFalse( p.message().isBlank() ) );
    assertTrue( r.connector( "twice" ).isEmpty() );
  }

  @Test
  void aWrongDriverClassFailsOnUseWithAClearMessage() throws Exception {
    Path system = system();
    Path folder = FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    Files.writeString( folder.resolve( "connector.json" ), FakeDrivers.descriptor( "fake-one", "com.example.Missing" ) );
    ConnectorRegistry r = load( system );
    SQLException e = assertThrows( SQLException.class,
      () -> r.connector( "fake-one" ).orElseThrow().connect( "jdbc:fakedb:fake-one:x", props( "a" ) ) );
    assertTrue( e.getMessage().contains( "com.example.Missing" ), e.getMessage() );
    Files.writeString( folder.resolve( "connector.json" ), FakeDrivers.descriptor( "fake-one", "com.example.shared.Lib" ) );
    ConnectorRegistry r2 = load( system, new Options( getClass().getClassLoader(), ConnectorRegistry.SHARED_PACKAGES,
      false ) );
    SQLException e2 = assertThrows( SQLException.class,
      () -> r2.connector( "fake-one" ).orElseThrow().connect( "jdbc:fakedb:fake-one:x", props( "a" ) ) );
    assertTrue( e2.getMessage().contains( "not a java.sql.Driver" ), e2.getMessage() );
  }

  @Test
  void aPluginInstalledWhileRunningIsAddedAndNothingLoadedChanges() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-one", "fake-one", 1 );
    ConnectorRegistry r = load( system );
    Connector one = r.connector( "fake-one" ).orElseThrow();

    FakeDrivers.install( work, system, "connector-two", "fake-two", 2 );
    ConnectorRegistry.Added added = r.add( List.of( system.resolve( "connector-two" ) ) );
    assertEquals( List.of( "fake-two" ), added.loaded().stream().map( Connector::id ).toList() );
    assertEquals( List.of(), added.problems() );
    assertSame( one, r.connector( "fake-one" ).orElseThrow(), "a loaded connector is not replaced" );
    assertEquals( 2, r.connectors().size() );
    try ( Connection two = DriverManager.getConnection( "jdbc:fakedb:fake-two:x", props( "a" ) ) ) {
      assertEquals( "2", two.getCatalog(), "reached by URL too" );
    }

    // the same connector id again (a second plugin, or the same one twice) waits for a restart
    FakeDrivers.install( work, system, "connector-three", "fake-one", 3 );
    added = r.add( List.of( system.resolve( "connector-three" ) ) );
    assertTrue( added.loaded().isEmpty() );
    assertEquals( "fake-one", added.problems().get( 0 ).connectorId() );
    assertTrue( added.problems().get( 0 ).message().contains( "already on this server (plugin connector-one)" ) );
    assertSame( one, r.connector( "fake-one" ).orElseThrow() );
    assertTrue( r.problems().contains( added.problems().get( 0 ) ), "listed with the others" );

    Driver shim = r.connector( "fake-two" ).orElseThrow().driver().orElseThrow();
    r.close();
    assertFalse( Collections.list( DriverManager.getDrivers() ).contains( shim ), "an added connector unloads too" );
    assertThrows( IllegalStateException.class, () -> r.add( List.of( system.resolve( "connector-two" ) ) ) );
  }

  @Test
  void closingUnloadsEverythingAndRefusesLaterCalls() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    ConnectorRegistry r = load( system );
    Driver shim = r.connector( "fake-one" ).orElseThrow().driver().orElseThrow();
    try ( Connection con = DriverManager.getConnection( "jdbc:fakedb:fake-one:x", props( "a" ) ) ) {
      assertEquals( "1", con.getCatalog() );
    }
    r.close();
    assertTrue( r.connectors().isEmpty() );
    assertFalse( Collections.list( DriverManager.getDrivers() ).contains( shim ) );
    assertThrows( SQLException.class, () -> DriverManager.getConnection( "jdbc:fakedb:fake-one:x", props( "a" ) ) );
    SQLException e = assertThrows( SQLException.class, () -> shim.connect( "jdbc:fakedb:fake-one:x", props( "a" ) ) );
    assertTrue( e.getMessage().contains( "not installed" ) );
    r.close(); // twice is fine
  }

  @Test
  void anUnloadedConnectorLeavesNoClassLoaderBehind() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    ConnectorRegistry r = ConnectorRegistry.load( system, Options.defaults() );
    WeakReference<ClassLoader> loader = use( r );
    r.close();
    r = null;
    for ( int i = 0; i < 100 && loader.get() != null; i++ ) {
      System.gc();
      Thread.sleep( 50 );
    }
    assertNull( loader.get(), "the connector's class loader is still reachable after unloading" );
  }

  /**
   * Another loader (the server's, or another connector's) has a driver of the same class name registered. When the
   * cleanup lists the drivers, DriverManager initialises the connector's copy of that class to check it is visible, and
   * it registers itself: the cleanup must catch that one too.
   */
  @Test
  void aDriverThatRegistersWhileTheCleanupListsIsDeregisteredToo() throws Exception {
    Path system = system();
    FakeDrivers.install( work, system, "connector-fake", "fake-one", 1 );
    Path other = FakeDrivers.jar( work, work.resolve( "other/fake.jar" ), 1 );
    java.sql.Driver elsewhere;
    try ( java.net.URLClassLoader host = new java.net.URLClassLoader( new java.net.URL[] { other.toUri().toURL() },
      getClass().getClassLoader() ) ) {
      elsewhere = (java.sql.Driver) Class.forName( FakeDrivers.LEGACY, true, host ).getDeclaredConstructor().newInstance();
    }
    try {
      ConnectorRegistry r = ConnectorRegistry.load( system, Options.defaults() );
      WeakReference<ClassLoader> loader = use( r );
      r.close();
      r = null;
      for ( int i = 0; i < 100 && loader.get() != null; i++ ) {
        System.gc();
        Thread.sleep( 50 );
      }
      assertNull( loader.get(), "the connector's class loader is still reachable after unloading" );
    } finally {
      for ( java.sql.Driver d : java.util.Collections.list( DriverManager.getDrivers() ) ) {
        if ( d.getClass().getName().equals( FakeDrivers.LEGACY ) ) {
          DriverManager.deregisterDriver( d );
        }
      }
      // the other loader's copy stays registered (it accepts no URL); only code that sees its class could remove it
      elsewhere = null;
    }
  }

  /** Connects once (so the fake driver registers itself with DriverManager) and keeps nothing but a weak reference. */
  @Test
  void aNativeDriverKeepsOneLoaderThatLoadingAgainReuses() throws Exception {
    Path system = system();
    Path folder = FakeDrivers.install( work, system, "connector-native", "fake-native", 1 );
    Files.writeString( folder.resolve( "connector.json" ), FakeDrivers.descriptor( "fake-native", FakeDrivers.DRIVER )
      .replace( "\"capabilities\"", "\"driver\":{\"source\":\"bundled\",\"nativeCode\":true},\"capabilities\"" ) );
    ConnectorRegistry first = load( system );
    assertEquals( List.of(), first.problems() );
    Connector c1 = first.connector( "fake-native" ).orElseThrow();
    assertTrue( c1.descriptor().driver().nativeCode() );
    try ( Connection con = c1.connect( "jdbc:fakedb:fake-native:a", props( "a" ) ) ) {
      assertEquals( "1", con.getCatalog() );
    }
    ClassLoader kept = c1.classLoader();
    first.close();
    ConnectorRegistry again = load( system );
    Connector c2 = again.connector( "fake-native" ).orElseThrow();
    assertSame( kept, c2.classLoader(), "loading again reuses the native driver's loader" );
    try ( Connection con = c2.connect( "jdbc:fakedb:fake-native:a", props( "a" ) ) ) {
      assertEquals( "1", con.getCatalog(), "the kept loader still works after the first registry closed" );
    }
    again.close();
    FakeDrivers.jar( work, folder.resolve( "lib/fakedb-1.jar" ), 2 );
    ConnectorRegistry upgraded = load( system );
    Connector c3 = upgraded.connector( "fake-native" ).orElseThrow();
    assertNotSame( kept, c3.classLoader(), "other jars get a loader of their own" );
    try ( Connection con = c3.connect( "jdbc:fakedb:fake-native:a", props( "a" ) ) ) {
      assertEquals( "2", con.getCatalog() );
    }
  }

  private static WeakReference<ClassLoader> use( ConnectorRegistry r ) throws Exception {
    Connector c = r.connector( "fake-one" ).orElseThrow();
    try ( Connection con = DriverManager.getConnection( "jdbc:fakedb:fake-one:x", props( "a" ) ) ) {
      assertEquals( "1", con.getCatalog() );
    }
    return new WeakReference<>( c.classLoader() );
  }

  /** A real driver, when the build has copied one (target/test-drivers/h2.jar; never bundled anywhere). */
  @Test
  void aRealDriverWorksFromItsOwnLoader() throws Exception {
    Path h2 = Paths.get( "target/test-drivers/h2.jar" ).toAbsolutePath();
    assumeTrue( Files.isRegularFile( h2 ), "no H2 jar copied for the tests" );
    Path system = system();
    Path folder = Files.createDirectories( system.resolve( "connector-h2/connectors/h2" ) );
    Files.writeString( folder.resolve( "connector.json" ), """
      {"descriptorVersion":1,"id":"h2","name":"H2","category":"database","kind":"jdbc",
       "jdbc":{"driverClass":"org.h2.Driver","urlTemplate":"jdbc:h2:mem:{db}","urlPrefixes":["jdbc:h2:mem:"]},
       "properties":[{"name":"db","label":"Database","type":"string"}],"capabilities":["read","write"]}
      """ );
    Files.createDirectories( folder.resolve( "lib" ) );
    Files.copy( h2, folder.resolve( "lib/h2.jar" ) );
    assertThrows( ClassNotFoundException.class, () -> Class.forName( "org.h2.Driver" ) );
    ConnectorRegistry r = load( system );
    try ( Connection con = DriverManager.getConnection( "jdbc:h2:mem:t1", "sa", "" );
          Statement s = con.createStatement() ) {
      s.execute( "create table t(id int, name varchar(20))" );
      s.execute( "insert into t values (1, 'one'), (2, 'two')" );
      try ( ResultSet rs = s.executeQuery( "select count(*) from t" ) ) {
        assertTrue( rs.next() );
        assertEquals( 2, rs.getInt( 1 ) );
      }
    }
    assertThrows( SQLException.class, () -> DriverManager.getConnection( "jdbc:h2:file:/tmp/x", "sa", "" ),
      "only the connector's own URLs reach the driver" );
    r.close();
  }
}
