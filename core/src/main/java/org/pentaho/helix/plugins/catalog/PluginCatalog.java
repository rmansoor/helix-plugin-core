/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.sign.TrustedKeys;
import org.pentaho.helix.plugins.version.Version;

/**
 * The signed plugin catalog the license portal serves (CWDI-358, {@code catalogVersion} 1): every plugin, its
 * versions, channel, SHA-256, requirements and withdrawn flag. Format: the portal's docs/plugin-catalog.md.
 *
 * <p>{@link #read} checks the signature before it reads anything, against the installation's catalog keys
 * ({@code .plugin-manager/catalog-keys.json}): a list of its own, apart from the package keys and never the license
 * key. Fields it doesn't know are ignored; a version it can't read is left out, with the reason in
 * {@link #skipped()}.
 *
 * @param signedBy      the id of the catalog key that signed it
 * @param contentSha256 a SHA-256 of its {@code plugins} as signed, to tell two catalogs with the same content apart
 *                      from different ones ({@link CatalogFreshness})
 */
public record PluginCatalog( int catalogVersion, String generatedAt, String publisher, List<Plugin> plugins,
                             List<String> skipped, String signedBy, String contentSha256 ) {

  public static final int VERSION = 1;
  /** Larger catalogs are refused before they are parsed. */
  public static final int MAX_BYTES = 8 * 1024 * 1024;
  private static final ObjectMapper JSON = new ObjectMapper();

  public record Plugin( String id, String name, String kind, String license, List<Entry> versions ) { }

  /**
   * One version of a plugin.
   *
   * @param manifest the parts of its manifest the catalog carries (id, name, version, kind, license, requires), read
   *                 with {@link ManifestReader}, for the requirement checks; its vendor is "catalog"
   * @param download the portal path that hands out a short-lived download link, or null (withdrawn, or no longer
   *                 released)
   */
  public record Entry( String pluginId, Version version, String channel, String file, String sha256, long size,
                       String published, String minHelix, boolean withdrawn, String withdrawnReason, String download,
                       Manifest manifest ) {
    public boolean beta() {
      return "beta".equals( channel );
    }
  }

  /** Checks the signature, then reads the catalog. A catalog no active catalog key signed is refused (exit 5). */
  public static PluginCatalog read( byte[] json, byte[] signature, TrustedKeys catalogKeys )
    throws PackageRefusedException {
    if ( json.length > MAX_BYTES ) {
      throw new PackageRefusedException( Reason.TOO_LARGE, "The plugin catalog is larger than " + MAX_BYTES
        + " bytes" );
    }
    if ( signature == null || signature.length == 0 ) {
      throw new PackageRefusedException( Reason.UNSIGNED, "The plugin catalog came without a signature" );
    }
    Optional<String> by = SignatureVerifier.signer( json, signature, catalogKeys );
    if ( by.isEmpty() ) {
      throw new PackageRefusedException( Reason.SIGNATURE, catalogKeys.active().isEmpty()
        ? "This installation trusts no catalog key (" + CatalogFiles.CATALOG_KEYS + "), so the plugin catalog can't"
          + " be checked"
        : "The plugin catalog's signature matches none of the trusted catalog keys" );
    }
    JsonNode root;
    try {
      root = JSON.readTree( json );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "The plugin catalog isn't valid JSON" );
    }
    if ( root == null || !root.isObject() || root.path( "catalogVersion" ).asInt( -1 ) != VERSION ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "The plugin catalog isn't catalogVersion " + VERSION
        + ", the one this version of the Plugin Manager reads" );
    }
    List<Plugin> plugins = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    for ( JsonNode p : root.path( "plugins" ) ) {
      String id = p.path( "id" ).asText( "" );
      if ( !ManifestReader.PLUGIN_ID.matcher( id ).matches() ) {
        skipped.add( "a plugin with the id \"" + id + "\", which isn't a plugin id" );
        continue;
      }
      String name = p.path( "name" ).asText( id );
      String kind = p.path( "kind" ).asText( null );
      String license = p.path( "license" ).asText( null );
      List<Entry> entries = new ArrayList<>();
      for ( JsonNode v : p.path( "versions" ) ) {
        String version = v.path( "version" ).asText( "" );
        try {
          entries.add( entry( id, name, kind, license, v ) );
        } catch ( PackageRefusedException | IllegalArgumentException e ) {
          skipped.add( id + " " + version + ": " + e.getMessage() );
        }
      }
      plugins.add( new Plugin( id, name, kind, license, List.copyOf( entries ) ) );
    }
    return new PluginCatalog( VERSION, root.path( "generatedAt" ).asText( null ),
      root.path( "publisher" ).asText( null ), List.copyOf( plugins ), List.copyOf( skipped ), by.get(),
      contentSha256( root.path( "plugins" ) ) );
  }

  private static String contentSha256( JsonNode plugins ) {
    try {
      return java.util.HexFormat.of().formatHex( java.security.MessageDigest.getInstance( "SHA-256" ).digest(
        JSON.writeValueAsBytes( plugins ) ) );
    } catch ( IOException | java.security.NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  private static Entry entry( String id, String name, String kind, String license, JsonNode v )
    throws PackageRefusedException {
    String sha = v.path( "sha256" ).asText( "" );
    if ( !sha.matches( "[0-9a-f]{64}" ) ) {
      throw new IllegalArgumentException( "no SHA-256" );
    }
    ObjectNode m = JSON.createObjectNode();
    m.put( "manifestVersion", 1 );
    m.put( "id", id );
    m.put( "name", name.length() > 80 ? name.substring( 0, 80 ) : name );
    m.put( "version", v.path( "version" ).asText( "" ) );
    m.put( "vendor", "catalog" );
    if ( kind != null ) m.put( "kind", kind );
    if ( license != null ) m.put( "license", license );
    if ( v.path( "requires" ).isObject() && !v.path( "requires" ).isEmpty() ) m.set( "requires", v.get( "requires" ) );
    Manifest manifest = ManifestReader.read( m );
    JsonNode download = v.path( "download" );
    return new Entry( id, manifest.version(), v.path( "channel" ).asText( "stable" ), v.path( "file" ).asText( null ),
      sha, v.path( "size" ).asLong( 0 ), v.path( "published" ).asText( null ), v.path( "minHelix" ).asText( null ),
      v.path( "withdrawn" ).asBoolean( false ), v.path( "withdrawnReason" ).asText( null ),
      download.isTextual() ? download.asText() : null, manifest );
  }

  public Optional<Plugin> plugin( String id ) {
    return plugins.stream().filter( p -> p.id().equals( id ) ).findFirst();
  }

  /** The catalog's entry for one version of a plugin. */
  public Optional<Entry> entry( String id, Version version ) {
    return plugin( id ).flatMap( p -> p.versions().stream().filter( e -> e.version().equals( version ) ).findFirst() );
  }
}
