/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pentaho.helix.plugins.PackageRefusedException;

/** CWBA-551: the examples are valid manifests, and the schema refuses what the package format forbids. */
class ManifestSchemaTest {

  static final ObjectMapper JSON = new ObjectMapper();
  static JsonSchema schema;

  @BeforeAll
  static void load() throws Exception {
    try ( InputStream in = ManifestSchemaTest.class.getResourceAsStream(
      "/org/pentaho/helix/plugins/schema/helix-plugin.schema.json" ) ) {
      schema = JsonSchemaFactory.getInstance( SpecVersion.VersionFlag.V202012 ).getSchema( in );
    }
  }

  static ObjectNode example( String name ) throws Exception {
    try ( InputStream in = ManifestSchemaTest.class.getResourceAsStream( "/examples/" + name + ".json" ) ) {
      return (ObjectNode) JSON.readTree( in );
    }
  }

  static Set<ValidationMessage> errors( ObjectNode manifest ) {
    return schema.validate( manifest );
  }

  @ParameterizedTest
  @ValueSource( strings = { "studio-reporting", "studio-common", "studio-pipelines", "helix-sso", "helix-tray",
    "cdc-plugin", "connector-postgresql", "permission-test-plugin" } )
  void examplesAreValid( String name ) throws Exception {
    ObjectNode m = example( name );
    assertEquals( Set.of(), errors( m ), name );
    assertEquals( name, ManifestReader.read( m ).id(), "the reader accepts what the schema accepts" );
    assertEquals( name, m.get( "id" ).asText(), "an example is named after its plugin id" );
  }

  @Test
  void everyKindHasAnExample() throws Exception {
    List<String> kinds = List.of( "server", "library", "both", "pdi" );
    List<String> names = List.of( "studio-reporting", "studio-common", "studio-pipelines", "cdc-plugin" );
    for ( int i = 0; i < kinds.size(); i++ ) {
      assertEquals( kinds.get( i ), example( names.get( i ) ).get( "kind" ).asText() );
    }
  }

  void refused( String example, Consumer<ObjectNode> change ) throws Exception {
    ObjectNode m = example( example );
    change.accept( m );
    assertFalse( errors( m ).isEmpty(), "should be refused: " + m );
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ),
      "the reader refuses what the schema refuses: " + m );
    assertFalse( e.getMessage().isBlank() );
  }

  @Test
  void connectorIdsAreIdsAndUnique() throws Exception {
    assertEquals( List.of( "postgresql", "cockroachdb" ),
      ManifestReader.read( example( "connector-postgresql" ) ).provides().connectors() );
    refused( "connector-postgresql", m -> ( (ArrayNode) m.with( "provides" ).get( "connectors" ) ).add( "postgresql" ) );
    refused( "connector-postgresql", m -> ( (ArrayNode) m.with( "provides" ).get( "connectors" ) ).add( "Postgres" ) );
    refused( "connector-postgresql", m -> m.with( "provides" ).put( "connectors", "postgresql" ) );
  }

  @Test
  void refusesAnUnknownManifestVersion() throws Exception {
    refused( "studio-reporting", m -> m.put( "manifestVersion", 2 ) );
  }

  @Test
  void refusesIdsThatAreNotFolderNames() throws Exception {
    refused( "studio-reporting", m -> m.put( "id", "../system" ) );
    refused( "studio-reporting", m -> m.put( "id", "Studio_Reporting" ) );
    refused( "studio-reporting", m -> m.put( "id", "x" ) );
  }

  @Test
  void refusesVersionsThatAreNotSemver() throws Exception {
    refused( "studio-reporting", m -> m.put( "version", "1.0" ) );
    refused( "studio-reporting", m -> m.put( "version", "11.1.0.0-SNAPSHOT" ) );
  }

  @Test
  void needsALicenseIdOrNone() throws Exception {
    refused( "studio-reporting", m -> m.remove( "license" ) );
    refused( "studio-reporting", m -> m.put( "license", "" ) );
    refused( "studio-reporting", m -> m.put( "license", "studio reporting" ) );
  }

  @Test
  void serverPartsNeedAHelixRangeAndPdiPartsAKettleLine() throws Exception {
    refused( "studio-reporting", m -> ( (ObjectNode) m.get( "requires" ) ).remove( "helix" ) );
    refused( "cdc-plugin", m -> ( (ObjectNode) m.get( "requires" ) ).remove( "kettle" ) );
    refused( "studio-pipelines", m -> ( (ObjectNode) m.get( "requires" ) ).remove( "kettle" ) );
    refused( "studio-pipelines", m -> ( (ObjectNode) m.get( "requires" ) ).remove( "helix" ) );
    refused( "cdc-plugin", m -> ( (ObjectNode) m.get( "requires" ) ).putArray( "kettle" ).add( "11" ) );
  }

  @Test
  void refusesPathsOutsideTheirRoot() throws Exception {
    for ( String bad : List.of( "../secrets", "/etc", "a/../b", "a/./b", ".", "a\\b" ) ) {
      refused( "studio-reporting", m -> ( (ObjectNode) m.withArray( "data" ).get( 0 ) ).put( "path", bad ) );
      refused( "helix-sso", m -> m.withArray( "settings" ).set( 0, JSON.getNodeFactory().textNode( bad ) ) );
    }
  }

  @Test
  void repositoryDataStaysBelowEtc() throws Exception {
    ObjectNode m = example( "studio-reporting" );
    ( (ObjectNode) m.withArray( "data" ).get( 0 ) ).put( "root", "repository" ).put( "path", "etc/datasets/secure/vfs-connections.json" );
    assertEquals( Set.of(), errors( m ) );
    assertEquals( "repository", ManifestReader.read( m ).data().get( 0 ).root() );
    for ( String bad : List.of( "home/admin", "public/x", "etcetera/x" ) ) {
      refused( "studio-reporting", x -> ( (ObjectNode) x.withArray( "data" ).get( 0 ) ).put( "root", "repository" ).put( "path", bad ) );
    }
    refused( "studio-reporting", x -> ( (ObjectNode) x.withArray( "data" ).get( 0 ) ).put( "root", "database" ) );
  }

  @Test
  void refusesUnknownFieldsAndRanges() throws Exception {
    refused( "studio-reporting", m -> m.put( "installScript", "rm -rf /" ) );
    refused( "studio-reporting", m -> ( (ObjectNode) m.get( "requires" ) ).put( "helix", "latest" ) );
    refused( "studio-reporting", m -> ( (ObjectNode) m.get( "requires" ) ).put( "helix", ">=1.0.0;<2" ) );
    refused( "helix-sso", m -> m.putArray( "safety" ).add( "keep-forever" ) );
  }

  @Test
  void acceptsTheRangeForms() throws Exception {
    for ( String range : List.of( "*", "1.2.3", ">=1.0.0 <2.0.0", "^0.2.0", "~1.2.0", ">=11.1.0.0", "=1.0.0-rc.1" ) ) {
      ObjectNode m = example( "studio-reporting" );
      ( (ObjectNode) m.get( "requires" ) ).put( "helix", range );
      assertTrue( errors( m ).isEmpty(), range );
      ManifestReader.read( m );
    }
  }

  @Test
  void libraryRequirementsMayNameAcceptedBuilds() throws Exception {
    ObjectNode m = example( "studio-reporting" );
    ArrayNode libs = (ArrayNode) m.get( "requires" ).get( "libraries" );
    ( (ObjectNode) libs.get( 0 ) ).putArray( "sha256" ).add( "0".repeat( 64 ) );
    assertTrue( errors( m ).isEmpty() );
    ManifestReader.read( m );
    ( (ObjectNode) libs.get( 0 ) ).putArray( "sha256" ).add( "not-a-checksum" );
    assertFalse( errors( m ).isEmpty() );
    assertThrows( PackageRefusedException.class, () -> ManifestReader.read( m ) );
  }
}
