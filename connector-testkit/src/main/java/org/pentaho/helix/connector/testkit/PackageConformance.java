/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;
import org.pentaho.helix.plugins.pkg.PackageWriter;
import org.pentaho.helix.plugins.pkg.PluginPackage;

/**
 * The conformance kit's package checks on their own, with no test database (CWBA-1108): the package is valid and
 * declares the connector, its SBOM lists every jar, it is signed by a trusted key when
 * {@value ConnectorConformance#TRUSTED_KEYS} is set (allow-unsigned off), and the connector loads in its own class loader
 * and unloads without leaving it behind.
 *
 * <p>{@link ConnectorConformance} runs the same checks, but its set-up needs the database, so a connector whose
 * database test can't run in a build (a cloud database, a driver the customer installs) would run none of them. Run
 * this class for every connector, so each build and release checks its package. A build can run it as it is, from
 * this jar (Maven failsafe's {@code dependenciesToScan}, with an include of {@code **}{@code /PackageConformance.class}),
 * or a connector's test can extend it.
 *
 * <p>Run as it is, it reads the system properties:
 * <ul>
 *   <li>{@code connector.id}: the connector's id (required);</li>
 *   <li>{@value ConnectorConformance#HPK}: the built package; or, without it, {@code connector.manifest},
 *   {@code connector.version}, {@code connector.server}, {@code connector.sbom} and {@code connector.out}, from which
 *   the package is built as build-hpk builds it;</li>
 *   <li>{@value ConnectorConformance#TRUSTED_KEYS}: the trusted-keys file, when the package is to be signed.</li>
 * </ul>
 *
 * <p>A connector waiting for a driver the customer installs (CWBA-772) is expected here, as no driver is supplied:
 * its class loader and unload checks are skipped, the others run.
 */
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
@TestMethodOrder( MethodOrderer.OrderAnnotation.class )
public class PackageConformance {

  private Path hpk;
  private Path work;
  private ConnectorRegistry registry;

  /** The connector under test: by default the system property {@code connector.id}. */
  protected String connectorId() {
    String id = System.getProperty( "connector.id" );
    if ( id == null || id.isBlank() ) {
      throw new IllegalStateException( "Set the system property connector.id, or override connectorId()" );
    }
    return id;
  }

  /**
   * The built package: by default {@value ConnectorConformance#HPK}, or one built from the {@code connector.*}
   * properties.
   */
  protected Path pluginPackage() throws Exception {
    String given = System.getProperty( ConnectorConformance.HPK );
    if ( given != null && !given.isBlank() ) {
      return Path.of( given );
    }
    String manifest = System.getProperty( "connector.manifest" );
    if ( manifest == null || manifest.isBlank() ) {
      throw new IllegalStateException( "Set " + ConnectorConformance.HPK + " to the built .hpk, or the connector.* "
        + "properties to build it, or override pluginPackage()" );
    }
    return PackageWriter.manifest( Path.of( manifest ) )
      .version( System.getProperty( "connector.version" ) )
      .server( Path.of( System.getProperty( "connector.server" ) ) )
      .sbom( Path.of( System.getProperty( "connector.sbom" ) ) )
      .writeTo( Files.createDirectories( Path.of( System.getProperty( "connector.out" ) ) ) );
  }

  @BeforeAll
  void unpack() throws Exception {
    hpk = pluginPackage();
    assertTrue( Files.isRegularFile( hpk ), "no package at " + hpk );
    work = Files.createTempDirectory( "package-conformance" );
    try ( PluginPackage pkg = PluginPackage.open( hpk ) ) {
      pkg.unpack( PluginPackage.SERVER, work.resolve( "system" ).resolve( pkg.manifest().id() ) );
    }
  }

  @AfterAll
  void close() throws Exception {
    if ( registry != null ) {
      registry.close();
      registry = null;
    }
  }

  private ConnectorRegistry load() throws Exception {
    return ConnectorRegistry.load( work.resolve( "system" ), new ConnectorRegistry.Options(
      PackageConformance.class.getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) );
  }

  @Test
  @Order( 1 )
  @DisplayName( "1. the package is valid and declares the connector" )
  void packageIsValid() throws Exception {
    PackageChecks.declaresConnector( hpk, connectorId() );
  }

  @Test
  @Order( 2 )
  @DisplayName( "1. the SBOM lists every jar in lib/" )
  void sbomListsEveryJar() throws Exception {
    PackageChecks.sbomListsEveryJar( hpk, connectorId() );
  }

  @Test
  @Order( 3 )
  @DisplayName( "1. the package is signed by a trusted key" )
  void packageIsSigned() throws Exception {
    PackageChecks.signedByTrustedKey( hpk );
  }

  @Test
  @Order( 10 )
  @DisplayName( "2. the connector loads in its own class loader and sees only the SPI" )
  void loadsInItsOwnClassLoader() throws Exception {
    registry = load();
    PackageChecks.loadsInItsOwnClassLoader( registry, registry.connector( connectorId() ).orElse( null ),
      connectorId(), true, PackageConformance.class.getClassLoader() );
  }

  @Test
  @Order( 20 )
  @DisplayName( "8. the connector unloads without leaving its class loader behind, and loads again" )
  void unloadsAndReloads() throws Exception {
    if ( registry == null ) {
      registry = load();
    }
    ConnectorRegistry.Connector connector = registry.connector( connectorId() ).orElse( null );
    assumeTrue( connector != null, connectorId() + " didn't load (it waits for a driver the customer installs)" );
    // a driver with native code can't be unloaded (driver.nativeCode): the registry keeps its loader and reuses it
    assumeTrue( !connector.descriptor().driver().nativeCode(), "a driver with native code isn't unloaded" );
    WeakReference<ClassLoader> ref = new WeakReference<>( connector.classLoader() );
    connector = null;
    registry.close();
    registry = null;
    for ( int i = 0; i < 50 && ref.get() != null; i++ ) {
      System.gc();
      Thread.sleep( 100 );
    }
    assertNull( ref.get(), "the connector's class loader stays in memory after unloading: a thread, a static field "
      + "elsewhere or a registration (JDBC, JMX, a shutdown hook) still holds it" );
    registry = load();
    assertTrue( registry.connector( connectorId() ).isPresent(), connectorId() + " didn't load again" );
  }
}
