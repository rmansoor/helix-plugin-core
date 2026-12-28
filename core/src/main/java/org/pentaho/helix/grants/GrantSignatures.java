/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.grants;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * How a worker signs its calls with a run grant (CWBA-624d), shared by the worker's {@link RunGrantClient} and the
 * server's {@link GrantRequestVerifier}.
 *
 * <p>Binding sends the grant once ({@code X-Helix-Grant}) and consumes it; the server answers a grant id. Every later
 * call carries {@code X-Helix-Grant-Id: <id>} and {@code X-Helix-Signature: v1 t=<seconds>,n=<nonce>,s=<sig>}. The
 * signature is Ed25519, by the run's own key, over the lines
 *
 * <pre>
 * v1
 * METHOD
 * /raw/path
 * raw query (or empty)
 * t
 * n
 * body hash
 * </pre>
 *
 * where the body hash is the lower-case hex SHA-256 of the body, or, for a streamed body (VFS reads and writes),
 * {@code UNSIGNED-PAYLOAD:<length>} or {@code UNSIGNED-PAYLOAD:chunked}, as S3 does; TLS protects such a body.
 */
public final class GrantSignatures {

  public static final String GRANT_HEADER = "X-Helix-Grant";
  public static final String GRANT_ID_HEADER = "X-Helix-Grant-Id";
  public static final String SIGNATURE_HEADER = "X-Helix-Signature";
  public static final String VERSION = "v1";
  public static final String UNSIGNED = "UNSIGNED-PAYLOAD";
  static final String ALGORITHM = "Ed25519";

  private GrantSignatures() {
  }

  /** The lower-case hex SHA-256 of a body. */
  public static String bodyHash( byte[] body ) {
    try {
      return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( body == null ? new byte[ 0 ] : body ) );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  /** The body hash of a streamed body: its length, or {@code chunked} when it isn't known. */
  public static String unsigned( long contentLength ) {
    return UNSIGNED + ":" + ( contentLength < 0 ? "chunked" : Long.toString( contentLength ) );
  }

  /** The text that is signed. */
  public static String canonical( String method, String rawPath, String rawQuery, long time, String nonce,
                                  String bodyHash ) {
    return VERSION + "\n" + method.toUpperCase( Locale.ROOT ) + "\n"
      + ( rawPath == null || rawPath.isEmpty() ? "/" : rawPath ) + "\n" + ( rawQuery == null ? "" : rawQuery ) + "\n"
      + time + "\n" + nonce + "\n" + bodyHash;
  }

  static byte[] sign( PrivateKey key, String canonical ) throws GeneralSecurityException {
    Signature s = Signature.getInstance( ALGORITHM );
    s.initSign( key );
    s.update( canonical.getBytes( StandardCharsets.UTF_8 ) );
    return s.sign();
  }

  static boolean verify( PublicKey key, String canonical, byte[] signature ) {
    try {
      Signature s = Signature.getInstance( ALGORITHM );
      s.initVerify( key );
      s.update( canonical.getBytes( StandardCharsets.UTF_8 ) );
      return s.verify( signature );
    } catch ( GeneralSecurityException | RuntimeException e ) {
      return false;
    }
  }

  /** The header value for a signature. */
  public static String header( long time, String nonce, byte[] signature ) {
    return VERSION + " t=" + time + ",n=" + nonce + ",s=" + b64( signature );
  }

  /** A parsed {@code X-Helix-Signature}: time, nonce and signature. */
  public record Parsed( long time, String nonce, byte[] signature ) {
  }

  public static Optional<Parsed> parse( String header ) {
    if ( header == null || !header.startsWith( VERSION + " " ) || header.length() > 512 ) {
      return Optional.empty();
    }
    Map<String, String> parts = new LinkedHashMap<>();
    for ( String p : header.substring( VERSION.length() + 1 ).split( "," ) ) {
      int eq = p.indexOf( '=' );
      if ( eq <= 0 ) {
        return Optional.empty();
      }
      parts.put( p.substring( 0, eq ).trim(), p.substring( eq + 1 ).trim() );
    }
    try {
      String n = parts.get( "n" );
      if ( n == null || n.length() < 16 || n.length() > 64 || !n.matches( "[A-Za-z0-9_-]+" ) ) {
        return Optional.empty();
      }
      return Optional.of( new Parsed( Long.parseLong( parts.get( "t" ) ), n, unb64( parts.get( "s" ) ) ) );
    } catch ( RuntimeException e ) {
      return Optional.empty();
    }
  }

  /** A public key as it travels: base64url of its X.509 encoding. */
  public static String encodeKey( PublicKey key ) {
    return b64( key.getEncoded() );
  }

  /** @throws IllegalArgumentException when it isn't an Ed25519 public key */
  public static PublicKey decodeKey( String encoded ) {
    try {
      return KeyFactory.getInstance( ALGORITHM ).generatePublic( new X509EncodedKeySpec( unb64( encoded ) ) );
    } catch ( GeneralSecurityException | RuntimeException e ) {
      throw new IllegalArgumentException( "not an Ed25519 public key" );
    }
  }

  static String b64( byte[] b ) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString( b );
  }

  static byte[] unb64( String s ) {
    return Base64.getUrlDecoder().decode( s );
  }
}
