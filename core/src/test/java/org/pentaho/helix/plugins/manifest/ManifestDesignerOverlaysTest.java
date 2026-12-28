/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.crosswalkdata.helix.plugins.designer.OverlayFormat;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.PackageRefusedException;

/** CWDI-507: {@code provides.designerOverlays} lists the designer overlays a plugin ships for its own steps. */
class ManifestDesignerOverlaysTest {

  @BeforeAll
  static void load() throws Exception {
    ManifestSchemaTest.load();
  }

  /** The PDI example (step CdcInput) with a job entry and the given overlays, each "kind:id". */
  static ObjectNode withOverlays( String... overlays ) throws Exception {
    ObjectNode m = ManifestSchemaTest.example( "cdc-plugin" );
    m.with( "provides" ).putArray( "jobEntries" ).add( "CdcPurge" );
    ArrayNode a = m.with( "provides" ).putArray( "designerOverlays" );
    for ( String o : overlays ) {
      String[] kindAndId = o.split( ":" );
      a.addObject().put( "kind", kindAndId[ 0 ] ).put( "id", kindAndId[ 1 ] );
    }
    return m;
  }

  @Test
  void aManifestWithoutOverlaysHasNone() throws Exception {
    assertEquals( List.of(),
      ManifestReader.read( ManifestSchemaTest.example( "cdc-plugin" ) ).provides().designerOverlays() );
    // and code written before CWDI-507 still builds its Provides
    assertEquals( List.of(), new Manifest.Provides( List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
      List.of(), List.of(), List.of(), List.of(), List.of() ).designerOverlays() );
  }

  @Test
  void overlaysForItsOwnStepsAndEntriesAreRead() throws Exception {
    ObjectNode m = withOverlays( "step:CdcInput", "entry:CdcPurge" );
    assertEquals( Set.of(), ManifestSchemaTest.errors( m ) );
    List<Manifest.DesignerOverlay> o = ManifestReader.read( m ).provides().designerOverlays();
    assertEquals( List.of( new Manifest.DesignerOverlay( OverlayFormat.Kind.STEP, "CdcInput" ),
      new Manifest.DesignerOverlay( OverlayFormat.Kind.ENTRY, "CdcPurge" ) ), o );
    assertEquals( "META-INF/helix-designer/entries/CdcPurge.json", o.get( 1 ).path() );
  }

  @Test
  void bothRefuseABadKindOrIdOrAnUnknownField() throws Exception {
    List<ObjectNode> bad = List.of( withOverlays( "steps:CdcInput" ), withOverlays( "step:../x" ),
      withOverlays( "step:CdcInput", "step:CdcInput" ) );
    for ( ObjectNode m : bad ) {
      assertFalse( ManifestSchemaTest.errors( m ).isEmpty(), "the schema should refuse: " + m );
      assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ), "the reader should refuse: " + m );
    }
    ObjectNode extra = withOverlays( "step:CdcInput" );
    ( (ObjectNode) extra.with( "provides" ).get( "designerOverlays" ).get( 0 ) ).put( "path", "x.json" );
    assertFalse( ManifestSchemaTest.errors( extra ).isEmpty() );
    assertThrows( PackageRefusedException.class, () -> ManifestReader.read( extra ) );
  }

  @Test
  void theReaderRefusesAnOverlayForAStepThePluginDoesNotProvide() throws Exception {
    for ( String o : List.of( "step:TableInput", "entry:CdcInput", "step:CdcPurge" ) ) {
      PackageRefusedException e = assertThrows( PackageRefusedException.class,
        () -> ManifestReader.read( withOverlays( o ) ) );
      assertTrue( e.getMessage().contains( "a plugin overlays only its own" ), e.getMessage() );
    }
  }
}
