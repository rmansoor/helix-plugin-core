/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import org.pentaho.helix.plugins.sign.TrustedKeys;

/** Catalogs in the portal's format (catalogVersion 1), signed with keys made at run time. */
public final class CatalogFixture {
  private static final ObjectMapper JSON = new ObjectMapper();

  public final ObjectNode root = JSON.createObjectNode();
  private final ArrayNode plugins;

  public CatalogFixture() {
    root.put( "catalogVersion", 1 );
    root.put( "generatedAt", "2026-12-24T12:00:00Z" );
    root.put( "publisher", "https://licensing.example.test" );
    plugins = root.putArray( "plugins" );
  }

  public static KeyPair key() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance( "EC" );
    g.initialize( new ECGenParameterSpec( "secp256r1" ) );
    return g.generateKeyPair();
  }

  public static TrustedKeys trusted( KeyPair key ) {
    return TrustedKeys.of( List.of( new TrustedKeys.Key( "catalog-test", true, key.getPublic() ) ) );
  }

  /** The trusted-keys file format, for an installation's catalog-keys.json. */
  public static String trustedJson( KeyPair key ) {
    return "{\"version\":1,\"keys\":[{\"id\":\"catalog-test\",\"status\":\"active\",\"publicKey\":\""
      + Base64.getEncoder().encodeToString( key.getPublic().getEncoded() ) + "\"}]}";
  }

  public ObjectNode plugin( String id, String kind, String license ) {
    ObjectNode p = plugins.addObject();
    p.put( "id", id );
    p.put( "name", id + " name" );
    p.put( "kind", kind );
    p.put( "license", license );
    p.putArray( "versions" );
    return p;
  }

  /** A version with a server-style requires.helix (or kettle lines for kind pdi). */
  public static ObjectNode version( ObjectNode plugin, String version, String channel, String sha256, String helix,
                                    long assetId ) {
    ObjectNode v = ( (ArrayNode) plugin.get( "versions" ) ).addObject();
    v.put( "version", version );
    v.put( "channel", channel );
    v.put( "file", plugin.path( "id" ).asText() + "-" + version + ".hpk" );
    v.put( "sha256", sha256 );
    v.put( "size", 100 );
    v.put( "published", "2026-12-20T10:00:00Z" );
    ObjectNode requires = v.putObject( "requires" );
    if ( "pdi".equals( plugin.path( "kind" ).asText() ) ) {
      requires.putArray( "kettle" ).add( helix );
    } else {
      requires.put( "helix", helix );
    }
    v.put( "withdrawn", false );
    v.put( "download", "/api/v1/plugins/packages/" + assetId );
    return v;
  }

  public byte[] bytes() throws Exception {
    return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes( root );
  }

  public static byte[] sign( byte[] data, KeyPair key ) throws Exception {
    Signature s = Signature.getInstance( "SHA256withECDSA" );
    s.initSign( key.getPrivate() );
    s.update( data );
    return Base64.getEncoder().encode( s.sign() );
  }

  public static final String SHA_A = "a".repeat( 64 );
  public static final String SHA_B = "b".repeat( 64 );
  public static final String SHA_C = "c".repeat( 64 );
}
