/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.manifest;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.PackageRefusedException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-1113: {@code replaces} names the ids a renamed plugin had, so what was kept for them passes to it. */
class ManifestReplacesTest {

  @BeforeAll
  static void load() throws Exception {
    ManifestSchemaTest.load();
  }

  static ObjectNode withReplaces( String... ids ) throws Exception {
    ObjectNode m = ManifestSchemaTest.example( ManifestGuardsTest.EXAMPLE );
    var a = m.putArray( "replaces" );
    for ( String id : ids ) {
      a.add( id );
    }
    return m;
  }

  @Test
  void aManifestWithoutReplacesReplacesNothing() throws Exception {
    assertEquals( List.of(), ManifestGuardsTest.read().replaces() );
  }

  @Test
  void theOldIdsAreRead() throws Exception {
    ObjectNode m = withReplaces( "old-permission-test", "older-test" );
    assertEquals( Set.of(), ManifestSchemaTest.errors( m ) );
    assertEquals( List.of( "old-permission-test", "older-test" ), ManifestReader.read( m ).replaces() );
  }

  @Test
  void bothRefuseABadIdOrTheSameIdTwice() throws Exception {
    for ( ObjectNode m : List.of( withReplaces( "Old.Plugin" ), withReplaces( "a" ), withReplaces( "old-x", "old-x" ) ) ) {
      assertFalse( ManifestSchemaTest.errors( m ).isEmpty(), "the schema should refuse: " + m );
      assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ), "the reader should refuse: " + m );
    }
    ObjectNode notAList = ManifestSchemaTest.example( ManifestGuardsTest.EXAMPLE );
    notAList.put( "replaces", "old-x" );
    assertFalse( ManifestSchemaTest.errors( notAList ).isEmpty() );
    assertThrows( PackageRefusedException.class, () -> ManifestReader.read( notAList ) );
  }

  @Test
  void theReaderRefusesThePluginsOwnId() throws Exception {
    ObjectNode m = withReplaces( "permission-test-plugin" );
    String why = assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ) ).getMessage();
    assertTrue( why.contains( "own id" ), why );
  }

  @Test
  void theOldConstructorStillWorks() throws Exception {
    Manifest r = ManifestGuardsTest.read();
    Manifest old = new Manifest( r.manifestVersion(), r.id(), r.name(), r.version(), r.vendor(), r.description(),
      r.kind(), r.license(), r.requires(), r.provides(), r.permissions(), r.settings(), r.data(), r.pdiFolder(),
      r.safety() );
    assertEquals( List.of(), old.replaces() );
  }
}
