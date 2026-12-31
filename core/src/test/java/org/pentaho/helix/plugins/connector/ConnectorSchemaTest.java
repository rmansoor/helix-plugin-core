/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Driver;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Kind;

/**
 * CWBA-617: the example descriptors are valid; the schema and the reader refuse the same broken descriptors; and the
 * reader also refuses what the schema can't express.
 */
class ConnectorSchemaTest {

  static final ObjectMapper JSON = new ObjectMapper();
  static JsonSchema schema;

  @BeforeAll
  static void load() throws Exception {
    try ( InputStream in = ConnectorSchemaTest.class.getResourceAsStream(
      "/org/pentaho/helix/plugins/schema/connector.schema.json" ) ) {
      schema = JsonSchemaFactory.getInstance( SpecVersion.VersionFlag.V202012 ).getSchema( in );
    }
  }

  static ObjectNode example( String name ) throws Exception {
    try ( InputStream in = ConnectorSchemaTest.class.getResourceAsStream( "/examples/connectors/" + name + ".json" ) ) {
      return (ObjectNode) JSON.readTree( in );
    }
  }

  static ConnectorDescriptor read( ObjectNode n ) throws PackageRefusedException {
    return ConnectorReader.read( n, "connector.json" );
  }

  @ParameterizedTest
  @ValueSource( strings = { "postgresql", "oracle", "mongodb" } )
  void examplesAreValid( String name ) throws Exception {
    ObjectNode d = example( name );
    assertEquals( Set.of(), schema.validate( d ), name );
    assertEquals( name, read( d ).id() );
  }

  @Test
  void readsWhatTheExamplesSay() throws Exception {
    ConnectorDescriptor pg = read( example( "postgresql" ) );
    assertEquals( Kind.JDBC, pg.kind() );
    assertEquals( "org.postgresql.Driver", pg.jdbc().driverClass() );
    assertTrue( pg.jdbc().accepts( "jdbc:postgresql://db:5432/sales" ) );
    assertFalse( pg.jdbc().accepts( "jdbc:h2:mem:x" ) );
    assertFalse( pg.jdbc().accepts( null ) );
    assertEquals( List.of( "password" ), pg.secretProperties() );
    assertEquals( 5432L, pg.property( "port" ).orElseThrow().defaultValue() );
    assertEquals( "sslmode", pg.property( "sslrootcert" ).orElseThrow().showWhen().property() );
    assertTrue( pg.can( Capability.UPSERT ) );
    assertEquals( Driver.Source.BUNDLED, pg.driver().source() );
    assertEquals( 15, pg.limits().connectTimeoutSeconds() );
    assertNull( pg.limits().queryTimeoutSeconds() );

    ConnectorDescriptor oracle = read( example( "oracle" ) );
    assertEquals( Driver.Source.CUSTOMER, oracle.driver().source() );
    assertEquals( List.of( "ojdbc11*.jar" ), oracle.driver().files() );
    assertTrue( oracle.driver().acceptedVersions() != null );

    ConnectorDescriptor mongo = read( example( "mongodb" ) );
    assertEquals( Kind.NATIVE, mongo.kind() );
    assertNull( mongo.jdbc() );
    assertEquals( "org.pentaho.helix.connectors.mongodb.MongoConnector", mongo.nativeImpl().factoryClass() );
  }

  /** Both the schema and the reader refuse it. */
  void refused( String example, Consumer<ObjectNode> change ) throws Exception {
    ObjectNode d = example( example );
    change.accept( d );
    assertFalse( schema.validate( d ).isEmpty(), "the schema should refuse: " + d );
    readerRefuses( d );
  }

  /** Only the reader can tell (a rule JSON Schema can't state). */
  void readerOnly( String example, Consumer<ObjectNode> change ) throws Exception {
    ObjectNode d = example( example );
    change.accept( d );
    assertEquals( Set.of(), schema.validate( d ), "the schema can't see this one: " + d );
    readerRefuses( d );
  }

  void readerRefuses( ObjectNode d ) {
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> read( d ), "should refuse: " + d );
    assertFalse( e.refusals().isEmpty() );
    e.refusals().forEach( r -> assertTrue( r.message().startsWith( "connector.json" ), r.message() ) );
  }

  @Test
  void refusesAnUnknownVersionAndUnknownFields() throws Exception {
    refused( "postgresql", d -> d.put( "descriptorVersion", 2 ) );
    refused( "postgresql", d -> d.remove( "descriptorVersion" ) );
    refused( "postgresql", d -> d.put( "colour", "blue" ) );
    refused( "postgresql", d -> d.with( "jdbc" ).put( "driverJar", "x.jar" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 0 ) ).put( "hidden", true ) );
  }

  @Test
  void aJdbcConnectorMayListFiles() throws Exception {
    ObjectNode d = example( "postgresql" );
    d.withArray( "capabilities" ).add( "files" );
    assertEquals( Set.of(), schema.validate( d ) );
    assertTrue( read( d ).can( Capability.FILES ) );
    assertFalse( read( example( "postgresql" ) ).can( Capability.FILES ) );
  }

  @Test
  void aJdbcConnectorMayListDataFolder() throws Exception {
    ObjectNode d = example( "postgresql" );
    d.withArray( "capabilities" ).add( "data-folder" );
    assertEquals( Set.of(), schema.validate( d ) );
    assertTrue( read( d ).can( Capability.DATA_FOLDER ) );
  }

  @Test
  void workersDefaultIsTrueUnlessTheConnectorSaysFalse() throws Exception {
    assertTrue( read( example( "postgresql" ) ).workersDefault() );
    ObjectNode d = example( "postgresql" );
    d.put( "workersDefault", false );
    assertEquals( Set.of(), schema.validate( d ) );
    assertFalse( read( d ).workersDefault() );
    d.put( "workersDefault", true );
    assertTrue( read( d ).workersDefault() );
    refused( "postgresql", n -> n.put( "workersDefault", "no" ) );
  }

  @Test
  void refusesBadIdsCategoriesAndKinds() throws Exception {
    refused( "postgresql", d -> d.put( "id", "Postgres" ) );
    refused( "postgresql", d -> d.put( "id", "../pg" ) );
    refused( "postgresql", d -> d.put( "category", "relational" ) );
    refused( "postgresql", d -> d.put( "kind", "odbc" ) );
    refused( "postgresql", d -> d.remove( "name" ) );
  }

  @Test
  void aJdbcConnectorHasJdbcAndANativeOneHasNative() throws Exception {
    refused( "postgresql", d -> d.remove( "jdbc" ) );
    refused( "postgresql", d -> d.putObject( "native" ).put( "factoryClass", "a.B" ) );
    refused( "mongodb", d -> d.remove( "native" ) );
    refused( "mongodb", d -> d.put( "kind", "jdbc" ) );
    // CWBA-1370: files is for a JDBC connector, whose driver says where the folder is
    readerOnly( "mongodb", d -> d.withArray( "capabilities" ).add( "files" ) );
    readerOnly( "mongodb", d -> d.withArray( "capabilities" ).add( "data-folder" ) );
    refused( "postgresql", d -> d.with( "jdbc" ).put( "driverClass", "Driver" ) );
    refused( "postgresql", d -> d.with( "jdbc" ).put( "driverClass", "org.postgresql.Driver; rm" ) );
  }

  @Test
  void urlsAreJdbcUrlsWithPrefixesTheyStartWith() throws Exception {
    refused( "postgresql", d -> d.with( "jdbc" ).put( "urlTemplate", "postgresql://{host}" ) );
    refused( "postgresql", d -> d.with( "jdbc" ).putArray( "urlPrefixes" ) );
    refused( "postgresql", d -> d.with( "jdbc" ).putArray( "urlPrefixes" ).add( "jdbc:postgresql" ) );
    readerOnly( "postgresql", d -> d.with( "jdbc" ).put( "urlTemplate", "jdbc:mysql://{host}:{port}/{database}" ) );
  }

  @Test
  void placeholdersNameProperties() throws Exception {
    readerOnly( "postgresql", d -> d.with( "jdbc" ).put( "urlTemplate", "jdbc:postgresql://{hostname}/{database}" ) );
    readerOnly( "postgresql", d -> d.with( "jdbc" ).put( "urlTemplate", "jdbc:postgresql://{host/{database}" ) );
    readerOnly( "postgresql", d -> d.with( "jdbc" ).put( "urlTemplate", "jdbc:postgresql://{host}}/x" ) );
  }

  @Test
  void secretsNeverGoIntoTheUrlAndHaveNoDefault() throws Exception {
    readerOnly( "postgresql", d -> d.with( "jdbc" )
      .put( "urlTemplate", "jdbc:postgresql://{host}:{port}/{database}?password={password}" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 4 ) ).put( "default", "secret" ) );
  }

  @Test
  void propertiesAreWellFormed() throws Exception {
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 0 ) ).put( "type", "float" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 0 ) ).put( "name", "1host" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 5 ) ).remove( "values" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 0 ) ).putArray( "values" ).add( "a" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 0 ) ).put( "group", "extra" ) );
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 6 ) ).with( "showWhen" ).putArray( "equals" ) );
    readerOnly( "postgresql", d -> d.withArray( "properties" ).add( d.withArray( "properties" ).get( 0 ).deepCopy() ) );
    readerOnly( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 1 ) ).put( "default", "5432" ) );
    readerOnly( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 5 ) ).put( "default", "allow" ) );
    readerOnly( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 6 ) ).with( "showWhen" )
      .put( "property", "tls" ) );
    readerOnly( "postgresql", d -> ( (ObjectNode) d.withArray( "properties" ).get( 6 ) ).with( "showWhen" )
      .put( "property", "sslrootcert" ) );
  }

  /** CWBA-652: a vfs-connection property, one at most, on a native connector, never secret, with no default. */
  @Test
  void aVfsConnectionPropertyIsOneOnANativeConnector() throws Exception {
    java.util.function.Supplier<ObjectNode> vfs = () -> {
      ObjectNode p = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
      p.put( "name", "storage" ).put( "label", "Storage" ).put( "type", "vfs-connection" ).put( "required", true );
      return p;
    };
    ObjectNode ok = example( "mongodb" );
    ok.withArray( "properties" ).add( vfs.get() );
    assertEquals( Set.of(), schema.validate( ok ) );
    assertEquals( ConnectorDescriptor.PropertyType.VFS_CONNECTION, read( ok ).property( "storage" ).orElseThrow().type() );
    readerOnly( "mongodb", d -> {
      d.withArray( "properties" ).add( vfs.get() );
      d.withArray( "properties" ).add( vfs.get().put( "name", "other" ) );
    } );
    readerOnly( "postgresql", d -> d.withArray( "properties" ).add( vfs.get() ) );
    readerOnly( "mongodb", d -> d.withArray( "properties" ).add( vfs.get().put( "secret", true ) ) );
    readerOnly( "mongodb", d -> d.withArray( "properties" ).add( vfs.get().put( "default", "abc" ) ) );
    refused( "mongodb", d -> d.withArray( "properties" ).add( vfs.get().put( "type", "vfs_connection" ) ) );
  }

  /** CWBA-1061: a server-choice lists the names in one of this connector's own server settings, never a secret. */
  @Test
  void aServerChoiceNamesOneOfThisConnectorsServerSettings() throws Exception {
    java.util.function.Supplier<ObjectNode> choice = () -> {
      ObjectNode p = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
      p.put( "name", "endpoint" ).put( "label", "Endpoint" ).put( "type", "server-choice" )
        .put( "choicesFrom", "helix.postgresql.endpoints" ).put( "default", "main" );
      return p;
    };
    ObjectNode ok = example( "postgresql" );
    ok.withArray( "properties" ).add( choice.get() );
    assertEquals( Set.of(), schema.validate( ok ) );
    ConnectorDescriptor.Property p = read( ok ).property( "endpoint" ).orElseThrow();
    assertEquals( ConnectorDescriptor.PropertyType.SERVER_CHOICE, p.type() );
    assertEquals( "helix.postgresql.endpoints", p.choicesFrom() );
    refused( "postgresql", d -> d.withArray( "properties" ).add( choice.get().without( "choicesFrom" ) ) );
    refused( "postgresql", d -> {
      ObjectNode secret = choice.get();
      secret.remove( "default" );
      d.withArray( "properties" ).add( secret.put( "secret", true ) );
    } );
    refused( "postgresql", d -> d.withArray( "properties" ).add( choice.get().put( "type", "string" ) ) );
    refused( "postgresql", d -> d.withArray( "properties" ).add( choice.get().put( "choicesFrom", "java.home" ) ) );
    refused( "postgresql", d -> d.withArray( "properties" ).add( choice.get().put( "choicesFrom", "helix.postgresql" ) ) );
    refused( "postgresql", d -> d.withArray( "properties" ).add( choice.get().put( "choicesFrom", "helix.postgresql.a.b" ) ) );
    // another connector's setting, or a default that isn't a name: only the reader can tell
    readerOnly( "postgresql", d -> d.withArray( "properties" ).add( choice.get().put( "choicesFrom", "helix.duckdb.s3Endpoints" ) ) );
    readerOnly( "postgresql", d -> d.withArray( "properties" ).add( choice.get().put( "default", "https://x" ) ) );
  }

  @Test
  void authNamesKnownMethodsAndProperties() throws Exception {
    refused( "postgresql", d -> ( (ObjectNode) d.withArray( "auth" ).get( 0 ) ).put( "id", "magic" ) );
    readerOnly( "postgresql", d -> ( (ArrayNode) d.withArray( "auth" ).get( 0 ).get( "properties" ) ).add( "token" ) );
  }

  @Test
  void capabilitiesIncludeReadOrWrite() throws Exception {
    refused( "postgresql", d -> d.putArray( "capabilities" ).add( "browse" ).add( "test" ) );
    refused( "postgresql", d -> d.putArray( "capabilities" ).add( "read" ).add( "teleport" ) );
    refused( "postgresql", d -> d.putArray( "capabilities" ) );
    refused( "postgresql", d -> d.remove( "capabilities" ) );
  }

  @Test
  void aCustomerDriverSaysWhichBuildsLoad() throws Exception {
    refused( "oracle", d -> d.with( "driver" ).remove( "accepted" ) );
    refused( "oracle", d -> d.with( "driver" ).remove( "files" ) );
    refused( "oracle", d -> d.with( "driver" ).putObject( "accepted" ) );
    refused( "oracle", d -> d.with( "driver" ).with( "accepted" ).putArray( "sha256" ).add( "abc" ) );
    refused( "oracle", d -> d.with( "driver" ).put( "downloadUrl", "http://example.com/driver" ) );
    refused( "oracle", d -> d.with( "driver" ).put( "source", "download" ) );
    refused( "oracle", d -> d.with( "driver" ).putArray( "files" ).add( "../ojdbc.jar" ) );
    refused( "oracle", d -> d.with( "driver" ).with( "accepted" ).put( "versions", "newest" ) );
  }

  @Test
  void limitsStayInRange() throws Exception {
    refused( "postgresql", d -> d.with( "limits" ).put( "connectTimeoutSeconds", 0 ) );
    refused( "postgresql", d -> d.with( "limits" ).put( "maxPoolSize", 5000 ) );
    refused( "postgresql", d -> d.with( "limits" ).put( "retries", 3 ) );
  }

  @Test
  void refusesWhatIsNotJsonOrTooLarge() {
    assertThrows( PackageRefusedException.class, () -> ConnectorReader.read(
      new ByteArrayInputStream( "not json".getBytes( StandardCharsets.UTF_8 ) ), "c.json" ) );
    assertThrows( PackageRefusedException.class, () -> ConnectorReader.read(
      new ByteArrayInputStream( "{\"a\":1,\"a\":2}".getBytes( StandardCharsets.UTF_8 ) ), "c.json" ) );
    byte[] big = new byte[ ConnectorReader.MAX_BYTES + 10 ];
    java.util.Arrays.fill( big, (byte) ' ' );
    assertThrows( PackageRefusedException.class, () -> ConnectorReader.read( new ByteArrayInputStream( big ), "c.json" ) );
  }

  @Test
  void reportsEveryProblemAtOnce() throws Exception {
    ObjectNode d = example( "postgresql" );
    d.put( "category", "relational" );
    d.with( "jdbc" ).put( "urlTemplate", "jdbc:postgresql://{nohost}" );
    d.putArray( "capabilities" ).add( "browse" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> read( d ) );
    assertEquals( 3, e.refusals().size(), e.refusals().toString() );
  }
}
