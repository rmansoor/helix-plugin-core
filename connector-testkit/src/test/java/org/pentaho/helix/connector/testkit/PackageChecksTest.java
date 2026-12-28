/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.TestAbortedException;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;

/** The package checks' own cases (CWBA-1108): the signature with allow-unsigned off, and a customer's driver. */
class PackageChecksTest {

  @TempDir
  Path work;

  /** Signs {@code hpk}'s SHA256SUMS as sign-hpk does (ECDSA P-256 over the file, base64 DER, as cosign writes it). */
  private static void sign( Path hpk, KeyPair key ) throws Exception {
    try ( FileSystem zip = FileSystems.newFileSystem( URI.create( "jar:" + hpk.toUri() ), Map.of() ) ) {
      Signature s = Signature.getInstance( "SHA256withECDSA" );
      s.initSign( key.getPrivate() );
      s.update( Files.readAllBytes( zip.getPath( "SHA256SUMS" ) ) );
      Files.writeString( zip.getPath( "SHA256SUMS.sig" ), Base64.getEncoder().encodeToString( s.sign() ) );
    }
  }

  private static KeyPair key() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance( "EC" );
    g.initialize( new ECGenParameterSpec( "secp256r1" ) );
    return g.generateKeyPair();
  }

  private Path trusted( KeyPair key ) throws Exception {
    Path f = work.resolve( "trusted-keys.json" );
    Files.writeString( f, "{\"version\":1,\"keys\":[{\"id\":\"test-key\",\"status\":\"active\",\"publicKey\":\""
      + Base64.getEncoder().encodeToString( key.getPublic().getEncoded() ) + "\"}]}", StandardCharsets.UTF_8 );
    return f;
  }

  /** Runs {@code check} with {@value ConnectorConformance#TRUSTED_KEYS} set to {@code keys}, then restores it. */
  private static void withTrustedKeys( Path keys, ThrowingRunnable check ) throws Exception {
    String before = System.getProperty( ConnectorConformance.TRUSTED_KEYS );
    System.setProperty( ConnectorConformance.TRUSTED_KEYS, keys.toString() );
    try {
      check.run();
    } finally {
      if ( before == null ) {
        System.clearProperty( ConnectorConformance.TRUSTED_KEYS );
      } else {
        System.setProperty( ConnectorConformance.TRUSTED_KEYS, before );
      }
    }
  }

  interface ThrowingRunnable {
    void run() throws Exception;
  }

  @Test
  void aPackageSignedByATrustedKeyPasses() throws Exception {
    Path hpk = H2PackageConformanceTest.h2Package( work, "signed" );
    KeyPair key = key();
    sign( hpk, key );
    withTrustedKeys( trusted( key ), () -> PackageChecks.signedByTrustedKey( hpk ) );
  }

  @Test
  void anUnsignedPackageFailsWhenKeysAreGiven() throws Exception {
    Path hpk = H2PackageConformanceTest.h2Package( work, "unsigned" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> withTrustedKeys( trusted( key() ), () -> PackageChecks.signedByTrustedKey( hpk ) ) );
    assertEquals( Refusal.Reason.UNSIGNED, e.refusals().get( 0 ).reason() );
  }

  @Test
  void anotherKeysSignatureFails() throws Exception {
    Path hpk = H2PackageConformanceTest.h2Package( work, "otherkey" );
    sign( hpk, key() );
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> withTrustedKeys( trusted( key() ), () -> PackageChecks.signedByTrustedKey( hpk ) ) );
    assertEquals( Refusal.Reason.SIGNATURE, e.refusals().get( 0 ).reason() );
  }

  @Test
  void withoutKeysTheSignatureCheckIsSkipped() throws Exception {
    Path hpk = H2PackageConformanceTest.h2Package( work, "nokeys" );
    String before = System.getProperty( ConnectorConformance.TRUSTED_KEYS );
    System.clearProperty( ConnectorConformance.TRUSTED_KEYS );
    try {
      assertThrows( TestAbortedException.class, () -> PackageChecks.signedByTrustedKey( hpk ) );
    } finally {
      if ( before != null ) {
        System.setProperty( ConnectorConformance.TRUSTED_KEYS, before );
      }
    }
  }

  @Test
  void aConnectorWaitingForTheCustomersDriverIsSkippedHereButFailsTheKit() throws Exception {
    Path hpk = TestPackages.build( work, "vendor", """
      {"descriptorVersion":1,"id":"vendor","name":"Vendor DB","category":"database","kind":"jdbc",
       "jdbc":{"driverClass":"com.vendor.Driver","urlTemplate":"jdbc:vendor:{db}","urlPrefixes":["jdbc:vendor:"]},
       "driver":{"source":"customer","files":["vendordb-*.jar"],"accepted":{"versions":">=2.0.0 <4.0.0"},
                 "name":"Vendor JDBC","className":"com.vendor.Driver","licence":"Vendor Licence 1.0",
                 "downloadUrl":"https://vendor.example.com/jdbc"},
       "properties":[{"name":"db","label":"Database","type":"string"}],
       "capabilities":["read"]}
      """, "" );
    Path system = work.resolve( "system" );
    try ( org.pentaho.helix.plugins.pkg.PluginPackage pkg = org.pentaho.helix.plugins.pkg.PluginPackage.open( hpk ) ) {
      pkg.unpack( org.pentaho.helix.plugins.pkg.PluginPackage.SERVER, system.resolve( pkg.manifest().id() ) );
    }
    try ( ConnectorRegistry registry = ConnectorRegistry.load( system, new ConnectorRegistry.Options(
      PackageChecksTest.class.getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertTrue( registry.connector( "vendor" ).isEmpty(), "the connector loaded without its driver" );
      // PackageConformance: no driver is supplied, so waiting is expected and the check is skipped
      assertThrows( TestAbortedException.class, () -> PackageChecks.loadsInItsOwnClassLoader( registry, null,
        "vendor", true, PackageChecksTest.class.getClassLoader() ) );
      // ConnectorConformance supplies the driver: still waiting is a failure there
      assertThrows( AssertionFailedError.class, () -> PackageChecks.loadsInItsOwnClassLoader( registry, null,
        "vendor", false, PackageChecksTest.class.getClassLoader() ) );
    }
  }
}
