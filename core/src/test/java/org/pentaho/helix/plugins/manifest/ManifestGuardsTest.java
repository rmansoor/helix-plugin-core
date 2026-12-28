/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.manifest.Manifest.Action;
import org.pentaho.helix.plugins.manifest.Manifest.ItemKind;

/** CWBA-1113: each provided item may name the permissions guarding it, and permissions come in 5 languages. */
class ManifestGuardsTest {

  static final String EXAMPLE = "permission-test-plugin";

  @BeforeAll
  static void load() throws Exception {
    ManifestSchemaTest.load();
  }

  static Manifest read() throws Exception {
    return ManifestReader.read( ManifestSchemaTest.example( EXAMPLE ) );
  }

  /** Both the schema and the reader refuse it. */
  static void refused( Consumer<ObjectNode> change ) throws Exception {
    ObjectNode m = ManifestSchemaTest.example( EXAMPLE );
    change.accept( m );
    assertFalse( ManifestSchemaTest.errors( m ).isEmpty(), "the schema should refuse: " + m );
    assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ), "the reader should refuse: " + m );
  }

  /** Only the reader can tell (a rule across fields); returns its message. */
  static String readerRefuses( Consumer<ObjectNode> change ) throws Exception {
    ObjectNode m = ManifestSchemaTest.example( EXAMPLE );
    change.accept( m );
    return assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ) ).getMessage();
  }

  static ObjectNode item( ObjectNode m, String kind, int index ) {
    return (ObjectNode) m.with( "provides" ).get( kind ).get( index );
  }

  @Test
  void theTestPluginIsValidAndItsListsHoldEveryId() throws Exception {
    assertEquals( Set.of(), ManifestSchemaTest.errors( ManifestSchemaTest.example( EXAMPLE ) ) );
    Manifest.Provides p = read().provides();
    assertEquals( List.of( "ptest", "ptestopen" ), p.contentTypes() );
    assertEquals( List.of( "ptest.perspective" ), p.menus() );
    assertEquals( List.of( "ptest.admin" ), p.adminTabs() );
    assertEquals( List.of( "ptest.new" ), p.newItems() );
    assertEquals( List.of( "ptest.job" ), p.scheduleTypes() );
    assertEquals( List.of( "/plugin/permission-test-plugin/api", "/plugin/permission-test-plugin/api/settings",
      "/plugin/permission-test-plugin/public" ), p.restPaths() );
    assertEquals( 7, p.guarded().size() );
  }

  @Test
  void aStringItemIsOpenToEveryone() throws Exception {
    Manifest.Provides p = read().provides();
    assertTrue( p.guard( ItemKind.CONTENT_TYPE, "ptestopen" ).isEmpty() );
    assertTrue( p.guard( ItemKind.REST_PATH, "/plugin/permission-test-plugin/public" ).isEmpty() );
  }

  @Test
  void eachActionNeedsItsOwnPermissionAndView() throws Exception {
    Manifest.Guarded type = read().provides().guard( ItemKind.CONTENT_TYPE, "ptest" ).orElseThrow();
    assertEquals( Set.of( "ptest.use" ), type.required( Action.VIEW ) );
    assertEquals( Set.of( "ptest.use" ), type.required( Action.RUN ) );
    assertEquals( Set.of( "ptest.use", "ptest.design" ), type.required( Action.EDIT ) );
  }

  @Test
  void anActionNotNamedTakesTheNextWeakerOne() {
    Manifest.Guarded viewOnly = new Manifest.Guarded( ItemKind.REST_PATH, "/x", Map.of( Action.VIEW, "a.use" ), Map.of() );
    assertEquals( "a.use", viewOnly.permissionFor( Action.EDIT ).orElseThrow() );
    assertEquals( "a.use", viewOnly.permissionFor( Action.RUN ).orElseThrow() );

    Manifest.Guarded editOnly = new Manifest.Guarded( ItemKind.NEW_ITEM, "n", Map.of( Action.EDIT, "a.design" ), Map.of() );
    assertTrue( editOnly.permissionFor( Action.VIEW ).isEmpty(), "a weaker action never inherits from a stronger one" );
    assertEquals( Set.of( "a.design" ), editOnly.required( Action.EDIT ) );
  }

  @Test
  void restMethodsNeedTheDeclaredActionElseTheDefault() throws Exception {
    Manifest.Provides p = read().provides();
    Manifest.Guarded api = p.guard( ItemKind.REST_PATH, "/plugin/permission-test-plugin/api" ).orElseThrow();
    assertEquals( Action.RUN, api.actionFor( "POST" ), "starting a run is a POST that needs run, not edit" );
    assertEquals( Action.RUN, api.actionFor( "post" ) );
    assertEquals( Action.VIEW, api.actionFor( "GET" ) );
    assertEquals( Action.VIEW, api.actionFor( "HEAD" ) );
    assertEquals( Action.EDIT, api.actionFor( "PUT" ) );
    assertEquals( Action.EDIT, api.actionFor( "DELETE" ) );
    assertEquals( Action.EDIT, api.actionFor( "PROPFIND" ), "an unknown method is not a safe one" );
    assertEquals( Set.of( "ptest.use" ), api.required( api.actionFor( "POST" ) ) );

    Manifest.Guarded settings = p.guard( ItemKind.REST_PATH, "/plugin/permission-test-plugin/api/settings" ).orElseThrow();
    assertEquals( Set.of( "ptest.use", "ptest.design" ), settings.required( settings.actionFor( "POST" ) ) );
  }

  @Test
  void permissionsComeInFiveLanguages() throws Exception {
    Manifest.Permission use = read().permission( "ptest.use" ).orElseThrow();
    assertEquals( "Use the test plugin", use.label( Locale.ENGLISH ) );
    assertEquals( "Testplugin verwenden", use.label( Locale.GERMANY ) );
    assertEquals( "Usar el plugin de prueba", use.label( new Locale( "es", "MX" ) ) );
    assertEquals( "Utiliser le plugin de test", use.label( Locale.FRENCH ) );
    assertEquals( "使用测试插件", use.label( Locale.SIMPLIFIED_CHINESE ) );
    assertEquals( "使用测试插件", use.label( new Locale( "zh" ) ) );
    assertEquals( "Use the test plugin", use.label( Locale.ITALIAN ), "a language Helix doesn't offer: English" );
    assertEquals( "Testdateien sehen, öffnen und ausführen.", use.description( Locale.GERMAN ) );
    assertEquals( List.of( "Report Author" ), use.defaultRoles() );

    Manifest.Permission design = read().permission( "ptest.design" ).orElseThrow();
    assertEquals( null, design.description( Locale.GERMAN ), "no description at all" );
    assertTrue( read().permission( "ptest.other" ).isEmpty() );
  }

  @Test
  void manifestsWrittenBeforeGuardsStillRead() throws Exception {
    Manifest m = ManifestReader.read( ManifestSchemaTest.example( "studio-pipelines" ) );
    assertEquals( List.of(), m.provides().guarded() );
    assertEquals( List.of(), m.provides().newItems() );
    Manifest.Provides old = new Manifest.Provides( List.of( "a" ), List.of(), List.of(), List.of(), List.of(),
      List.of(), List.of(), List.of() );
    assertEquals( List.of(), old.scheduleTypes() );
    assertEquals( List.of(), new Manifest.Permission( "a.b", "A", List.of() ).labels().keySet().stream().toList() );
  }

  @Test
  void bothRefuseAGuardForAnActionTheKindDoesntHave() throws Exception {
    refused( m -> ( (ObjectNode) item( m, "menus", 0 ).get( "guards" ) ).put( "edit", "ptest.use" ) );
    refused( m -> ( (ObjectNode) item( m, "adminTabs", 0 ).get( "guards" ) ).put( "run", "ptest.use" ) );
    refused( m -> ( (ObjectNode) item( m, "newItems", 0 ).get( "guards" ) ).put( "view", "ptest.use" ) );
    refused( m -> ( (ObjectNode) item( m, "scheduleTypes", 0 ).get( "guards" ) ).put( "edit", "ptest.use" ) );
    refused( m -> ( (ObjectNode) item( m, "contentTypes", 0 ).get( "guards" ) ).put( "delete", "ptest.use" ) );
  }

  @Test
  void bothRefuseMalformedGuardedItems() throws Exception {
    refused( m -> item( m, "menus", 0 ).remove( "guards" ) );
    refused( m -> item( m, "menus", 0 ).putObject( "guards" ) );
    refused( m -> item( m, "menus", 0 ).put( "id", "not an id" ) );
    refused( m -> item( m, "menus", 0 ).with( "guards" ).put( "view", "Not.A.Permission" ) );
    refused( m -> item( m, "menus", 0 ).putObject( "methods" ).put( "GET", "view" ) );
    refused( m -> item( m, "restPaths", 0 ).put( "path", "no-slash" ) );
    refused( m -> ( (ArrayNode) m.with( "provides" ).get( "menus" ) ).add( 42 ) );
  }

  @Test
  void bothRefuseBadMethods() throws Exception {
    refused( m -> item( m, "restPaths", 0 ).with( "methods" ).put( "FETCH", "view" ) );
    refused( m -> item( m, "restPaths", 0 ).with( "methods" ).put( "get", "view" ) );
    refused( m -> item( m, "restPaths", 0 ).with( "methods" ).put( "DELETE", "remove" ) );
  }

  @Test
  void bothRefuseLabelsInOtherLanguagesOrTooLong() throws Exception {
    refused( m -> ( (ObjectNode) m.get( "permissions" ).get( 0 ) ).with( "labels" ).put( "it", "Usare" ) );
    refused( m -> ( (ObjectNode) m.get( "permissions" ).get( 0 ) ).with( "labels" ).put( "de", "x".repeat( 81 ) ) );
    refused( m -> ( (ObjectNode) m.get( "permissions" ).get( 0 ) ).with( "labels" ).put( "de", " " ) );
    refused( m -> ( (ObjectNode) m.get( "permissions" ).get( 0 ) ).with( "descriptions" ).put( "pt", "Usar" ) );
    refused( m -> ( (ObjectNode) m.get( "permissions" ).get( 0 ) ).put( "labels", "Testplugin" ) );
  }

  @Test
  void theReaderRefusesAGuardNamingAPermissionThePluginDoesntDeclare() throws Exception {
    String message = readerRefuses( m -> item( m, "menus", 0 ).with( "guards" ).put( "view", "pipelines.use" ) );
    assertTrue( message.contains( "pipelines.use" ), message );
    assertTrue( message.contains( "don't declare" ), message );
  }

  @Test
  void keepAccessIsReadAndDefaultsToFalse() throws Exception {
    ObjectNode m = ManifestSchemaTest.example( EXAMPLE );
    ( (ObjectNode) m.withArray( "permissions" ).get( 0 ) ).put( "keepAccess", true );
    assertEquals( Set.of(), ManifestSchemaTest.errors( m ) );
    Manifest read = ManifestReader.read( m );
    assertTrue( read.permissions().get( 0 ).keepAccess() );
    assertFalse( read.permissions().get( 1 ).keepAccess(), "not set: false" );
  }

  @Test
  void bothRefuseAKeepAccessThatIsntTrueOrFalse() throws Exception {
    refused( m -> ( (ObjectNode) m.withArray( "permissions" ).get( 0 ) ).put( "keepAccess", "yes" ) );
  }

  // ---- CWBA-1191: keepAccessFrom, the server permissions whose holders keep access ----

  static ObjectNode first( ObjectNode m ) {
    return (ObjectNode) m.withArray( "permissions" ).get( 0 );
  }

  @Test
  void keepAccessFromIsReadAndDefaultsToContentUse() throws Exception {
    ObjectNode m = ManifestSchemaTest.example( EXAMPLE );
    first( m ).put( "keepAccess", true ).putArray( "keepAccessFrom" ).add( "org.pentaho.security.administerSecurity" );
    ( (ObjectNode) m.withArray( "permissions" ).get( 1 ) ).put( "keepAccess", true );
    assertEquals( Set.of(), ManifestSchemaTest.errors( m ) );
    Manifest read = ManifestReader.read( m );
    assertEquals( List.of( "org.pentaho.security.administerSecurity" ), read.permissions().get( 0 ).keptFrom() );
    assertEquals( Manifest.Permission.CONTENT_USE, read.permissions().get( 1 ).keptFrom(), "none named: content use" );
    assertEquals( List.of(), new Manifest.Permission( "a.b", "A", List.of() ).keptFrom(), "no keepAccess: nobody" );
  }

  @Test
  void bothRefuseAKeepAccessFromThatIsntAServerPermission() throws Exception {
    // another plugin's permission, or a name the server doesn't know
    refused( m -> first( m ).put( "keepAccess", true ).putArray( "keepAccessFrom" ).add( "reporting.use" ) );
    refused( m -> first( m ).put( "keepAccess", true ).putArray( "keepAccessFrom" ).add( "org.pentaho.nothing" ) );
    String message = readerRefuses( m -> first( m ).put( "keepAccess", true ).putArray( "keepAccessFrom" )
      .add( "reporting.use" ) );
    assertTrue( message.contains( "keepAccessFrom names reporting.use" ) && message.contains( "server's own" ), message );
  }

  @Test
  void keepAccessFromWithoutKeepAccessIsRefused() throws Exception {
    String message = readerRefuses( m -> first( m ).putArray( "keepAccessFrom" )
      .add( "org.pentaho.security.administerSecurity" ) );
    assertTrue( message.contains( "keepAccessFrom needs keepAccess: true" ), message );
  }

  /** CWBA-1116: a guard may use a permission of a plugin this one requires, when requires.plugins lists it. */
  static void takes( ObjectNode m, String plugin, String... permissions ) {
    ObjectNode need = m.with( "requires" ).withArray( "plugins" ).addObject().put( "id", plugin );
    ArrayNode list = need.putArray( "permissions" );
    for ( String p : permissions ) {
      list.add( p );
    }
  }

  @Test
  void aGuardMayUseAPermissionOfARequiredPluginThatItLists() throws Exception {
    ObjectNode m = ManifestSchemaTest.example( EXAMPLE );
    takes( m, "studio-reporting-runtime", "reporting.use" );
    item( m, "menus", 0 ).with( "guards" ).put( "view", "reporting.use" );
    assertEquals( Set.of(), ManifestSchemaTest.errors( m ) );
    Manifest read = ManifestReader.read( m );
    assertEquals( List.of( "reporting.use" ), read.requires().plugins().get( 0 ).permissions() );
    assertEquals( Set.of( "reporting.use" ),
      read.provides().guard( ItemKind.MENU, "ptest.perspective" ).orElseThrow().required( Action.VIEW ) );
    // it stays the other plugin's: this one doesn't declare it, so it never seeds it
    assertTrue( read.permission( "reporting.use" ).isEmpty() );
  }

  @Test
  void theReaderRefusesAPermissionOfAnotherPluginThatRequiresDoesntList() throws Exception {
    String message = readerRefuses( m -> {
      takes( m, "studio-reporting-runtime", "reporting.use" );
      item( m, "menus", 0 ).with( "guards" ).put( "view", "reporting.design" );
    } );
    assertTrue( message.contains( "reporting.design" ), message );
    assertTrue( message.contains( "requires.plugins" ), message );
  }

  @Test
  void theReaderRefusesDeclaringAPermissionItTakesFromAnotherPlugin() throws Exception {
    String message = readerRefuses( m -> takes( m, "studio-reporting-runtime", "ptest.use" ) );
    assertTrue( message.contains( "ptest.use" ), message );
    assertTrue( message.contains( "belongs to the plugin that declares it" ), message );
  }

  @Test
  void bothRefuseABadPermissionIdInRequires() throws Exception {
    refused( m -> takes( m, "studio-reporting-runtime", "Not A Permission" ) );
  }

  @Test
  void theReaderRefusesAMethodWhoseActionNothingGuards() throws Exception {
    String message = readerRefuses( m -> {
      ObjectNode api = item( m, "restPaths", 1 );
      api.putObject( "guards" ).put( "edit", "ptest.design" );
      api.putObject( "methods" ).put( "GET", "view" );
    } );
    assertTrue( message.contains( "methods.GET" ), message );
  }

  @Test
  void theReaderRefusesTheSameIdTwiceAndAPermissionDeclaredTwice() throws Exception {
    assertTrue( readerRefuses( m -> ( (ArrayNode) m.with( "provides" ).get( "contentTypes" ) ).add( "ptest" ) )
      .contains( "names ptest twice" ) );
    assertTrue( readerRefuses( m -> ( (ArrayNode) m.get( "permissions" ) ).addObject().put( "id", "ptest.use" )
      .put( "name", "Again" ) ).contains( "permissions names ptest.use twice" ) );
  }

  @Test
  void stepsJobEntriesAndConnectorsStayPlainIds() throws Exception {
    refused( m -> m.with( "provides" ).putArray( "steps" ).addObject().put( "id", "s" ).putObject( "guards" )
      .put( "view", "ptest.use" ) );
  }
}
