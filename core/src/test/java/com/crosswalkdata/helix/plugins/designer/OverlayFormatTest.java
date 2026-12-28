/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.plugins.designer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;

/** CWDI-507: what a Pipeline Designer overlay may hold, what is refused and what only warns. */
class OverlayFormatTest {

  static final String WHERE = "pdi/masking.jar!/META-INF/helix-designer/steps/DataMasking.json";

  /** An overlay using every part of the format, as the built-in ones do. */
  static final String FULL = """
    {
      "x-format": 1,
      "properties": {
        "FIELDS": {
          "type": "array", "title": "Fields", "x-xml-path": "fields", "x-xml-item": "field",
          "x-get-fields": "NAME",
          "items": {
            "type": "object",
            "properties": {
              "NAME": { "type": "string", "title": "Field", "x-xml-path": "name", "x-source": "fields" },
              "RULE": { "type": "string", "title": "Rule", "x-xml-path": "rule", "x-widget": "select",
                        "enum": ["HASH", "MASK"], "x-enum-names": ["Hash", "Mask"] },
              "KEEP": { "type": "boolean", "title": "Keep", "x-xml-path": "keep", "x-true": "Y", "x-false": "N" }
            }
          }
        },
        "connection": { "type": "string", "title": "Key store", "x-widget": "connection", "x-xml-path": "connection" },
        "keyfile": { "type": "string", "title": "Key file", "x-xml-path": "keyfile", "x-file-filter": "*.key" }
      },
      "x-hide": ["internal"],
      "x-tabs": [ { "title": "Fields", "properties": ["FIELDS"] },
                  { "title": "Keys", "properties": ["connection", "keyfile"] } ],
      "x-file": { "keyfile": { "widget": "file" } }
    }
    """;

  static List<String> check( String json ) throws PackageRefusedException {
    return OverlayFormat.check( json.getBytes( StandardCharsets.UTF_8 ), WHERE );
  }

  static PackageRefusedException refused( String json ) {
    return assertThrows( PackageRefusedException.class, () -> check( json ) );
  }

  @Test
  void anOverlayUsingTheWholeFormatPassesWithoutWarnings() throws Exception {
    assertEquals( List.of(), check( FULL ) );
  }

  @Test
  void whereItLives() {
    assertEquals( "META-INF/helix-designer/steps/DataMasking.json",
      OverlayFormat.path( OverlayFormat.Kind.STEP, "DataMasking" ) );
    assertEquals( "META-INF/helix-designer/entries/Purge.json", OverlayFormat.path( OverlayFormat.Kind.ENTRY, "Purge" ) );
    assertEquals( OverlayFormat.Kind.ENTRY, OverlayFormat.Kind.of( "entry" ) );
    assertEquals( null, OverlayFormat.Kind.of( "steps" ) );
  }

  @Test
  void anUnknownWidgetOnlyWarnsNamingTheFileAndSetting() throws Exception {
    List<String> w = check( FULL.replace( "\"x-widget\": \"connection\"", "\"x-widget\": \"colour-picker\"" ) );
    assertEquals( 1, w.size(), w.toString() );
    assertTrue( w.get( 0 ).startsWith( WHERE + ": properties.connection uses the widget \"colour-picker\"" ), w.get( 0 ) );
    w = check( FULL.replace( "\"widget\": \"file\"", "\"widget\": \"cloud-file\"" ) );
    assertTrue( w.get( 0 ).contains( "x-file.keyfile uses the widget \"cloud-file\"" ), w.toString() );
  }

  @Test
  void unknownKeysOnlyWarnAtEveryLevel() throws Exception {
    List<String> w = check( FULL
      .replace( "\"x-format\": 1,", "\"x-format\": 1, \"x-layout\": \"wide\"," )
      .replace( "\"x-source\": \"fields\"", "\"x-source\": \"fields\", \"x-colour\": \"red\"" ) );
    assertEquals( 2, w.size(), w.toString() );
    assertTrue( w.get( 0 ).endsWith( ": x-layout isn't an overlay key the designer knows; it leaves it out" ), w.get( 0 ) );
    assertTrue( w.get( 1 ).contains( "properties.FIELDS.items.properties.NAME.x-colour isn't an overlay key" ),
      w.get( 1 ) );
  }

  @Test
  void anXmlPathThatIsNotAPlainRelativeElementPathOnlyWarns() throws Exception {
    for ( String path : List.of( "/fields", "../step", "fields//field", "fields/@name", "a b", "fields/field[1]" ) ) {
      List<String> w = check( FULL.replace( "\"x-xml-path\": \"connection\"", "\"x-xml-path\": \"" + path + "\"" ) );
      assertEquals( 1, w.size(), path + ": " + w );
      assertTrue( w.get( 0 ).contains( "properties.connection.x-xml-path \"" + path + "\" isn't a plain relative" ),
        w.get( 0 ) );
    }
    assertEquals( List.of(), check( FULL.replace( "\"x-xml-path\": \"connection\"",
      "\"x-xml-path\": \"settings/key_store.name\"" ) ) );
  }

  @Test
  void aNewerFormatIsRefusedAsNeedingANewerHelix() {
    PackageRefusedException e = refused( FULL.replace( "\"x-format\": 1", "\"x-format\": 2" ) );
    assertEquals( Reason.HELIX_VERSION, e.refusals().get( 0 ).reason() );
    assertTrue( e.getMessage().contains( WHERE + " is overlay format 2; this server reads up to format 1" ),
      e.getMessage() );
  }

  @Test
  void whatCantBeReadAsAnOverlayIsRefusedNamingTheFile() {
    for ( String bad : List.of(
      "not json",
      "[1, 2]",
      "{\"properties\": {}}",
      "{\"x-format\": \"1\"}",
      "{\"x-format\": 0}",
      "{\"x-format\": 1, \"properties\": []}",
      "{\"x-format\": 1, \"properties\": {\"a\": \"text\"}}",
      "{\"x-format\": 1, \"properties\": {\"a\": {\"title\": 3}}}",
      "{\"x-format\": 1, \"properties\": {\"a\": {\"items\": []}}}",
      "{\"x-format\": 1, \"properties\": {\"a\": {\"enum\": \"A\"}}}",
      "{\"x-format\": 1, \"x-hide\": \"a\"}",
      "{\"x-format\": 1, \"x-tabs\": [{\"title\": \"T\", \"keys\": [\"a\"]}]}",
      "{\"x-format\": 1, \"x-file\": {\"a\": \"file\"}}",
      "{\"x-format\": 1, \"x-format\": 1}",
      "{\"x-format\": 1, /* a comment */ \"x-hide\": []}" ) ) {
      PackageRefusedException e = refused( bad );
      assertEquals( Reason.NOT_A_PACKAGE, e.refusals().get( 0 ).reason(), bad );
      assertTrue( e.getMessage().contains( WHERE ), bad + ": " + e.getMessage() );
    }
  }

  @Test
  void aTooLargeOverlayIsRefused() {
    String big = "{\"x-format\": 1, \"properties\": {\"a\": {\"description\": \""
      + "x".repeat( OverlayFormat.MAX_BYTES ) + "\"}}}";
    assertEquals( Reason.TOO_LARGE, refused( big ).refusals().get( 0 ).reason() );
  }

  @Test
  void theWidgetsAreTheOnesTheDesignerRenders() {
    // Studio Pipelines tests that it renders exactly these; a change here is a change there
    assertEquals( 13, OverlayFormat.WIDGETS.size() );
    assertTrue( OverlayFormat.WIDGETS.containsAll( List.of( "text", "number", "toggle", "select", "code", "password",
      "connection", "step", "path", "file", "folder", "file-save", "repository" ) ) );
  }

  @Test
  void conformanceNamesTheSettingsWhosePathKettleDoesNotWrite() throws Exception {
    byte[] o = FULL.getBytes( StandardCharsets.UTF_8 );
    // a new step's lists are empty: only the container is written
    assertEquals( List.of(), OverlayFormat.pathsNotWritten( o, java.util.Set.of( "fields", "connection", "keyfile" ) ) );
    assertEquals( List.of( "properties.keyfile.x-xml-path \"keyfile\" isn't an element Kettle writes for this step" ),
      OverlayFormat.pathsNotWritten( o, java.util.Set.of( "fields", "connection", "key_file" ) ) );
    assertEquals( 3, OverlayFormat.pathsNotWritten( o, java.util.Set.of() ).size() );
    assertThrows( PackageRefusedException.class,
      () -> OverlayFormat.pathsNotWritten( "[]".getBytes( StandardCharsets.UTF_8 ), java.util.Set.of() ) );
  }
}
