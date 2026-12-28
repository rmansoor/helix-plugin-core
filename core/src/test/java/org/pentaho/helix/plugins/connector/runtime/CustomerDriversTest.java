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
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorReader;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.Options;
import org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.Accepted;
import org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.Refused;

/** CWBA-623: a customer-supplied driver loads only when it is one of the builds the connector accepts. */
class CustomerDriversTest {

  @TempDir
  Path work;

  final List<ConnectorRegistry> opened = new ArrayList<>();

  @AfterEach
  void closeAll() {
    opened.forEach( ConnectorRegistry::close );
  }

  /** The fake driver jar, with {@code version} in its manifest when not null. */
  Path driverJar( Path to, int build, String version ) throws Exception {
    return driverJar( to, build, Attributes.Name.IMPLEMENTATION_VERSION, version );
  }

  /** The fake driver jar, with the manifest attribute {@code name} set to {@code version} when not null. */
  Path driverJar( Path to, int build, Attributes.Name name, String version ) throws Exception {
    Path plain = FakeDrivers.jar( work, Files.createTempDirectory( work, "j" ).resolve( "plain.jar" ), build );
    Files.createDirectories( to.getParent() );
    Manifest m = new Manifest();
    m.getMainAttributes().put( Attributes.Name.MANIFEST_VERSION, "1.0" );
    if ( version != null ) {
      m.getMainAttributes().put( name, version );
    }
    try ( JarFile in = new JarFile( plain.toFile() ); OutputStream o = Files.newOutputStream( to );
          JarOutputStream j = new JarOutputStream( o, m ) ) {
      for ( Enumeration<JarEntry> e = in.entries(); e.hasMoreElements(); ) {
        JarEntry entry = e.nextElement();
        j.putNextEntry( new JarEntry( entry.getName() ) );
        j.write( in.getInputStream( entry ).readAllBytes() );
        j.closeEntry();
      }
    }
    return to;
  }

  static String accepted( String acceptedJson ) {
    return FakeDrivers.descriptor( "vendor", FakeDrivers.DRIVER ).replace( "\"properties\"",
      "\"driver\":{\"source\":\"customer\",\"files\":[\"vendordb-*.jar\"],\"accepted\":" + acceptedJson
        + ",\"downloadUrl\":\"https://vendor.example.com/jdbc\"},\"properties\"" );
  }

  static ConnectorDescriptor.Driver driver( String acceptedJson ) throws Exception {
    return ConnectorReader.read( new ByteArrayInputStream( accepted( acceptedJson ).getBytes( StandardCharsets.UTF_8 ) ),
      "connector.json" ).driver();
  }

  Path system( String acceptedJson ) throws Exception {
    Path system = Files.createDirectories( work.resolve( "system" ) );
    Path folder = Files.createDirectories( system.resolve( "connector-vendor/connectors/vendor" ) );
    Files.writeString( folder.resolve( "connector.json" ), accepted( acceptedJson ) );
    return system;
  }

  ConnectorRegistry load( Path system ) throws Exception {
    ConnectorRegistry r = ConnectorRegistry.load( system, Options.defaults() );
    opened.add( r );
    return r;
  }

  @Test
  void aJarInTheAcceptedVersionRangeLoads() throws Exception {
    ConnectorDescriptor.Driver d = driver( "{\"versions\":\">=2.1.0 <3.0.0\"}" );
    Path jar = driverJar( work.resolve( "vendordb-2.4.jar" ), 2, "2.4.1.jre17" );
    Accepted a = assertInstanceOf( Accepted.class, CustomerDrivers.check( d, "vendordb-2.4.jar", jar ) );
    assertEquals( "2.4.1", a.version() );
    assertEquals( CustomerDrivers.sha256( jar ), a.sha256() );
  }

  @Test
  void aJarThatIsNotAcceptedIsRefusedWithTheReason() throws Exception {
    ConnectorDescriptor.Driver d = driver( "{\"versions\":\">=2.1.0 <3.0.0\"}" );
    Path old = driverJar( work.resolve( "a/vendordb-1.jar" ), 1, "1.9" );
    assertEquals( "version 1.9 is not one the connector accepts (>=2.1.0 <3.0.0)",
      assertInstanceOf( Refused.class, CustomerDrivers.check( d, "vendordb-1.jar", old ) ).reason() );

    Path noVersion = driverJar( work.resolve( "b/vendordb-x.jar" ), 2, null );
    assertTrue( assertInstanceOf( Refused.class, CustomerDrivers.check( d, "vendordb-x.jar", noVersion ) ).reason()
      .startsWith( "its manifest gives no version and its checksum (" ) );

    assertEquals( "the connector expects vendordb-*.jar",
      assertInstanceOf( Refused.class, CustomerDrivers.check( d, "other.jar", old ) ).reason() );
    assertFalse( CustomerDrivers.expected( d, "../vendordb-1.jar" ) );
    assertFalse( CustomerDrivers.expected( d, "vendordb-1.jar/x.jar" ) );

    Path notJar = Files.writeString( work.resolve( "vendordb-9.jar" ), "not a jar" );
    assertEquals( "not a jar file",
      assertInstanceOf( Refused.class, CustomerDrivers.check( d, "vendordb-9.jar", notJar ) ).reason() );
  }

  /** CWBA-1144: Teradata's manifest says 20.00.00.62, which the version parser refuses: a refusal, never an exception. */
  @Test
  void aManifestVersionWithLeadingZerosIsRefusedNotAnError() throws Exception {
    ConnectorDescriptor.Driver d = driver( "{\"versions\":\">=17.20.0 <21.0.0\"}" );
    Path jar = driverJar( work.resolve( "vendordb-20.jar" ), 20, "20.00.00.62" );
    String reason = assertInstanceOf( Refused.class, CustomerDrivers.check( d, "vendordb-20.jar", jar ) ).reason();
    assertEquals( "its manifest version (20.00.00.62) is not one this check can compare with the accepted versions, and "
      + "its checksum (" + CustomerDrivers.sha256( jar ) + ") is not one of the accepted builds", reason );
  }

  /** The same build is accepted by its checksum, with or without a range beside it (how the Teradata connector lists it). */
  @Test
  void aListedChecksumAcceptsAManifestVersionTheRangeCantRead() throws Exception {
    Path jar = driverJar( work.resolve( "vendordb-20.jar" ), 20, "20.00.00.62" );
    String sha = CustomerDrivers.sha256( jar );
    assertInstanceOf( Accepted.class, CustomerDrivers.check( driver( "{\"sha256\":[\"" + sha + "\"]}" ), "vendordb-20.jar",
      jar ) );
    assertInstanceOf( Accepted.class, CustomerDrivers.check( driver( "{\"versions\":\">=17.20.0 <21.0.0\",\"sha256\":[\"" + sha
      + "\"]}" ), "vendordb-20.jar", jar ) );
  }

  /** CWBA-1144: Db2's jcc says Bundle-Version 1.4.0 for every build: its own version is read, and it is out of range. */
  @Test
  void aBundleVersionThatIsNotTheDriversIsRefusedWithThatVersion() throws Exception {
    ConnectorDescriptor.Driver d = driver( "{\"versions\":\">=11.5.0 <13.0.0\"}" );
    Path jar = driverJar( work.resolve( "vendordb-12.jar" ), 12, new Attributes.Name( "Bundle-Version" ), "1.4.0" );
    assertEquals( "version 1.4.0 is not one the connector accepts (>=11.5.0 <13.0.0)",
      assertInstanceOf( Refused.class, CustomerDrivers.check( d, "vendordb-12.jar", jar ) ).reason() );
  }

  @Test
  void aListedChecksumIsAcceptedWhateverItsVersionSays() throws Exception {
    Path jar = driverJar( work.resolve( "vendordb-7.jar" ), 7, null );
    String sha = CustomerDrivers.sha256( jar );
    ConnectorDescriptor.Driver d = driver( "{\"sha256\":[\"" + sha + "\"]}" );
    assertInstanceOf( Accepted.class, CustomerDrivers.check( d, "vendordb-7.jar", jar ) );

    ConnectorDescriptor.Driver other = driver( "{\"sha256\":[\"" + "0".repeat( 64 ) + "\"]}" );
    assertEquals( "its checksum (" + sha + ") is not one of the accepted builds",
      assertInstanceOf( Refused.class, CustomerDrivers.check( other, "vendordb-7.jar", jar ) ).reason() );
  }

  @Test
  void theConnectorWaitsUntilItsDriverIsThereThenLoadsIt() throws Exception {
    Path system = system( "{\"versions\":\">=2.0.0\"}" );
    ConnectorRegistry before = load( system );
    assertTrue( before.connector( "vendor" ).isEmpty() );
    ConnectorRegistry.Waiting w = before.waiting().get( 0 );
    assertEquals( "vendor", w.descriptor().id() );
    assertEquals( system.resolve( "connector-drivers/vendor" ), w.drivers() );
    assertEquals( "waiting for its driver (vendordb-*.jar)", w.found().reason() );

    driverJar( system.resolve( "connector-drivers/vendor/vendordb-2.0.jar" ), 2, "2.0.0" );
    ConnectorRegistry after = load( system );
    assertTrue( after.waiting().isEmpty() );
    Properties p = new Properties();
    p.setProperty( "user", "u" );
    try ( Connection c = after.connector( "vendor" ).orElseThrow().connect( "jdbc:fakedb:vendor:db", p ) ) {
      assertEquals( "2", c.getCatalog() );
    }
  }

  @Test
  void aRefusedJarKeepsTheConnectorWaitingAndSaysWhy() throws Exception {
    Path system = system( "{\"versions\":\">=3.0.0\"}" );
    driverJar( system.resolve( "connector-drivers/vendor/vendordb-2.0.jar" ), 2, "2.0.0" );
    ConnectorRegistry r = load( system );
    assertTrue( r.connector( "vendor" ).isEmpty() );
    assertEquals( "waiting for its driver (vendordb-*.jar); vendordb-2.0.jar is not used: version 2.0.0 is not one "
      + "the connector accepts (>=3.0.0)", r.problems().get( 0 ).message() );
  }

  @Test
  void theDriverSurvivesAConnectorUpgradeWhileItIsStillAccepted() throws Exception {
    Path system = system( "{\"versions\":\">=2.0.0 <3.0.0\"}" );
    driverJar( system.resolve( "connector-drivers/vendor/vendordb-2.5.jar" ), 2, "2.5" );
    assertTrue( load( system ).connector( "vendor" ).isPresent() );

    // the upgrade replaces the connector's folder; the driver lives outside it
    Path folder = system.resolve( "connector-vendor/connectors/vendor" );
    Files.writeString( folder.resolve( "connector.json" ), accepted( "{\"versions\":\">=2.4.0 <4.0.0\"}" ) );
    assertTrue( load( system ).connector( "vendor" ).isPresent() );

    // a later upgrade that no longer accepts it: the connector waits again, with the reason
    Files.writeString( folder.resolve( "connector.json" ), accepted( "{\"versions\":\">=3.0.0\"}" ) );
    ConnectorRegistry r = load( system );
    assertTrue( r.connector( "vendor" ).isEmpty() );
    assertTrue( r.waiting().get( 0 ).found().reason().contains( "version 2.5 is not one the connector accepts" ) );
  }

  @Test
  void aConnectorIdCannotLeaveTheDriversFolder() {
    assertThrows( IllegalArgumentException.class, () -> CustomerDrivers.folder( work, "../x" ) );
    assertThrows( IllegalArgumentException.class, () -> CustomerDrivers.folder( work, "a/b" ) );
  }
}
