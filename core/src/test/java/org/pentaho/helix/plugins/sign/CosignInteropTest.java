/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.pkg.TestPackages;

/**
 * A package signed by the real cosign verifies here, offline (decision A5). CI installs cosign and sets
 * HELIX_COSIGN_INTEROP=1; the key pair is made by cosign in a temporary folder for this run only.
 */
class CosignInteropTest {

  @TempDir
  Path dir;

  String run( List<String> command, String password ) throws Exception {
    ProcessBuilder pb = new ProcessBuilder( command ).directory( dir.toFile() ).redirectErrorStream( true );
    pb.environment().put( "COSIGN_PASSWORD", password );
    Process p = pb.start();
    String out = new String( p.getInputStream().readAllBytes(), StandardCharsets.UTF_8 );
    assertEquals( 0, p.waitFor(), String.join( " ", command ) + "\n" + out );
    return out;
  }

  @Test
  void aPackageSignedByCosignVerifiesOffline() throws Exception {
    assumeTrue( "1".equals( System.getenv( "HELIX_COSIGN_INTEROP" ) ), "set in CI, where cosign is installed" );
    String password = UUID.randomUUID().toString();
    run( List.of( "cosign", "generate-key-pair", "--output-key-prefix", "interop" ), password );

    TestPackages p = TestPackages.server( "demo", "1.0.0" );
    Files.writeString( dir.resolve( "SHA256SUMS" ), p.sumsText() );
    run( List.of( "cosign", "sign-blob", "--yes", "--tlog-upload=false", "--key", "interop.key",
      "--output-signature", "SHA256SUMS.sig", "SHA256SUMS" ), password );
    p.files.put( "SHA256SUMS.sig", Files.readAllBytes( dir.resolve( "SHA256SUMS.sig" ) ) );

    TrustedKeys trusted = TrustedKeys.of( List.of( new TrustedKeys.Key( "interop", true,
      TrustedKeys.publicKey( "interop", Files.readString( dir.resolve( "interop.pub" ) ) ) ) ) );
    try ( PluginPackage pkg = PluginPackage.open( p.write( dir, "demo-1.0.0.hpk" ) ) ) {
      assertEquals( Optional.of( "interop" ), SignatureVerifier.verify( pkg, trusted, false ).keyId() );
    }

    // and a package changed after signing is refused
    p.text( "server/plugin.xml", "<plugin name=\"demo\" changed=\"yes\"/>" );
    p.sums = p.sumsText();
    try ( PluginPackage pkg = PluginPackage.open( p.write( dir, "demo-1.0.0.hpk" ) ) ) {
      assertThrows( PackageRefusedException.class, () -> SignatureVerifier.verify( pkg, trusted, false ) );
    }
  }
}
