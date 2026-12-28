/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.pkg.TestPackages;

/** Keys are made here at run time; no key is ever stored in this repository. */
class SignatureVerifierTest {

  @TempDir
  Path dir;

  static KeyPair keys( String kind ) throws Exception {
    KeyPairGenerator g;
    switch ( kind ) {
      case "p256", "p384", "p521" -> {
        g = KeyPairGenerator.getInstance( "EC" );
        g.initialize( new ECGenParameterSpec( "secp" + kind.substring( 1 ) + "r1" ) );
      }
      case "rsa" -> {
        g = KeyPairGenerator.getInstance( "RSA" );
        g.initialize( 2048 );
      }
      default -> g = KeyPairGenerator.getInstance( "Ed25519" );
    }
    return g.generateKeyPair();
  }

  /** What cosign sign-blob writes: the base64 of the signature over the blob. */
  static byte[] sign( KeyPair k, byte[] data ) throws Exception {
    Signature s = Signature.getInstance( SignatureVerifier.algorithm( k.getPublic() ) );
    s.initSign( k.getPrivate() );
    s.update( data );
    return Base64.getEncoder().encode( s.sign() );
  }

  static TrustedKeys.Key trusted( String id, KeyPair k, boolean active ) {
    return new TrustedKeys.Key( id, active, k.getPublic() );
  }

  PluginPackage signedPackage( KeyPair signer ) throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.0.0" );
    p.files.put( "SHA256SUMS.sig", sign( signer, p.sumsText().getBytes( StandardCharsets.UTF_8 ) ) );
    return PluginPackage.open( p.write( dir, "demo-1.0.0.hpk" ) );
  }

  @ParameterizedTest
  @ValueSource( strings = { "p256", "p384", "p521", "rsa", "ed25519" } )
  void acceptsAPackageSignedByATrustedKey( String kind ) throws Exception {
    KeyPair k = keys( kind );
    try ( PluginPackage pkg = signedPackage( k ) ) {
      SignatureVerifier.Verified v =
        SignatureVerifier.verify( pkg, TrustedKeys.of( List.of( trusted( "k1", k, true ) ) ), false );
      assertEquals( Optional.of( "k1" ), v.keyId() );
      assertTrue( v.signed() );
    }
  }

  @Test
  void acceptsAnyActiveKeySoANewKeyCanBeTrustedFirst() throws Exception {
    KeyPair old = keys( "p256" ), next = keys( "p256" );
    TrustedKeys both = TrustedKeys.of( List.of( trusted( "old", old, true ), trusted( "next", next, true ) ) );
    try ( PluginPackage a = signedPackage( old ) ) {
      assertEquals( Optional.of( "old" ), SignatureVerifier.verify( a, both, false ).keyId() );
    }
    try ( PluginPackage b = signedPackage( next ) ) {
      assertEquals( Optional.of( "next" ), SignatureVerifier.verify( b, both, false ).keyId() );
    }
  }

  @Test
  void aRetiredKeyVerifiesNothing() throws Exception {
    KeyPair old = keys( "p256" ), next = keys( "p256" );
    TrustedKeys list = TrustedKeys.of( List.of( trusted( "old", old, false ), trusted( "next", next, true ) ) );
    try ( PluginPackage pkg = signedPackage( old ) ) {
      PackageRefusedException e = assertThrows( PackageRefusedException.class,
        () -> SignatureVerifier.verify( pkg, list, true ) );
      assertEquals( Reason.SIGNATURE, e.refusals().get( 0 ).reason() );
    }
  }

  @Test
  void refusesASignatureByAnUntrustedKey() throws Exception {
    KeyPair mine = keys( "p256" ), theirs = keys( "p256" );
    try ( PluginPackage pkg = signedPackage( theirs ) ) {
      PackageRefusedException e = assertThrows( PackageRefusedException.class,
        () -> SignatureVerifier.verify( pkg, TrustedKeys.of( List.of( trusted( "mine", mine, true ) ) ), true ) );
      assertEquals( Reason.SIGNATURE, e.refusals().get( 0 ).reason() );
      assertEquals( 5, e.refusals().get( 0 ).reason().exitCode() );
    }
  }

  @Test
  void refusesASignatureOverOtherContentOrNotBase64() throws Exception {
    KeyPair k = keys( "p256" );
    TrustedKeys list = TrustedKeys.of( List.of( trusted( "k", k, true ) ) );
    TestPackages p = TestPackages.server( "demo", "1.0.0" );
    p.files.put( "SHA256SUMS.sig", sign( k, "something else".getBytes( StandardCharsets.UTF_8 ) ) );
    try ( PluginPackage pkg = PluginPackage.open( p.write( dir, "demo-1.0.0.hpk" ) ) ) {
      assertThrows( PackageRefusedException.class, () -> SignatureVerifier.verify( pkg, list, true ) );
    }
    p.files.put( "SHA256SUMS.sig", "not base64 at all!".getBytes( StandardCharsets.UTF_8 ) );
    try ( PluginPackage pkg = PluginPackage.open( p.write( dir, "demo-1.0.0.hpk" ) ) ) {
      assertThrows( PackageRefusedException.class, () -> SignatureVerifier.verify( pkg, list, true ) );
    }
  }

  @Test
  void unsignedIsRefusedUnlessTheSettingsFileAllowsIt() throws Exception {
    TrustedKeys list = TrustedKeys.of( List.of( trusted( "k", keys( "p256" ), true ) ) );
    try ( PluginPackage pkg =
            PluginPackage.open( TestPackages.server( "demo", "1.0.0" ).write( dir, "demo-1.0.0.hpk" ) ) ) {
      PackageRefusedException e = assertThrows( PackageRefusedException.class,
        () -> SignatureVerifier.verify( pkg, list, false ) );
      assertEquals( Reason.UNSIGNED, e.refusals().get( 0 ).reason() );
      assertEquals( 5, e.refusals().get( 0 ).reason().exitCode() );
      assertFalse( SignatureVerifier.verify( pkg, list, true ).signed() );
    }
  }

  static String pem( PublicKey key ) {
    return "-----BEGIN " + "PUBLIC KEY-----\n" + Base64.getMimeEncoder().encodeToString( key.getEncoded() )
      + "\n-----END " + "PUBLIC KEY-----\n";
  }

  static TrustedKeys list( String json ) throws IOException {
    return TrustedKeys.read( new ByteArrayInputStream( json.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  @Test
  void readsAKeyListInPemOrBase64() throws Exception {
    KeyPair a = keys( "p256" ), b = keys( "rsa" );
    String json = "{\"version\":1,\"keys\":["
      + "{\"id\":\"a\",\"status\":\"active\",\"publicKey\":\"" + pem( a.getPublic() ).replace( "\r", "" ).replace( "\n", "\\n" ) + "\"},"
      + "{\"id\":\"b\",\"status\":\"retired\",\"publicKey\":\""
      + Base64.getEncoder().encodeToString( b.getPublic().getEncoded() ) + "\"}]}";
    TrustedKeys t = list( json );
    assertEquals( 2, t.keys().size() );
    assertEquals( List.of( "a" ), t.active().stream().map( TrustedKeys.Key::id ).toList() );
    assertEquals( "EC", t.keys().get( 0 ).algorithm() );
    assertEquals( a.getPublic(), t.keys().get( 0 ).publicKey() );
    assertEquals( "RSA", t.keys().get( 1 ).algorithm() );
  }

  @Test
  void refusesAKeyListWithAProblem() throws Exception {
    String key = Base64.getEncoder().encodeToString( keys( "p256" ).getPublic().getEncoded() );
    String entry = "{\"id\":\"a\",\"status\":\"active\",\"publicKey\":\"" + key + "\"}";
    for ( String bad : List.of(
      "{\"version\":2,\"keys\":[]}",
      "{\"version\":1,\"keys\":[" + entry + "," + entry + "]}",
      "{\"version\":1,\"keys\":[" + entry.replace( "active", "maybe" ) + "]}",
      "{\"version\":1,\"keys\":[" + entry.replace( key, "AAAA" ) + "]}",
      "{\"version\":1,\"keys\":[" + entry.replace( "\"a\"", "\"\"" ) + "]}" ) ) {
      assertThrows( IOException.class, () -> list( bad ), bad );
    }
  }
}
