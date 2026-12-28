/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.resolve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.version.Version;

class ResolverTest {

  static final ObjectMapper JSON = new ObjectMapper();
  static final String PATCHED = "a".repeat( 64 );
  static final String STOCK = "b".repeat( 64 );

  static final String PROVIDES = """
    {
      "schema": 1, "product": "helix-server", "helix": "1.0.0-SNAPSHOT", "platform": "11.1.0.0-SNAPSHOT",
      "kettle": "11.1.0.0-SNAPSHOT",
      "libraries": [
        {"name": "classic-core", "version": "11.1.0.0-SNAPSHOT",
         "path": "pentaho-solutions/system/kettle/plugins/pdi-core-plugins/lib/classic-core-11.1.0.0-SNAPSHOT.jar",
         "sha256": "%s"},
        {"name": "classic-core", "version": "11.1.0.0-SNAPSHOT",
         "path": "tomcat/webapps/pentaho/WEB-INF/lib/classic-core-11.1.0.0-SNAPSHOT.jar", "sha256": "%s"},
        {"name": "classic-extensions-olap4j", "version": "11.1.0.0-SNAPSHOT",
         "path": "tomcat/webapps/pentaho/WEB-INF/lib/classic-extensions-olap4j-11.1.0.0-SNAPSHOT.jar",
         "sha256": "%s"}
      ]
    }""".formatted( STOCK, PATCHED, PATCHED );

  static ServerFacts server() throws Exception {
    return ServerFacts.read( new ByteArrayInputStream( PROVIDES.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  static Manifest example( String name, Consumer<ObjectNode> change ) throws Exception {
    try ( InputStream in = ResolverTest.class.getResourceAsStream( "/examples/" + name + ".json" ) ) {
      ObjectNode m = (ObjectNode) JSON.readTree( in );
      change.accept( m );
      return ManifestReader.read( m );
    }
  }

  static Manifest example( String name ) throws Exception {
    return example( name, m -> { } );
  }

  static List<Reason> reasons( Resolver.Result r ) {
    return r.refusals().stream().map( Refusal::reason ).toList();
  }

  @Test
  void readsProvidesJsonFromTheSystemFolder( @TempDir Path dir ) throws Exception {
    Files.createDirectories( dir.resolve( ".plugin-manager" ) );
    Files.writeString( dir.resolve( ServerFacts.PATH ), PROVIDES );
    ServerFacts f = ServerFacts.read( dir );
    assertEquals( Version.parse( "1.0.0-SNAPSHOT" ), f.helix() );
    assertEquals( "11.1", f.kettleLine() );
    assertEquals( 3, f.libraries().size() );
  }

  @Test
  void aPluginThatFitsIsAccepted() throws Exception {
    Resolver.Result r = Resolver.check( example( "studio-reporting" ),
      Resolver.Target.server( server(), List.of( example( "studio-common" ) ) ) );
    assertEquals( List.of(), r.refusals() );
    assertTrue( r.ok() );
  }

  /** The test server's provides.json with another Helix version. */
  static ServerFacts server( String helix ) throws Exception {
    String json = PROVIDES.replace( "\"helix\": \"1.0.0-SNAPSHOT\"", "\"helix\": \"" + helix + "\"" );
    assertTrue( json.contains( helix ) );
    return ServerFacts.read( new ByteArrayInputStream( json.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  // CWBA-1224: every connector needs Helix ">=1.0.0-0 <2.0.0"; development servers report X.Y.Z-SNAPSHOT
  @Test
  void aDevelopmentServerIsCheckedAsItsRelease() throws Exception {
    Manifest m = example( "studio-reporting", x -> x.with( "requires" ).put( "helix", ">=1.0.0-0 <2.0.0" ) );
    for ( String helix : List.of( "1.0.0-SNAPSHOT", "1.1.0-SNAPSHOT", "1.1.0" ) ) {
      Resolver.Result r = Resolver.check( m, Resolver.Target.server( server( helix ), List.of( example( "studio-common" ) ) ) );
      assertEquals( List.of(), r.refusals(), helix );
    }
    Resolver.Result two = Resolver.check( m, Resolver.Target.server( server( "2.0.0-SNAPSHOT" ), List.of( example( "studio-common" ) ) ) );
    assertEquals( List.of( Reason.HELIX_VERSION ), reasons( two ) );
    Manifest newer = example( "studio-reporting", x -> x.with( "requires" ).put( "helix", ">=1.2.0" ) );
    Resolver.Result old = Resolver.check( newer, Resolver.Target.server( server( "1.1.0-SNAPSHOT" ), List.of( example( "studio-common" ) ) ) );
    assertEquals( List.of( Reason.HELIX_VERSION ), reasons( old ) );
    assertTrue( old.refusals().get( 0 ).message().contains( "this server is Helix 1.1.0-SNAPSHOT" ) );
  }

  @Test
  void refusesWhenHelixIsTooOld() throws Exception {
    Manifest m = example( "studio-reporting", x -> x.with( "requires" ).put( "helix", ">=1.1.0" ) );
    Resolver.Result r = Resolver.check( m, Resolver.Target.server( server(), List.of() ) );
    assertEquals( List.of( Reason.HELIX_VERSION ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "needs Helix >=1.1.0; this server is Helix 1.0.0-SNAPSHOT" ) );
  }

  @Test
  void refusesAServerPluginInPdiAndAWrongKettleLine() throws Exception {
    assertEquals( List.of( Reason.HELIX_VERSION ),
      reasons( Resolver.check( example( "studio-reporting" ), Resolver.Target.pdi( "11.1", List.of() ) ) ) );
    assertEquals( List.of( Reason.KETTLE_LINE ),
      reasons( Resolver.check( example( "cdc-plugin" ), Resolver.Target.pdi( "9.4", List.of() ) ) ) );
    assertTrue( Resolver.check( example( "cdc-plugin" ), Resolver.Target.pdi( "10.1", List.of() ) ).ok() );
  }

  @Test
  void refusesWhenJavaIsTooOld() throws Exception {
    Manifest m = example( "cdc-plugin" );
    Resolver.Result r = Resolver.check( m, new Resolver.Target( null, "11.1", 11, List.of(), List.of() ) );
    assertEquals( List.of( Reason.JAVA_VERSION ), reasons( r ) );
  }

  @Test
  void checksServerLibrariesByVersionAndBuild() throws Exception {
    Manifest newer = example( "studio-reporting", x -> ( (ObjectNode) x.with( "requires" ).withArray( "libraries" )
      .get( 0 ) ).put( "version", ">=11.2.0.0" ) );
    Resolver.Result r = Resolver.check( newer, Resolver.Target.server( server(), List.of() ) );
    assertEquals( List.of( Reason.LIBRARY ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "classic-core >=11.2.0.0; this server has 11.1.0.0-SNAPSHOT" ) );

    Manifest patched = example( "studio-reporting", x -> ( (ObjectNode) x.with( "requires" ).withArray( "libraries" )
      .get( 0 ) ).putArray( "sha256" ).add( PATCHED ) );
    assertTrue( Resolver.check( patched, Resolver.Target.server( server(), List.of() ) ).ok(),
      "the server's own copy in WEB-INF/lib decides" );
    Manifest other = example( "studio-reporting", x -> ( (ObjectNode) x.with( "requires" ).withArray( "libraries" )
      .get( 0 ) ).putArray( "sha256" ).add( STOCK.replace( 'b', 'c' ) ) );
    assertEquals( List.of( Reason.LIBRARY ), reasons( Resolver.check( other, Resolver.Target.server( server(), List.of() ) ) ) );

    Manifest missing = example( "studio-reporting", x -> x.with( "requires" ).withArray( "libraries" )
      .addObject().put( "name", "no-such-library" ) );
    assertEquals( List.of( Reason.LIBRARY ), reasons( Resolver.check( missing, Resolver.Target.server( server(), List.of() ) ) ) );
  }

  @Test
  void refusesWhenANeededPluginIsMissingOrTheWrongVersion() throws Exception {
    Manifest pipelines = example( "studio-pipelines" );
    Resolver.Target none = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(), List.of() );
    Resolver.Result r = Resolver.check( pipelines, none );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "needs the plugin studio-common ^0.2.0, which is not installed" ) );

    Manifest oldCommon = example( "studio-common", x -> x.put( "version", "0.1.0" ) );
    Resolver.Target old = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(), List.of( oldCommon ) );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( Resolver.check( pipelines, old ) ) );
  }

  @Test
  void aDevelopmentBuildOfANeededPluginCountsAsItsRelease() throws Exception {
    Manifest pipelines = example( "studio-pipelines" );
    for ( String v : List.of( "0.2.0-SNAPSHOT", "0.2.1-SNAPSHOT" ) ) {
      Manifest common = example( "studio-common", x -> x.put( "version", v ) );
      Resolver.Target t = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(), List.of( common ) );
      assertEquals( List.of(), Resolver.check( pipelines, t ).refusals(), v );
      Resolver.Target needing = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(),
        List.of( example( "studio-common" ), pipelines ) );
      assertEquals( List.of(), Resolver.check( common, needing ).refusals(), v );
    }
    Manifest next = example( "studio-common", x -> x.put( "version", "0.3.0-SNAPSHOT" ) );
    Resolver.Target t = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(), List.of( next ) );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( Resolver.check( pipelines, t ) ) );
  }

  /** studio-pipelines needing permission-test-plugin and guarding its menu with one of that plugin's permissions. */
  static Manifest usingPtest( String... permissions ) throws Exception {
    return example( "studio-pipelines", m -> {
      ObjectNode need = m.with( "requires" ).withArray( "plugins" ).addObject().put( "id", "permission-test-plugin" );
      com.fasterxml.jackson.databind.node.ArrayNode list = need.putArray( "permissions" );
      for ( String p : permissions ) {
        list.add( p );
      }
    } );
  }

  @Test
  void aPluginUsingARequiredPluginsPermissionNeedsThatPluginToDeclareIt() throws Exception {
    // CWBA-1116
    Manifest ptest = example( "permission-test-plugin" );
    Resolver.Target t = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(),
      List.of( example( "studio-common" ), ptest ) );
    assertEquals( List.of(), Resolver.check( usingPtest( "ptest.use" ), t ).refusals() );

    Resolver.Result r = Resolver.check( usingPtest( "ptest.gone" ), t );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "uses the permission ptest.gone of permission-test-plugin" ),
      r.refusals().get( 0 ).message() );

    Resolver.Target without = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(),
      List.of( example( "studio-common" ) ) );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( Resolver.check( usingPtest( "ptest.use" ), without ) ) );
  }

  @Test
  void refusesAnUpgradeThatDropsAPermissionAnotherPluginUses() throws Exception {
    // studio-common 0.2.0 declares common.use; studio-pipelines takes it; an upgrade without it would break the guard
    Manifest common = example( "studio-common", m -> m.putArray( "permissions" ).addObject()
      .put( "id", "common.use" ).put( "name", "Use common" ) );
    Manifest pipelines = example( "studio-pipelines", m -> {
      m.with( "requires" ).withArray( "plugins" ).forEach( need -> {
        if ( "studio-common".equals( need.path( "id" ).asText() ) ) {
          ( (ObjectNode) need ).putArray( "permissions" ).add( "common.use" );
        }
      } );
    } );
    Resolver.Target t = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(), List.of( common ) );
    assertEquals( List.of(), Resolver.check( pipelines, t ).refusals() );

    Resolver.Target installed = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(),
      List.of( common, pipelines ) );
    Manifest withoutIt = example( "studio-common", m -> m.put( "version", "0.2.1" ) );
    Resolver.Result r = Resolver.check( withoutIt, installed );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "uses the permission common.use of studio-common" ),
      r.refusals().get( 0 ).message() );
  }

  @Test
  void refusesAnUpgradeThatBreaksAPluginThatNeedsIt() throws Exception {
    Manifest common1 = example( "studio-common", x -> x.put( "version", "1.0.0" ) );
    Resolver.Target t = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(),
      List.of( example( "studio-common" ), example( "studio-pipelines" ) ) );
    Resolver.Result r = Resolver.check( common1, t );
    assertEquals( List.of( Reason.MISSING_PLUGIN ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "would break it" ) );
  }

  @Test
  void refusesClashesWithInstalledPlugins() throws Exception {
    Manifest other = example( "studio-reporting", x -> {
      x.put( "id", "other-reports" );
      x.put( "name", "Other reports" );
    } );
    Resolver.Result r = Resolver.check( other, Resolver.Target.server( server(), List.of( example( "studio-reporting" ) ) ) );
    assertFalse( r.ok() );
    assertTrue( reasons( r ).stream().allMatch( x -> x == Reason.CLASH ) );
    assertTrue( r.refusals().stream().anyMatch( x -> x.message().contains( "content type xtable" ) ) );
    assertTrue( r.refusals().stream().anyMatch( x -> x.message().contains( "/plugin/studio-reporting/api" ) ) );

    Manifest under = example( "helix-sso", x -> {
      x.put( "id", "sso-two" );
      x.with( "provides" ).putArray( "restPaths" ).add( "/plugin/helix-sso/api/tokens" );
      x.with( "provides" ).putArray( "adminTabs" );
    } );
    assertEquals( List.of( Reason.CLASH ),
      reasons( Resolver.check( under, Resolver.Target.server( server(), List.of( example( "helix-sso" ) ) ) ) ) );

    Manifest steps = example( "cdc-plugin", x -> x.put( "id", "cdc-two" ) );
    assertEquals( List.of( Reason.CLASH ), reasons( Resolver.check( steps, Resolver.Target.pdi( "11.1",
      List.of( example( "cdc-plugin", x -> x.with( "pdi" ).put( "folder", "cdc-old" ) ) ) ) ) ) );
  }

  @Test
  void refusesTwoPluginsThatCarryTheSameConnector() throws Exception {
    // the example needs Helix 1.1; this test server is 1.0
    Consumer<ObjectNode> on10 = x -> x.with( "requires" ).put( "helix", ">=1.0.0 <2.0.0" );
    Manifest installed = example( "connector-postgresql", on10 );
    Manifest other = example( "connector-postgresql", x -> {
      on10.accept( x );
      x.put( "id", "connector-cockroach" );
      x.with( "provides" ).putArray( "connectors" ).add( "cockroachdb" );
    } );
    Resolver.Result r = Resolver.check( other, Resolver.Target.server( server(), List.of( installed ) ) );
    assertEquals( List.of( Reason.CLASH ), reasons( r ) );
    assertTrue( r.refusals().get( 0 ).message().contains( "connector cockroachdb" ), r.refusals().toString() );
    Manifest upgrade = example( "connector-postgresql", x -> {
      on10.accept( x );
      x.put( "version", "0.2.0" );
    } );
    assertTrue( Resolver.check( upgrade, Resolver.Target.server( server(), List.of( installed ) ) ).ok(),
      "an upgrade is fine" );
  }

  @Test
  void anUpgradeDoesNotClashWithItself() throws Exception {
    Manifest next = example( "studio-reporting", x -> x.put( "version", "0.2.0" ) );
    assertTrue( Resolver.check( next, Resolver.Target.server( server(),
      List.of( example( "studio-reporting" ), example( "studio-common" ) ) ) ).ok() );
  }

  @Test
  void warnsWhenPluginsCarryDifferentCopiesOfALibrary() throws Exception {
    Manifest pipelines = example( "studio-pipelines", x -> ( (ObjectNode) x.with( "provides" ).withArray( "bundles" )
      .get( 0 ) ).put( "version", "0.3.0" ) );
    Resolver.Target t = new Resolver.Target( Version.parse( "1.0.0" ), "11.1", 21, List.of(),
      List.of( example( "studio-common" ), example( "studio-reporting" ) ) );
    Resolver.Result r = Resolver.check( pipelines, t );
    assertTrue( r.ok() );
    assertEquals( 1, r.warnings().size() );
    assertTrue( r.warnings().get( 0 ).contains( "Studio Reporting has 0.2.0" ) );
  }
}
