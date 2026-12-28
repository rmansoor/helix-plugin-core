/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorReader;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.Options;

/** CWBA-772: customer-installed drivers are checked, recorded, replaced, rolled back and removed. */
class DriverStoreTest {

  static final Clock CLOCK = Clock.fixed( Instant.parse( "2026-12-22T21:04:11Z" ), ZoneOffset.UTC );

  @TempDir
  Path work;

  CustomerDriversTest jars = new CustomerDriversTest();

  static String descriptor() {
    return FakeDrivers.descriptor( "vendor", FakeDrivers.DRIVER ).replace( "\"properties\"",
      "\"driver\":{\"source\":\"customer\",\"files\":[\"vendordb-*.jar\"],\"accepted\":{\"versions\":\">=2.0.0 <4.0.0\"},"
        + "\"name\":\"Vendor JDBC\",\"className\":\"" + FakeDrivers.DRIVER + "\",\"licence\":\"Vendor Licence 1.0\","
        + "\"licenceUrl\":\"https://vendor.example.com/licence\",\"downloadUrl\":\"https://vendor.example.com/jdbc\"},"
        + "\"properties\"" );
  }

  ConnectorDescriptor d() throws Exception {
    return ConnectorReader.read( new ByteArrayInputStream( descriptor().getBytes( StandardCharsets.UTF_8 ) ), "c" );
  }

  Path jar( String name, int build, String version ) throws Exception {
    jars.work = work;
    return jars.driverJar( Files.createTempDirectory( work, "in" ).resolve( name ), build, version );
  }

  Path system() throws Exception {
    Path system = Files.createDirectories( work.resolve( "system" ) );
    Path folder = Files.createDirectories( system.resolve( "connector-vendor/connectors/vendor" ) );
    Files.writeString( folder.resolve( "connector.json" ), descriptor() );
    return system;
  }

  @Test
  void theDescriptorCarriesTheDriversNameClassAndLicence() throws Exception {
    ConnectorDescriptor.Driver dr = d().driver();
    assertEquals( "Vendor JDBC", dr.name() );
    assertEquals( FakeDrivers.DRIVER, dr.className() );
    assertEquals( "Vendor Licence 1.0", dr.licence() );
    assertEquals( "https://vendor.example.com/licence", dr.licenceUrl() );
  }

  @Test
  void addChecksCopiesAndRecordsWhoAndWhen() throws Exception {
    Path root = work.resolve( "drivers" );
    DriverStore s = new DriverStore( root, CLOCK );
    DriverStore.Change c = s.add( d(), "vendordb-2.4.jar", jar( "vendordb-2.4.jar", 2, "2.4.0" ), "admin",
      DriverStore.Source.UPLOAD );
    assertEquals( "added", c.action() );
    assertTrue( c.line().startsWith( "connector driver added: connector=vendor file=vendordb-2.4.jar sha256=" ),
      c.line() );
    assertTrue( Files.exists( root.resolve( "vendor/vendordb-2.4.jar" ) ) );
    DriverStore.Entry e = s.record( "vendor" ).entry( "vendordb-2.4.jar" ).orElseThrow();
    assertEquals( "2.4.0", e.version() );
    assertEquals( "Vendor JDBC", e.driver() );
    assertEquals( "Vendor Licence 1.0", e.licence() );
    assertEquals( "admin", e.installedBy() );
    assertEquals( "2026-12-22T21:04:11Z", e.installedAt() );
    assertEquals( "upload", e.source() );
    DriverStore.RefusedChange again = assertThrows( DriverStore.RefusedChange.class, () -> s.add( d(),
      "vendordb-2.4.jar", jar( "vendordb-2.4.jar", 2, "2.4.0" ), "admin", DriverStore.Source.UPLOAD ) );
    assertTrue( again.conflict() );
    DriverStore.RefusedChange old = assertThrows( DriverStore.RefusedChange.class, () -> s.add( d(),
      "vendordb-1.jar", jar( "vendordb-1.jar", 1, "1.9" ), "admin", DriverStore.Source.UPLOAD ) );
    assertFalse( old.conflict() );
    assertTrue( Files.notExists( root.resolve( "vendor/vendordb-1.jar" ) ), "a refused jar is not kept" );
  }

  @Test
  void theNewChecksRefuseAMissingClassPlatformClassesAndABrokenSignature() throws Exception {
    ConnectorDescriptor.Driver dr = d().driver();
    Path noClass = work.resolve( "x/vendordb-2.jar" );
    Files.createDirectories( noClass.getParent() );
    writeJar( noClass, "2.1", "com/other/Thing.class" );
    assertEquals( "the jar has no " + FakeDrivers.DRIVER, assertInstanceOf( CustomerDrivers.Refused.class,
      CustomerDrivers.check( dr, "vendordb-2.jar", noClass ) ).reason() );
    Path platform = work.resolve( "y/vendordb-2.jar" );
    Files.createDirectories( platform.getParent() );
    writeJar( platform, "2.1", FakeDrivers.DRIVER.replace( '.', '/' ) + ".class", "org/slf4j/Logger.class" );
    assertEquals( "the jar carries classes of org.slf4j, which Helix provides", assertInstanceOf(
      CustomerDrivers.Refused.class, CustomerDrivers.check( dr, "vendordb-2.jar", platform ) ).reason() );
  }

  @Test
  void aReplacementWaitsForTheStartAndCanBeRolledBack() throws Exception {
    Path system = system();
    Path root = system.resolve( CustomerDrivers.FOLDER );
    DriverStore s = new DriverStore( root, CLOCK );
    s.add( d(), "vendordb-2.4.jar", jar( "vendordb-2.4.jar", 2, "2.4.0" ), "admin", DriverStore.Source.CLI );
    DriverStore.Change staged = s.replace( d(), "vendordb-3.0.jar", jar( "vendordb-3.0.jar", 3, "3.0.0" ), "ops",
      DriverStore.Source.UPLOAD );
    assertEquals( "staged", staged.action() );
    assertEquals( "replaces=vendordb-2.4.jar", staged.detail() );
    assertEquals( List.of( "vendordb-3.0.jar" ), s.staged( "vendor" ) );
    assertTrue( Files.exists( root.resolve( "vendor/vendordb-2.4.jar" ) ), "the running driver stays until the start" );

    try ( ConnectorRegistry r = ConnectorRegistry.load( system, new Options( getClass().getClassLoader(),
      ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertEquals( List.of( "replaced" ), r.driverChanges().stream().map( DriverStore.Change::action ).toList() );
      try ( var con = r.connector( "vendor" ).orElseThrow().connect( "jdbc:fakedb:vendor:x",
        ConnectorRegistryTest.props( "a" ) ) ) {
        assertEquals( "3", con.getCatalog(), "the replacement is the one that loads" );
      }
    }
    assertEquals( List.of(), s.staged( "vendor" ) );
    assertEquals( List.of( "vendordb-2.4.jar" ), s.previous( "vendor" ) );
    assertEquals( "ops", s.record( "vendor" ).entry( "vendordb-3.0.jar" ).orElseThrow().installedBy() );
    assertTrue( s.record( "vendor" ).entry( "vendordb-2.4.jar" ).isEmpty() );

    s.rollback( d(), "admin" );
    try ( ConnectorRegistry r = ConnectorRegistry.load( system, new Options( getClass().getClassLoader(),
      ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      try ( var con = r.connector( "vendor" ).orElseThrow().connect( "jdbc:fakedb:vendor:x",
        ConnectorRegistryTest.props( "a" ) ) ) {
        assertEquals( "2", con.getCatalog(), "rolled back" );
      }
    }
    assertEquals( "admin", s.record( "vendor" ).entry( "vendordb-2.4.jar" ).orElseThrow().installedBy(),
      "the record of the earlier driver comes back with it" );
  }

  @Test
  void handPlacedJarsAreRecordedOrMovedAsideWithTheReason() throws Exception {
    Path system = system();
    Path dir = Files.createDirectories( system.resolve( CustomerDrivers.FOLDER ).resolve( "vendor" ) );
    Files.copy( jar( "vendordb-2.5.jar", 2, "2.5.0" ), dir.resolve( "vendordb-2.5.jar" ) );
    Files.copy( jar( "vendordb-1.0.jar", 1, "1.0" ), dir.resolve( "vendordb-1.0.jar" ) );
    try ( ConnectorRegistry r = ConnectorRegistry.load( system, new Options( getClass().getClassLoader(),
      ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertTrue( r.connector( "vendor" ).isPresent() );
      List<String> lines = r.driverChanges().stream().map( DriverStore.Change::line ).toList();
      assertTrue( lines.stream().anyMatch( l -> l.startsWith( "connector driver added: connector=vendor "
        + "file=vendordb-2.5.jar" ) && l.endsWith( "source=folder" ) ), lines.toString() );
      assertTrue( lines.stream().anyMatch( l -> l.startsWith( "connector driver refused: connector=vendor "
        + "file=vendordb-1.0.jar" ) ), lines.toString() );
    }
    DriverStore s = new DriverStore( system.resolve( CustomerDrivers.FOLDER ), CLOCK );
    assertEquals( "file system", s.record( "vendor" ).entry( "vendordb-2.5.jar" ).orElseThrow().installedBy() );
    assertTrue( Files.exists( dir.resolve( ".refused/vendordb-1.0.jar" ) ) );
    assertTrue( Files.readString( dir.resolve( ".refused/vendordb-1.0.jar.reason.txt" ) ).contains( "version 1.0" ) );
    assertEquals( "removed", s.remove( d(), "vendordb-1.0.jar" ).action() );
    assertTrue( Files.notExists( dir.resolve( ".refused/vendordb-1.0.jar.reason.txt" ) ) );
  }

  @Test
  void aRecordedJarThatAnUpgradeNoLongerAcceptsIsLeftInPlace() throws Exception {
    Path system = system();
    Path root = system.resolve( CustomerDrivers.FOLDER );
    new DriverStore( root, CLOCK ).add( d(), "vendordb-2.4.jar", jar( "vendordb-2.4.jar", 2, "2.4.0" ), "admin",
      DriverStore.Source.UPLOAD );
    Path json = system.resolve( "connector-vendor/connectors/vendor/connector.json" );
    Files.writeString( json, descriptor().replace( ">=2.0.0 <4.0.0", ">=3.0.0 <4.0.0" ) );
    try ( ConnectorRegistry r = ConnectorRegistry.load( system, new Options( getClass().getClassLoader(),
      ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertTrue( r.connector( "vendor" ).isEmpty() );
      assertTrue( r.waiting().get( 0 ).found().reason().contains( "version 2.4.0 is not one the connector accepts" ),
        r.waiting().get( 0 ).found().reason() );
    }
    assertTrue( Files.exists( root.resolve( "vendor/vendordb-2.4.jar" ) ), "kept: the administrator decides" );
  }

  @Test
  void removeTakesTheFileAndItsRecordOut() throws Exception {
    Path root = work.resolve( "drivers" );
    DriverStore s = new DriverStore( root, CLOCK );
    s.add( d(), "vendordb-2.4.jar", jar( "vendordb-2.4.jar", 2, "2.4.0" ), "admin", DriverStore.Source.UPLOAD );
    assertEquals( "removed", s.remove( d(), "vendordb-2.4.jar" ).action() );
    assertTrue( Files.notExists( root.resolve( "vendor/vendordb-2.4.jar" ) ) );
    assertTrue( s.record( "vendor" ).files().isEmpty() );
    assertTrue( assertThrows( DriverStore.RefusedChange.class, () -> s.remove( d(), "vendordb-2.4.jar" ) ).conflict() );
    assertFalse( assertThrows( DriverStore.RefusedChange.class, () -> s.remove( d(), "../x.jar" ) ).conflict() );
  }

  static void writeJar( Path to, String version, String... entries ) throws Exception {
    Manifest m = new Manifest();
    m.getMainAttributes().put( Attributes.Name.MANIFEST_VERSION, "1.0" );
    m.getMainAttributes().put( Attributes.Name.IMPLEMENTATION_VERSION, version );
    try ( OutputStream o = Files.newOutputStream( to ); JarOutputStream j = new JarOutputStream( o, m ) ) {
      for ( String e : entries ) {
        j.putNextEntry( new JarEntry( e ) );
        j.write( new byte[] { (byte) 0xCA, (byte) 0xFE } );
        j.closeEntry();
      }
    }
  }
}
