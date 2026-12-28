/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.pkg.TestPackages;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.resolve.ServerFacts;
import org.pentaho.helix.plugins.version.Version;
import org.pentaho.helix.plugins.sign.TrustedKeys;

/** The order of the shared install check (CWBA-716); keys are made at run time. */
class PackageCheckTest {

  @TempDir
  Path dir;

  static KeyPair key() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance( "EC" );
    g.initialize( new ECGenParameterSpec( "secp256r1" ) );
    return g.generateKeyPair();
  }

  static void sign( TestPackages p, KeyPair k ) throws Exception {
    Signature s = Signature.getInstance( "SHA256withECDSA" );
    s.initSign( k.getPrivate() );
    s.update( p.sumsText().getBytes( StandardCharsets.UTF_8 ) );
    p.files.put( "SHA256SUMS.sig", Base64.getEncoder().encode( s.sign() ) );
  }

  static TrustedKeys trusting( KeyPair k ) {
    return TrustedKeys.of( List.of( new TrustedKeys.Key( "k1", true, k.getPublic() ) ) );
  }

  /** A target that remembers it was asked, and for which package. */
  static final class Recorder implements PackageCheck.TargetFor {
    final List<PluginPackage> asked = new ArrayList<>();
    PackageRefusedException refuse;
    String helix = "1.0.0";

    @Override
    public Resolver.Target target( PluginPackage pkg ) throws PackageRefusedException {
      asked.add( pkg );
      if ( refuse != null ) {
        throw refuse;
      }
      return Resolver.Target.server( new ServerFacts( Version.parse( helix ), Version.parse( "11.1.0.0" ), Version.parse( "11.1.0.0" ), List.of() ), List.of() );
    }
  }

  @Test
  void theTargetIsAskedOnlyAfterTheChecksumsAndTheSignature() throws Exception {
    KeyPair k = key();
    Recorder r = new Recorder();
    Path unsigned = StageFixture.server( "demo", "1.0.0" ).write( dir, "demo-1.0.0.hpk" );
    assertEquals( Reason.UNSIGNED, assertThrows( PackageRefusedException.class,
      () -> PackageCheck.check( unsigned, "demo-1.0.0.hpk", trusting( k ), false, r ) ).refusals().get( 0 ).reason() );

    TestPackages changed = StageFixture.server( "demo", "1.0.0" );
    sign( changed, k );
    changed.sums = changed.sumsText();
    changed.text( "server/version.txt", "changed" );
    Path tampered = changed.write( dir, "demo-1.0.0.hpk" );
    assertEquals( Reason.BAD_CHECKSUM, assertThrows( PackageRefusedException.class,
      () -> PackageCheck.check( tampered, "demo-1.0.0.hpk", trusting( k ), true, r ) ).refusals().get( 0 ).reason() );
    assertTrue( r.asked.isEmpty(), "never asked for a package that failed its checksums or signature" );
  }

  @Test
  void aRefusalFromTheTargetComesBeforeTheRequirements() throws Exception {
    KeyPair k = key();
    TestPackages p = StageFixture.server( "demo", "1.0.0" );
    sign( p, k );
    Path file = p.write( dir, "demo-1.0.0.hpk" );
    Recorder r = new Recorder();
    r.helix = "5.0.0"; // would fail the requirements
    r.refuse = new PackageRefusedException( Reason.CLASH, "demo is already installed" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> PackageCheck.check( file, "demo-1.0.0.hpk", trusting( k ), false, r ) );
    assertSame( r.refuse, e );
    assertEquals( "demo", r.asked.get( 0 ).manifest().id() );

    r.refuse = null;
    assertEquals( Reason.HELIX_VERSION, assertThrows( PackageRefusedException.class,
      () -> PackageCheck.check( file, "demo-1.0.0.hpk", trusting( k ), false, r ) ).refusals().get( 0 ).reason() );

    r.helix = "1.0.0";
    try ( PackageCheck.Checked c = PackageCheck.check( file, "demo-1.0.0.hpk", trusting( k ), false, r ) ) {
      assertEquals( "k1", c.verified().keyId().orElseThrow() );
    }
  }

  @Test
  void overlayWarningsReachTheCheckedPackageForThePreview() throws Exception {
    // CWDI-507: what the designer will leave out of a plugin's overlays is shown before install, not refused
    String at = "META-INF/helix-designer/steps/DataMasking.json";
    TestPackages p = TestPackages.pdi( "masking", "0.1.0", "DataMasking",
      "\"designerOverlays\":[{\"kind\":\"step\",\"id\":\"DataMasking\"}]",
      TestPackages.jar( at, "{\"x-format\":1,\"properties\":{\"rule\":{\"x-widget\":\"slider\"}}}" ) );
    KeyPair k = key();
    sign( p, k );
    Path f = p.write( dir, "masking-0.1.0.hpk" );
    try ( PackageCheck.Checked c = PackageCheck.check( f, "masking-0.1.0.hpk", trusting( k ), false,
      pkg -> Resolver.Target.pdi( "11.1", List.of() ) ) ) {
      assertEquals( 1, c.warnings().size(), c.warnings().toString() );
      assertTrue( c.warnings().get( 0 ).contains( "properties.rule uses the widget \"slider\"" ),
        c.warnings().get( 0 ) );
    }
  }
}
