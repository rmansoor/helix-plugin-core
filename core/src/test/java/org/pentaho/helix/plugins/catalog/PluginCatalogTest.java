/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.KeyPair;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.resolve.ServerFacts;
import org.pentaho.helix.plugins.sign.TrustedKeys;
import org.pentaho.helix.plugins.version.Version;

/** Reading the portal's signed catalog (CWBA-588), and what it offers an installation. */
class PluginCatalogTest {

  static Reason refusal( PackageRefusedException e ) {
    return e.refusals().get( 0 ).reason();
  }

  @Test
  void aCatalogIsReadOnlyWithASignatureFromAnActiveCatalogKey() throws Exception {
    KeyPair key = CatalogFixture.key();
    CatalogFixture f = new CatalogFixture();
    ObjectNode p = f.plugin( "studio-reporting", "server", "helix.studio-reporting" );
    CatalogFixture.version( p, "1.0.0", "stable", CatalogFixture.SHA_A, ">=1.0.0 <2.0.0", 71 );
    byte[] json = f.bytes();

    PluginCatalog c = PluginCatalog.read( json, CatalogFixture.sign( json, key ), CatalogFixture.trusted( key ) );
    assertEquals( "catalog-test", c.signedBy() );
    assertEquals( "https://licensing.example.test", c.publisher() );
    PluginCatalog.Entry e = c.entry( "studio-reporting", Version.parse( "1.0.0" ) ).orElseThrow();
    assertEquals( CatalogFixture.SHA_A, e.sha256() );
    assertEquals( "/api/v1/plugins/packages/71", e.download() );
    assertEquals( Manifest.Kind.SERVER, e.manifest().kind() );
    assertTrue( e.manifest().requires().helix().contains( "1.4.0" ) );

    // another key, a retired key, no signature, one changed byte
    KeyPair other = CatalogFixture.key();
    assertEquals( Reason.SIGNATURE, refusal( assertThrows( PackageRefusedException.class,
      () -> PluginCatalog.read( json, CatalogFixture.sign( json, other ), CatalogFixture.trusted( key ) ) ) ) );
    TrustedKeys retired = TrustedKeys.of( List.of( new TrustedKeys.Key( "old", false, key.getPublic() ) ) );
    assertEquals( Reason.SIGNATURE, refusal( assertThrows( PackageRefusedException.class,
      () -> PluginCatalog.read( json, CatalogFixture.sign( json, key ), retired ) ) ) );
    assertEquals( Reason.UNSIGNED, refusal( assertThrows( PackageRefusedException.class,
      () -> PluginCatalog.read( json, new byte[ 0 ], CatalogFixture.trusted( key ) ) ) ) );
    byte[] changed = json.clone();
    changed[ changed.length / 2 ] ^= 1;
    assertEquals( Reason.SIGNATURE, refusal( assertThrows( PackageRefusedException.class,
      () -> PluginCatalog.read( changed, CatalogFixture.sign( json, key ), CatalogFixture.trusted( key ) ) ) ) );
    // no catalog keys at all: refused, and the message says why
    PackageRefusedException none = assertThrows( PackageRefusedException.class,
      () -> PluginCatalog.read( json, CatalogFixture.sign( json, key ), TrustedKeys.of( List.of() ) ) );
    assertTrue( none.getMessage().contains( CatalogFiles.CATALOG_KEYS ), none.getMessage() );
  }

  @Test
  void anotherCatalogVersionIsRefusedAndUnreadableVersionsAreLeftOut() throws Exception {
    KeyPair key = CatalogFixture.key();
    CatalogFixture f = new CatalogFixture();
    f.root.put( "catalogVersion", 2 );
    byte[] two = f.bytes();
    assertEquals( Reason.BAD_MANIFEST, refusal( assertThrows( PackageRefusedException.class,
      () -> PluginCatalog.read( two, CatalogFixture.sign( two, key ), CatalogFixture.trusted( key ) ) ) ) );

    f = new CatalogFixture();
    f.root.put( "somethingNew", true );
    ObjectNode p = f.plugin( "cdc-plugin", "pdi", "plugin.cdc" );
    CatalogFixture.version( p, "1.0.0", "stable", CatalogFixture.SHA_A, "11.1", 1 ).put( "newField", 1 );
    CatalogFixture.version( p, "not-a-version", "stable", CatalogFixture.SHA_B, "11.1", 2 );
    CatalogFixture.version( p, "1.1.0", "stable", "short", "11.1", 3 );
    f.plugin( "Bad Id", "pdi", "none" );
    byte[] json = f.bytes();
    PluginCatalog c = PluginCatalog.read( json, CatalogFixture.sign( json, key ), CatalogFixture.trusted( key ) );
    assertEquals( List.of( Version.parse( "1.0.0" ) ),
      c.plugin( "cdc-plugin" ).orElseThrow().versions().stream().map( PluginCatalog.Entry::version ).toList() );
    assertEquals( 3, c.skipped().size(), c.skipped().toString() );
  }

  static Resolver.Target server( String helix, Manifest... installed ) {
    return Resolver.Target.server( new ServerFacts( Version.parse( helix ), Version.parse( "11.1.0.0" ),
      Version.parse( "11.1.0.0" ), List.of() ), List.of( installed ) );
  }

  static PluginCatalog read( CatalogFixture f ) throws Exception {
    KeyPair key = CatalogFixture.key();
    byte[] json = f.bytes();
    return PluginCatalog.read( json, CatalogFixture.sign( json, key ), CatalogFixture.trusted( key ) );
  }

  @Test
  void onlyVersionsThisServerCanRunAreOffered() throws Exception {
    CatalogFixture f = new CatalogFixture();
    ObjectNode reporting = f.plugin( "studio-reporting", "server", "helix.studio-reporting" );
    CatalogFixture.version( reporting, "1.0.0", "stable", CatalogFixture.SHA_A, ">=1.0.0 <2.0.0", 1 );
    CatalogFixture.version( reporting, "1.1.0", "stable", CatalogFixture.SHA_B, ">=1.0.0 <2.0.0", 2 );
    CatalogFixture.version( reporting, "2.0.0", "stable", CatalogFixture.SHA_C, ">=2.0.0 <3.0.0", 3 );
    CatalogFixture.version( reporting, "1.2.0-rc.1", "beta", "d".repeat( 64 ), ">=1.0.0 <2.0.0", 4 );
    ObjectNode future = f.plugin( "studio-future", "server", "helix.studio-future" );
    CatalogFixture.version( future, "1.0.0", "stable", "e".repeat( 64 ), ">=3.0.0", 5 );
    ObjectNode cdc = f.plugin( "cdc-plugin", "pdi", "plugin.cdc" );
    CatalogFixture.version( cdc, "1.0.0", "stable", "f".repeat( 64 ), "10.1", 6 );
    CatalogFixture.version( cdc, "1.0.1", "stable", "0".repeat( 64 ), "11.1", 7 );
    PluginCatalog c = read( f );

    CatalogOffers.Result stable = CatalogOffers.of( c, server( "1.4.0" ), false );
    assertEquals( List.of( "studio-reporting 1.1.0", "cdc-plugin 1.0.1" ), stable.available().stream()
      .map( o -> o.id() + " " + o.offer().version() ).sorted( ( a, b ) -> b.compareTo( a ) ).toList() );
    CatalogOffers.Offer r = stable.available().stream().filter( o -> o.id().equals( "studio-reporting" ) )
      .findFirst().orElseThrow();
    // a newer version that needs another Helix is named, with the reason
    assertEquals( Version.parse( "2.0.0" ), r.newer().version() );
    assertTrue( r.why().get( 0 ).contains( "Helix" ), r.why().toString() );
    // a plugin with no version for this server isn't offered; the reason is kept
    assertEquals( 1, stable.notOffered().size() );
    assertTrue( stable.notOffered().get( 0 ).startsWith( "studio-future" ) );

    // beta: the pre-release is newer than 1.1.0
    CatalogOffers.Result beta = CatalogOffers.of( c, server( "1.4.0" ), true );
    assertEquals( Version.parse( "1.2.0-rc.1" ), beta.available().stream()
      .filter( o -> o.id().equals( "studio-reporting" ) ).findFirst().orElseThrow().offer().version() );
  }

  @Test
  void updatesAreNewerThanTheInstalledVersionAndWithdrawnVersionsInUseAreNamed() throws Exception {
    CatalogFixture f = new CatalogFixture();
    ObjectNode reporting = f.plugin( "studio-reporting", "server", "helix.studio-reporting" );
    ObjectNode broken = CatalogFixture.version( reporting, "1.0.0", "stable", CatalogFixture.SHA_A, ">=1.0.0 <2.0.0",
      1 );
    broken.put( "withdrawn", true );
    broken.put( "withdrawnReason", "Loses rows on restart; use 1.0.1" );
    broken.putNull( "download" );
    CatalogFixture.version( reporting, "1.0.1", "stable", CatalogFixture.SHA_B, ">=1.0.0 <2.0.0", 2 );
    ObjectNode sso = f.plugin( "helix-sso", "server", "helix.sso" );
    CatalogFixture.version( sso, "1.0.0", "stable", CatalogFixture.SHA_C, ">=1.0.0 <2.0.0", 3 );
    PluginCatalog c = read( f );

    Manifest installed = c.entry( "studio-reporting", Version.parse( "1.0.0" ) ).orElseThrow().manifest();
    Manifest sameSso = c.entry( "helix-sso", Version.parse( "1.0.0" ) ).orElseThrow().manifest();
    CatalogOffers.Result o = CatalogOffers.of( c, server( "1.4.0", installed, sameSso ), false );
    assertTrue( o.available().isEmpty() );
    assertEquals( 1, o.updates().size() );
    assertEquals( Version.parse( "1.0.1" ), o.updates().get( 0 ).offer().version() );
    assertEquals( Version.parse( "1.0.0" ), o.updates().get( 0 ).installed() );
    assertEquals( List.of( new CatalogOffers.Withdrawn( "studio-reporting", Version.parse( "1.0.0" ),
      "Loses rows on restart; use 1.0.1" ) ), o.withdrawn() );

    // a withdrawn version is never offered or chosen
    CatalogOffers.Result fresh = CatalogOffers.of( c, server( "1.4.0" ), false );
    assertEquals( Version.parse( "1.0.1" ), CatalogOffers.choose( c, server( "1.4.0" ), "studio-reporting", null,
      false ).orElseThrow().version() );
    assertFalse( fresh.available().stream().anyMatch( x -> x.offer().withdrawn() ) );
    assertNull( c.entry( "studio-reporting", Version.parse( "1.0.0" ) ).orElseThrow().download() );
  }
}
