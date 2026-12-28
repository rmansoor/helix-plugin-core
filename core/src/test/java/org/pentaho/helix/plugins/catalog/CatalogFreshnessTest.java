/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.stage.Layout;

/** An older signed catalog than one already read is refused, unless its content is the same (CWBA-568). */
class CatalogFreshnessTest {
  @TempDir
  Path dir;

  Layout layout;
  KeyPair key;

  @BeforeEach
  void setUp() throws Exception {
    layout = Layout.server( dir.resolve( "system" ) );
    Files.createDirectories( layout.root() );
    key = CatalogFixture.key();
  }

  PluginCatalog catalog( String generatedAt, String... versions ) throws Exception {
    CatalogFixture f = new CatalogFixture();
    if ( generatedAt == null ) f.root.remove( "generatedAt" );
    else f.root.put( "generatedAt", generatedAt );
    ObjectNode p = f.plugin( "studio-reporting", "server", "none" );
    long asset = 70;
    for ( String v : versions ) CatalogFixture.version( p, v, "stable", CatalogFixture.SHA_A, ">=1.0.0", asset++ );
    byte[] json = f.bytes();
    return PluginCatalog.read( json, CatalogFixture.sign( json, key ), CatalogFixture.trusted( key ) );
  }

  static Instant at( String s ) {
    return Instant.parse( s );
  }

  @Test
  void theNewestIsRememberedAndAnOlderOneWithOtherContentIsRefused() throws Exception {
    PluginCatalog dec10 = catalog( "2026-12-10T00:00:00Z", "1.0.0" );
    PluginCatalog dec20 = catalog( "2026-12-20T00:00:00Z", "1.0.0", "1.0.1" );
    assertTrue( CatalogFreshness.seen( layout ).isEmpty() );

    CatalogFreshness.check( layout, dec10, at( "2026-12-21T00:00:00Z" ) );
    assertEquals( at( "2026-12-10T00:00:00Z" ), CatalogFreshness.seen( layout ).orElseThrow().generatedAt() );
    CatalogFreshness.check( layout, dec20, at( "2026-12-21T00:00:00Z" ) );
    assertEquals( at( "2026-12-20T00:00:00Z" ), CatalogFreshness.seen( layout ).orElseThrow().generatedAt() );
    // the same one again is fine
    CatalogFreshness.check( layout, dec20, at( "2026-12-21T00:00:00Z" ) );

    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> CatalogFreshness.check( layout, dec10, at( "2026-12-21T00:00:00Z" ) ) );
    assertEquals( Reason.SIGNATURE, e.refusals().get( 0 ).reason() );
    assertTrue( e.getMessage().contains( "before the one this installation already read (2026-12-20T00:00:00Z)" ),
      e.getMessage() );
    assertEquals( at( "2026-12-20T00:00:00Z" ), CatalogFreshness.seen( layout ).orElseThrow().generatedAt(),
      "a refused catalog changes nothing" );
  }

  @Test
  void anOlderOneWithTheSameContentIsAccepted() throws Exception {
    // two portal servers may sign the same content at different times
    CatalogFreshness.check( layout, catalog( "2026-12-20T00:00:00Z", "1.0.0" ), at( "2026-12-21T00:00:00Z" ) );
    CatalogFreshness.check( layout, catalog( "2026-12-19T00:00:00Z", "1.0.0" ), at( "2026-12-21T00:00:00Z" ) );
    assertEquals( at( "2026-12-20T00:00:00Z" ), CatalogFreshness.seen( layout ).orElseThrow().generatedAt() );
  }

  @Test
  void theAgeIsAnsweredAndOlderThanSevenDaysIsOld() throws Exception {
    PluginCatalog c = catalog( "2026-12-10T00:00:00Z", "1.0.0" );
    CatalogFreshness.Age a = CatalogFreshness.check( layout, c, at( "2026-12-17T00:00:00Z" ) );
    assertEquals( 7, a.days() );
    assertFalse( a.old(), "7 days is not old yet" );
    a = CatalogFreshness.check( layout, c, at( "2026-12-17T00:00:01Z" ) );
    assertTrue( a.old() );
    assertTrue( a.warning().contains( "7 days ago (2026-12-10T00:00:00Z)" ), a.warning() );
    assertEquals( 0, CatalogFreshness.check( layout, c, at( "2026-12-01T00:00:00Z" ) ).days(), "clock behind" );
  }

  @Test
  void aCatalogWithoutGeneratedAtIsRefused() throws Exception {
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> CatalogFreshness.check( layout, catalog( null, "1.0.0" ), at( "2026-12-21T00:00:00Z" ) ) );
    assertEquals( Reason.BAD_MANIFEST, e.refusals().get( 0 ).reason() );
  }

  @Test
  void anUnreadableRecordCountsAsNone() throws Exception {
    Files.writeString( layout.root().resolve( CatalogFreshness.FILE ), "not json" );
    assertTrue( CatalogFreshness.seen( layout ).isEmpty() );
    CatalogFreshness.check( layout, catalog( "2026-12-10T00:00:00Z", "1.0.0" ), at( "2026-12-11T00:00:00Z" ) );
    assertEquals( at( "2026-12-10T00:00:00Z" ), CatalogFreshness.seen( layout ).orElseThrow().generatedAt() );
  }
}
