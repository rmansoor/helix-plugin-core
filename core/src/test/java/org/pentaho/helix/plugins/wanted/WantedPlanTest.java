/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.wanted;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.stage.Action;
import org.pentaho.helix.plugins.stage.Stager;
import org.pentaho.helix.plugins.manifest.ManifestReader;

class WantedPlanTest {

  @TempDir
  Path dir;

  static Manifest manifest( String id, String version, boolean signIn ) throws Exception {
    String json = "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\"" + version
      + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\",\"requires\":{\"helix\":\">=1.0.0\"}"
      + ( signIn ? ",\"safety\":[\"sign-in\"]" : "" ) + "}";
    return ManifestReader.read( new ByteArrayInputStream( json.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  WantedState wanted( String yaml ) throws Exception {
    Path f = dir.resolve( "plugins.yaml" );
    Files.writeString( f, yaml );
    return WantedState.read( f );
  }

  List<WantedPlan.Available> packages( String... names ) throws Exception {
    Path p = dir.resolve( "packages" );
    Files.createDirectories( p );
    for ( String n : names ) {
      Files.writeString( p.resolve( n ), "x" );
    }
    Files.writeString( p.resolve( "README.txt" ), "not a package" );
    return WantedPlan.scan( p );
  }

  static String summary( WantedPlan plan ) {
    return plan.steps().stream().map( s -> s.kind().json() + " " + s.id() + ( s.to() == null ? "" : " " + s.to() ) )
      .collect( Collectors.joining( ", " ) );
  }

  @Test
  void installsMissingAndUpgradesToTheNewestPackageInRange() throws Exception {
    WantedState w = wanted( "packages: packages\nplugins:\n  reporting: 1.1.x\n  tray: ^1.0.0\n  cdc: '2.0.1'\n"
      + "  cda: '*'\n" );
    List<WantedPlan.Available> a = packages( "reporting-1.1.0.hpk", "reporting-1.1.3.hpk", "reporting-1.2.0.hpk",
      "tray-1.0.0.hpk", "tray-1.4.2.hpk", "cdc-2.0.1.hpk", "my-plugin-v2.hpk" );
    WantedPlan plan = WantedPlan.compute( w, List.of( manifest( "reporting", "1.0.4", false ),
      manifest( "tray", "1.4.2", false ) ), Set.of( "cda" ), Set.of(), id -> false, a );
    assertEquals( "keep cda, install cdc 2.0.1, upgrade reporting 1.1.3, keep tray", summary( plan ) );
    assertEquals( dir.resolve( "packages/reporting-1.1.3.hpk" ), plan.steps().get( 2 ).pkg() );
    assertTrue( plan.problems().isEmpty() );
  }

  @Test
  void problemsAreReportedAndTheRestGoesAhead() throws Exception {
    WantedState w = wanted( "packages: packages\nplugins:\n  reporting: 1.0.x\n  missing: ^1.0.0\n  busy: '*'\n"
      + "  sso: ^1.5.0\n  old: { version: ^3.0.0, keep-installed: true }\n  fresh: ^1.0.0\n" );
    List<WantedPlan.Available> a = packages( "reporting-1.0.2.hpk", "busy-1.0.0.hpk", "sso-1.5.0.hpk",
      "fresh-1.0.0.hpk" );
    WantedPlan plan = WantedPlan.compute( w, List.of( manifest( "reporting", "1.1.0", false ), manifest( "sso", "1.0.0",
      true ), manifest( "old", "2.0.0", false ) ), Set.of(), Set.of( "busy" ), id -> false, a );
    assertEquals( "problem busy, install fresh 1.0.0, problem missing, keep old, problem reporting 1.0.2, "
      + "problem sso 1.5.0", summary( plan ) );
    assertEquals( 1, plan.changes().size() );
    assertTrue( plan.problems().get( 1 ).message().contains( "no package of missing" ) );
    assertTrue( plan.problems().get( 2 ).message().contains( "roll back" ) );
    assertTrue( plan.problems().get( 3 ).message().contains( "signing in" ) );
  }

  @Test
  void removeOthersIsOffByDefaultAndNeverTouchesBuiltInOrSignInPlugins() throws Exception {
    List<Manifest> installed = List.of( manifest( "reporting", "1.0.0", false ), manifest( "extra", "1.0.0", false ),
      manifest( "sso", "1.0.0", true ), manifest( "auth", "1.0.0", false ) );
    WantedState off = wanted( "plugins:\n  reporting: '*'\n" );
    assertEquals( "keep reporting", summary( WantedPlan.compute( off, installed, Set.of( "cda" ), Set.of(),
      id -> false, List.of() ) ) );
    WantedState on = wanted( "plugins:\n  reporting: '*'\nremove-others: true\n" );
    WantedPlan plan = WantedPlan.compute( on, installed, Set.of( "cda" ), Set.of(), "auth"::equals, List.of() );
    assertEquals( "keep reporting, problem auth, remove extra, problem sso", summary( plan ) );
  }

  /** CWBA-712: a waiting change that already does what the file wants applies at this start; it isn't a problem. */
  @Test
  void aWaitingChangeThatMatchesTheFileIsKept() throws Exception {
    List<Manifest> installed = List.of( manifest( "reporting", "1.0.0", false ), manifest( "extra", "1.0.0", false ),
      manifest( "other", "1.0.0", false ) );
    WantedState w = wanted( "plugins:\n  reporting: 1.1.x\n  fresh: ^1.0.0\n  wrong: ^2.0.0\nremove-others: true\n" );
    List<Stager.Change> pending = List.of(
      new Stager.Change( "reporting", Action.UPGRADE, "1.1.2", "admin", "t", "s" ),
      new Stager.Change( "fresh", Action.INSTALL, "1.0.0", "admin", "t", "s" ),
      new Stager.Change( "wrong", Action.INSTALL, "1.0.0", "admin", "t", "s" ),
      new Stager.Change( "extra", Action.REMOVE, "1.0.0", "plugins.yaml", "t", "s" ),
      new Stager.Change( "other", Action.UPGRADE, "1.1.0", "admin", "t", "s" ) );
    WantedPlan plan = WantedPlan.compute( w, installed, Set.of(), pending, id -> false, List.of() );
    assertEquals( "keep fresh, keep reporting, problem wrong, keep extra, problem other", summary( plan ) );
    assertEquals( "isn't listed; its staged removal applies at this start", plan.steps().get( 3 ).message() );
    assertEquals( "its staged upgrade to 1.1.2 applies at this start", plan.steps().get( 1 ).message() );
    assertTrue( plan.problems().get( 0 ).message().contains( "has a change waiting" ) );
    assertTrue( plan.problems().get( 1 ).message().contains( "isn't listed, but has a change waiting" ) );
    // ids only (callers that don't know the action): as before, every waiting change is a problem
    assertEquals( "problem extra, problem other", summary( WantedPlan.compute( wanted( "remove-others: true\n" ),
      installed.subList( 1, 3 ), Set.of(), Set.of( "extra", "other" ), id -> false, List.of() ) ) );
  }

  @Test
  void theFileIsCheckedStrictly() throws Exception {
    assertEquals( 0, wanted( "" ).plugins().size() );
    assertFalse( wanted( "" ).removeOthers() );
    for ( String bad : new String[] { "plugin:\n  a: 1.0.0\n", "plugins:\n  Bad_Id: 1.0.0\n",
      "plugins:\n  ab: 1.2\n", "plugins:\n  ab: { version: 1.0.0, keep: true }\n", "plugins:\n  ab: not-a-range\n",
      "catalog: http://example.com/mirror\n", "catalog: 5\n", "catalog: https://u:p@example.com/m\n", "remove-others: yes please\n", "plugins: [a, b]\n",
      "plugins:\n  ab: 1.0.0\n  ab: 2.0.0\n", "a: &a [*a]\n", "- just\n- a list\n" } ) {
      assertThrows( WantedState.Invalid.class, () -> wanted( bad ), bad );
    }
    WantedState ok = wanted( "catalog: offline\npackages: /opt/helix/packages\nplugins:\n  ab: '1.2'\n  cd: 1.x\n"
      + "  ef:\nremove-others: true\n" );
    assertEquals( Path.of( "/opt/helix/packages" ), ok.packages().orElseThrow() );
    assertTrue( ok.plugins().get( "ab" ).version().contains( "1.2.0" ) );
    assertTrue( ok.plugins().get( "cd" ).version().contains( "1.9.0" ) );
    assertFalse( ok.plugins().get( "cd" ).version().contains( "2.0.0" ) );
    assertTrue( ok.plugins().get( "ef" ).version().contains( "9.9.9" ) );
    assertTrue( ok.removeOthers() );
    assertTrue( ok.mirror().isEmpty() );
    // CWBA-568: a mirror of the plugin catalog, by the portal address rule (https, http only to this computer)
    assertEquals( URI.create( "https://mirror.example/helix" ), wanted( "catalog: https://mirror.example/helix/\n" )
      .mirror().orElseThrow() );
    assertEquals( URI.create( "http://localhost:8099/m" ), wanted( "catalog: http://localhost:8099/m\n" ).mirror()
      .orElseThrow() );
  }
}
