/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.sign;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The public keys a Helix server or PDI installation trusts for plugin packages (CWBA-553). The list ships with the
 * product (not in this repository), so a key can be added, and an old one retired, in a later release.
 *
 * <pre>
 * {
 *   "version": 1,
 *   "keys": [
 *     { "id": "...", "status": "active",  "publicKey": "&lt;PEM or base64 SubjectPublicKeyInfo&gt;" },
 *     { "id": "...", "status": "retired", "publicKey": "..." }
 *   ]
 * }
 * </pre>
 *
 * <p>Every active key is accepted, so a new key can be trusted one release before packages are signed with it. A
 * retired key verifies nothing any more.</p>
 */
public final class TrustedKeys {

  /** One key. */
  public record Key( String id, boolean active, PublicKey publicKey ) {
    public String algorithm() {
      return publicKey.getAlgorithm();
    }
  }

  private static final Pattern ID = Pattern.compile( "^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$" );
  private static final Pattern PEM_ARMOUR = Pattern.compile( "-----(BEGIN|END) [A-Z ]+-----" );

  private final List<Key> keys;

  private TrustedKeys( List<Key> keys ) {
    this.keys = List.copyOf( keys );
  }

  public static TrustedKeys of( List<Key> keys ) {
    return new TrustedKeys( keys );
  }

  public static TrustedKeys read( Path file ) throws IOException {
    try ( InputStream in = Files.newInputStream( file ) ) {
      return read( in );
    } catch ( IllegalArgumentException e ) {
      throw new IOException( file + ": " + e.getMessage(), e );
    }
  }

  /** Reads a key list; a list with a problem is refused as a whole, so a typo can't quietly drop a key. */
  public static TrustedKeys read( InputStream in ) throws IOException {
    JsonNode root = new ObjectMapper().readTree( in.readNBytes( 1 << 20 ) );
    if ( root == null || root.path( "version" ).asInt() != 1 || !root.path( "keys" ).isArray() ) {
      throw new IOException( "not a trusted-keys list (version 1)" );
    }
    List<Key> keys = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for ( JsonNode k : root.path( "keys" ) ) {
      String id = k.path( "id" ).asText();
      if ( !ID.matcher( id ).matches() || !ids.add( id ) ) {
        throw new IOException( "trusted-keys: missing, malformed or repeated key id: " + id );
      }
      String status = k.path( "status" ).asText();
      if ( !status.equals( "active" ) && !status.equals( "retired" ) ) {
        throw new IOException( "trusted-keys: key " + id + " has status " + status + "; use active or retired" );
      }
      keys.add( new Key( id, status.equals( "active" ), publicKey( id, k.path( "publicKey" ).asText() ) ) );
    }
    return new TrustedKeys( keys );
  }

  /** Parses a public key from PEM or from base64 SubjectPublicKeyInfo: EC, RSA or Ed25519. */
  public static PublicKey publicKey( String id, String text ) throws IOException {
    byte[] der;
    try {
      der = Base64.getMimeDecoder().decode( PEM_ARMOUR.matcher( text ).replaceAll( "" ).trim() );
    } catch ( IllegalArgumentException e ) {
      throw new IOException( "trusted-keys: key " + id + " is not PEM or base64" );
    }
    for ( String algorithm : List.of( "EC", "RSA", "Ed25519" ) ) {
      try {
        return KeyFactory.getInstance( algorithm ).generatePublic( new X509EncodedKeySpec( der ) );
      } catch ( Exception ignored ) {
        // try the next algorithm
      }
    }
    throw new IOException( "trusted-keys: key " + id + " is not an EC, RSA or Ed25519 public key" );
  }

  public List<Key> keys() {
    return keys;
  }

  public List<Key> active() {
    return keys.stream().filter( Key::active ).toList();
  }
}
