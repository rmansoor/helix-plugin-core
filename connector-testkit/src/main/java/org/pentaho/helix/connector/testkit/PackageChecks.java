/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Kind;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.sign.TrustedKeys;

/**
 * The kit's package checks (CWBA-1108), none of which needs the test database. {@link ConnectorConformance} runs them
 * as its tests 1 and 2, and {@link PackageConformance} runs them on their own, for a connector whose database test
 * can't run (a cloud database the build has no access to, a driver the customer installs).
 */
final class PackageChecks {

  private PackageChecks() {
  }

  /** 1. The package is valid and its manifest and connector.json declare the connector. */
  static void declaresConnector( Path hpk, String id ) throws Exception {
    try ( PluginPackage pkg = PluginPackage.open( hpk ) ) {
      assertNotNull( pkg.manifest().provides(), "the manifest has no provides" );
      assertTrue( pkg.manifest().provides().connectors().contains( id ), "the manifest's provides.connectors doesn't "
        + "list " + id );
      assertTrue( pkg.connectors().stream().anyMatch( d -> d.id().equals( id ) ), "the package has no "
        + "server/connectors/" + id + "/connector.json" );
    }
  }

  /** 1. sbom.json lists every jar in the connector's lib/, by SHA-256 or by name-version.jar. */
  static void sbomListsEveryJar( Path hpk, String id ) throws Exception {
    List<String> jars = new ArrayList<>();
    Map<String, String> sums;
    try ( PluginPackage pkg = PluginPackage.open( hpk ) ) {
      sums = pkg.checksums();
    }
    String lib = PluginPackage.CONNECTORS + id + "/" + ConnectorDescriptor.LIB + "/";
    sums.keySet().stream().filter( p -> p.startsWith( lib ) && p.endsWith( ".jar" ) ).forEach( jars::add );
    JsonNode sbom;
    try ( ZipFile zip = new ZipFile( hpk.toFile() ) ) {
      ZipEntry e = zip.getEntry( PluginPackage.SBOM );
      assertNotNull( e, "no sbom.json" );
      try ( InputStream in = zip.getInputStream( e ) ) {
        sbom = new ObjectMapper().readTree( in );
      }
    }
    List<JsonNode> components = new ArrayList<>();
    flatten( sbom.path( "components" ), components );
    List<String> missing = new ArrayList<>();
    for ( String jar : jars ) {
      String file = jar.substring( jar.lastIndexOf( '/' ) + 1 );
      String sha = sums.get( jar );
      if ( components.stream().noneMatch( c -> listsJar( c, file, sha ) ) ) {
        missing.add( file );
      }
    }
    assertEquals( List.of(), missing, "jars in lib/ that sbom.json doesn't list (by SHA-256, or by name-version.jar)" );
  }

  private static void flatten( JsonNode list, List<JsonNode> out ) {
    for ( JsonNode c : list ) {
      out.add( c );
      flatten( c.path( "components" ), out );
    }
  }

  private static boolean listsJar( JsonNode c, String file, String sha ) {
    for ( JsonNode h : c.path( "hashes" ) ) {
      if ( "SHA-256".equalsIgnoreCase( h.path( "alg" ).asText() ) && sha != null && sha.equalsIgnoreCase( h.path(
        "content" ).asText() ) ) {
        return true;
      }
    }
    String name = c.path( "name" ).asText( "" );
    String version = c.path( "version" ).asText( "" );
    return !name.isEmpty() && ( file.equals( name + "-" + version + ".jar" ) || file.equals( name + ".jar" ) );
  }

  /**
   * 1. With {@value ConnectorConformance#TRUSTED_KEYS} set, the package is signed by one of those keys; allow-unsigned
   * is off, so an unsigned package fails. Without it the check is skipped: an unsigned build.
   */
  static void signedByTrustedKey( Path hpk ) throws Exception {
    String keys = System.getProperty( ConnectorConformance.TRUSTED_KEYS );
    assumeTrue( keys != null && !keys.isBlank(), "no " + ConnectorConformance.TRUSTED_KEYS + ": an unsigned build; "
      + "the release workflow checks the signature" );
    try ( PluginPackage pkg = PluginPackage.open( hpk ) ) {
      assertTrue( SignatureVerifier.verify( pkg, TrustedKeys.read( Path.of( keys ) ), false ).signed() );
    }
  }

  /**
   * 2. The registry loaded every connector of the package, except those waiting for a driver the customer installs
   * when {@code waitingIsExpected}; and {@code connector} runs its own classes and sees only the SPI of the server.
   */
  static void loadsInItsOwnClassLoader( ConnectorRegistry registry, ConnectorRegistry.Connector connector, String id,
                                        boolean waitingIsExpected, ClassLoader hostLoader ) throws Exception {
    // a package may hold several connectors; those waiting for a driver the customer installs (CWBA-772) aren't errors
    Set<String> waiting = new HashSet<>();
    registry.waiting().forEach( w -> waiting.add( w.descriptor().id() ) );
    assertEquals( List.of(), registry.problems().stream()
      .filter( p -> !waiting.contains( p.connectorId() ) || p.connectorId().equals( id ) && !waitingIsExpected )
      .toList(), "the registry left connectors out" );
    assumeTrue( connector != null, id + " waits for a driver the customer installs" );
    ConnectorDescriptor descriptor = connector.descriptor();
    ClassLoader loader = connector.classLoader();
    Class<?> own;
    if ( descriptor.kind() == Kind.JDBC ) {
      assumeTrue( !descriptor.driver().source().equals( ConnectorDescriptor.Driver.Source.CUSTOMER )
        || connector.driver().isPresent(), "a customer-supplied driver that isn't there" );
      own = Class.forName( descriptor.jdbc().driverClass(), false, loader );
    } else {
      own = connector.source().orElseThrow().getClass();
    }
    assertSame( loader, own.getClassLoader(), own.getName() + " doesn't come from the connector's own jars" );
    if ( descriptor.can( ConnectorDescriptor.Capability.FILES ) ) {
      // CWBA-1370: the server asks the driver where a connection's files folder is
      assertTrue( org.pentaho.helix.connector.spi.FilesFolder.class.isAssignableFrom( own ), "the connector lists the "
        + "files capability, but " + own.getName() + " doesn't implement FilesFolder" );
    }
    if ( descriptor.can( ConnectorDescriptor.Capability.DATA_FOLDER ) ) {
      // CWBA-1371: Administration asks the driver which folder is in use
      assertTrue( org.pentaho.helix.connector.spi.DataFolder.class.isAssignableFrom( own ), "the connector lists the "
        + "data-folder capability, but " + own.getName() + " doesn't implement DataFolder" );
    }
    try {
      Class<?> hosts = Class.forName( own.getName(), false, hostLoader );
      assertNotSame( hosts, own, "the connector uses the server's copy of " + own.getName() );
    } catch ( ClassNotFoundException expected ) {
      // the server doesn't have it at all: better still
    }
    assertSame( SourceConnector.class, loader.loadClass( SourceConnector.class.getName() ), "the SPI must be the "
      + "server's" );
    assertThrows( ClassNotFoundException.class, () -> loader.loadClass( ConnectorRegistry.class.getName() ),
      "server classes other than the SPI are visible to the connector" );
  }
}
