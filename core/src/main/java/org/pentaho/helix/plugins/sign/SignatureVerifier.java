/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.sign;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.pkg.PluginPackage;

/**
 * Checks a package's signature offline (CWBA-553). A package is signed by signing its {@code SHA256SUMS}, which lists
 * every other file with its checksum; {@link PluginPackage} has already checked those checksums, so a good signature
 * covers the whole package.
 *
 * <p>The signature is what {@code cosign sign-blob} writes (decision A5: cosign with a company key held in a managed
 * key service): the base64 of a DER ECDSA signature, or of an RSA PKCS#1 v1.5 or Ed25519 signature, over the bytes of
 * SHA256SUMS. ECDSA uses SHA-256 for P-256, SHA-384 for P-384 and SHA-512 for P-521, RSA uses SHA-256. No
 * transparency log is consulted, so servers without internet verify the same way.</p>
 */
public final class SignatureVerifier {

  /** How a package passed: signed by a trusted key, or unsigned and allowed by the settings file. */
  public record Verified( Optional<String> keyId ) {
    public boolean signed() {
      return keyId.isPresent();
    }
  }

  private SignatureVerifier() {
  }

  /**
   * @param allowUnsigned the development switch from the settings file; never settable from a browser. It allows a
   *                      package with no signature, not one with a bad signature.
   */
  public static Verified verify( PluginPackage pkg, TrustedKeys trusted, boolean allowUnsigned )
    throws PackageRefusedException {
    String who = pkg.manifest().name() + " " + pkg.manifest().version();
    Optional<byte[]> sig = pkg.signature();
    if ( sig.isEmpty() ) {
      if ( allowUnsigned ) {
        return new Verified( Optional.empty() );
      }
      throw new PackageRefusedException( Reason.UNSIGNED, who + " is not signed. Only signed packages can be "
        + "installed (unsigned ones only on a development server, with allow-unsigned in the settings file)" );
    }
    Optional<String> by = signer( pkg.sha256sums(), sig.get(), trusted );
    if ( by.isEmpty() ) {
      throw new PackageRefusedException( Reason.SIGNATURE, who + " has a signature that doesn't match any trusted "
        + "key; it may have been changed, or signed by someone else" );
    }
    return new Verified( by );
  }

  /** The id of the active key that made {@code signature} over {@code data}, if any. */
  public static Optional<String> signer( byte[] data, byte[] signature, TrustedKeys trusted ) {
    byte[] raw;
    try {
      raw = Base64.getMimeDecoder().decode( new String( signature, StandardCharsets.US_ASCII ).trim() );
    } catch ( IllegalArgumentException e ) {
      return Optional.empty();
    }
    for ( TrustedKeys.Key key : trusted.active() ) {
      if ( verifies( key.publicKey(), data, raw ) ) {
        return Optional.of( key.id() );
      }
    }
    return Optional.empty();
  }

  static boolean verifies( PublicKey key, byte[] data, byte[] raw ) {
    try {
      Signature s = Signature.getInstance( algorithm( key ) );
      s.initVerify( key );
      s.update( data );
      return s.verify( raw );
    } catch ( GeneralSecurityException | RuntimeException e ) {
      return false;
    }
  }

  static String algorithm( PublicKey key ) {
    if ( key instanceof ECPublicKey ec ) {
      int bits = ec.getParams().getCurve().getField().getFieldSize();
      return bits > 384 ? "SHA512withECDSA" : bits > 256 ? "SHA384withECDSA" : "SHA256withECDSA";
    }
    return switch ( key.getAlgorithm() ) {
      case "RSA" -> "SHA256withRSA";
      case "Ed25519", "EdDSA" -> "Ed25519";
      default -> throw new IllegalArgumentException( "unsupported key " + key.getAlgorithm() );
    };
  }
}
