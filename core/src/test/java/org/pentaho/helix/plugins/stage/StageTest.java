/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pentaho.helix.plugins.stage.StageFixture.CLOCK;
import static org.pentaho.helix.plugins.stage.StageFixture.pdi;
import static org.pentaho.helix.plugins.stage.StageFixture.server;
import static org.pentaho.helix.plugins.stage.StageFixture.stage;
import static org.pentaho.helix.plugins.stage.StageFixture.tree;
import static org.pentaho.helix.plugins.stage.StageFixture.withRepositoryData;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.pkg.TestPackages;
import org.pentaho.helix.plugins.stage.Applier.Outcome;

class StageTest {

  @TempDir
  Path dir;

  Path system;
  Layout layout;

  @BeforeEach
  void folders() throws Exception {
    system = dir.resolve( "system" );
    Files.createDirectories( system );
    layout = Layout.server( system );
  }

  List<Applier.Result> apply() throws Exception {
    return new Applier( layout, CLOCK ).applyAll();
  }

  Reason refusal( ThrowingRunnable r ) {
    PackageRefusedException e = assertThrows( PackageRefusedException.class, r::run );
    return e.refusals().get( 0 ).reason();
  }

  interface ThrowingRunnable {
    void run() throws Exception;
  }

  JsonNode state() throws Exception {
    return new StateFile( layout.state() ).read();
  }

  @Test
  void nothingStagedTouchesNothing() throws Exception {
    Path plugins = dir.resolve( "plugins" );
    Files.createDirectories( plugins );
    assertTrue( new Applier( Layout.pdi( plugins ), CLOCK ).applyAll().isEmpty() );
    assertTrue( apply().isEmpty() );
    assertFalse( Files.exists( plugins.resolve( Layout.ROOT ) ) );
    assertFalse( Files.exists( system.resolve( Layout.ROOT ) ) );
  }

  @Test
  void installAppliesAtTheNextStartOnly() throws Exception {
    Stager.Staged s = stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    assertEquals( "1.0.0", s.version() );
    assertFalse( Files.exists( system.resolve( "demo" ) ), "nothing live changes when staging" );
    assertTrue( Files.exists( layout.action( "demo" ) ) );
    assertEquals( 1, new Stager( layout, CLOCK ).pending().size() );

    List<Applier.Result> r = apply();
    assertEquals( List.of( new Applier.Result( "demo", Action.INSTALL, Outcome.APPLIED, "1.0.0", null ) ), r );
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    assertFalse( Files.exists( layout.action( "demo" ) ) );
    assertFalse( Files.exists( layout.pending( "demo" ) ) );
    assertFalse( Files.exists( layout.journal() ) );
    assertEquals( "1.0.0", new Stager( layout, CLOCK ).installed( "demo" ).orElseThrow().version().toString() );
    assertEquals( "1.0.0", state().path( "plugins" ).path( "demo" ).path( "version" ).asText() );
    assertEquals( "admin", state().path( "plugins" ).path( "demo" ).path( "installedBy" ).asText() );
    assertTrue( apply().isEmpty(), "applied once" );
  }

  @Test
  void oneChangeCanApplyWhileTheServerRuns() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    stage( layout, dir, server( "other", "1.0.0" ), "other", "1.0.0", Action.INSTALL );
    Applier applier = new Applier( layout, CLOCK );
    assertTrue( applier.apply( "none" ).isEmpty(), "nothing staged for it" );

    assertEquals( new Applier.Result( "demo", Action.INSTALL, Outcome.APPLIED, "1.0.0", null ),
      applier.apply( "demo" ).orElseThrow() );
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    assertFalse( Files.exists( layout.action( "demo" ) ) );
    assertFalse( Files.exists( layout.journal() ) );
    assertEquals( "1.0.0", state().path( "plugins" ).path( "demo" ).path( "version" ).asText() );
    assertTrue( applier.apply( "demo" ).isEmpty(), "applied once" );

    assertFalse( Files.exists( system.resolve( "other" ) ), "the other change still waits for the start" );
    assertTrue( Files.exists( layout.action( "other" ) ) );
    assertEquals( List.of( new Applier.Result( "other", Action.INSTALL, Outcome.APPLIED, "1.0.0", null ) ), apply() );
  }

  @Test
  void anUnfinishedChangeKeepsEveryChangeForTheStart() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    Files.writeString( layout.journal(), "{\"version\":1,\"applying\":{\"cut\":{}}}" );
    assertTrue( new Applier( layout, CLOCK ).apply( "demo" ).isEmpty() );
    assertFalse( Files.exists( system.resolve( "demo" ) ) );
    assertTrue( Files.exists( layout.action( "demo" ) ) );
  }

  @Test
  void upgradeKeepsThePreviousVersionAndCarriesSettingsAndData() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    apply();
    Files.writeString( system.resolve( "demo/settings.xml" ), "<settings>mine</settings>" );
    Files.createDirectories( system.resolve( "demo/uploads" ) );
    Files.writeString( system.resolve( "demo/uploads/a.csv" ), "a,b" );

    stage( layout, dir, server( "demo", "1.1.0" ), "demo", "1.1.0", Action.UPGRADE );
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    apply();

    assertEquals( "1.1.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    assertEquals( "<settings>mine</settings>", Files.readString( system.resolve( "demo/settings.xml" ) ) );
    assertEquals( "a,b", Files.readString( system.resolve( "demo/uploads/a.csv" ) ) );
    assertEquals( "1.0.0", Files.readString( layout.previous( "demo" ).resolve( "version.txt" ) ) );
    assertTrue( Files.exists( layout.previousManifest( "demo" ) ) );
    assertEquals( "1.1.0", state().path( "plugins" ).path( "demo" ).path( "version" ).asText() );
  }

  @Test
  void stagingRefusals() throws Exception {
    assertEquals( Reason.MISSING_PLUGIN, refusal( () -> stage( layout, dir, server( "demo", "1.0.0" ), "demo",
      "1.0.0", Action.UPGRADE ) ) );
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    assertEquals( Reason.CLASH, refusal( () -> stage( layout, dir, server( "demo", "1.0.1" ), "demo", "1.0.1",
      Action.INSTALL ) ), "a change is already waiting" );
    apply();
    assertEquals( Reason.CLASH, refusal( () -> stage( layout, dir, server( "demo", "1.1.0" ), "demo", "1.1.0",
      Action.INSTALL ) ) );
    assertEquals( Reason.CLASH, refusal( () -> stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0",
      Action.UPGRADE ) ) );
    assertEquals( Reason.CLASH, refusal( () -> stage( layout, dir, server( "demo", "0.9.0" ), "demo", "0.9.0",
      Action.UPGRADE ) ), "older, and not the kept previous version" );
    assertEquals( Reason.BAD_MANIFEST, refusal( () -> stage( layout, dir, pdi( "pd", "pd-folder", "1.0.0" ), "pd",
      "1.0.0", Action.INSTALL ) ), "a PDI-only package on a server" );
    TestPackages library = new TestPackages();
    library.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"lib\",\"name\":\"Lib\",\"version\":\"1.0.0\","
      + "\"vendor\":\"Test\",\"kind\":\"library\",\"license\":\"none\",\"requires\":{\"helix\":\"*\"}}" );
    library.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> stage( layout, dir, library, "lib", "1.0.0", Action.INSTALL ) );
    assertEquals( Reason.BAD_MANIFEST, e.refusals().get( 0 ).reason() );
    String why = e.refusals().get( 0 ).message();
    assertTrue( why.contains( "a library: the plugins that use it carry their own copy" ), why );
    assertEquals( Reason.MISSING_PLUGIN, refusal( () -> new Stager( layout, CLOCK ).stageRollback( "demo", "a" ) ) );
    assertEquals( Reason.MISSING_PLUGIN, refusal( () -> new Stager( layout, CLOCK ).stageRemove( "nope", false,
      "a" ) ) );
  }

  @Test
  void anUpgradeNeverGoesBackNotEvenToTheKeptVersion() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    apply();
    stage( layout, dir, server( "demo", "1.1.0" ), "demo", "1.1.0", Action.UPGRADE );
    apply();
    assertEquals( "1.0.0", Files.readString( layout.previous( "demo" ).resolve( "version.txt" ) ),
      "1.0.0 is the kept version" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> stage( layout, dir,
      server( "demo", "1.0.0" ), "demo", "1.0.0", Action.UPGRADE ) );
    assertEquals( Reason.CLASH, e.refusals().get( 0 ).reason() );
    assertTrue( e.getMessage().contains( "roll back instead" ), e.getMessage() );
    assertFalse( Files.exists( layout.action( "demo" ) ) );
    assertEquals( "1.1.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    // going back is a roll back
    new Stager( layout, CLOCK ).stageRollback( "demo", "admin" );
    apply();
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
  }

  @Test
  void anUpgradeIsRefusedWhenTheInstalledManifestCantBeRead() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    apply();
    Files.writeString( layout.installedManifest( "demo" ), "{ broken" );
    assertEquals( Reason.BAD_MANIFEST, refusal( () -> stage( layout, dir, server( "demo", "2.0.0" ), "demo", "2.0.0",
      Action.UPGRADE ) ) );
    assertFalse( Files.exists( layout.action( "demo" ) ) );
    // a plugin the manager did not install (no manifest at all) can still be upgraded
    Files.createDirectories( system.resolve( "builtin" ) );
    stage( layout, dir, server( "builtin", "1.0.0" ), "builtin", "1.0.0", Action.UPGRADE );
  }

  @Test
  void rollbackSwapsWithTheKeptVersionAndBackAgain() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    apply();
    Files.writeString( system.resolve( "demo/settings.xml" ), "<settings>for 1.0</settings>" );
    stage( layout, dir, server( "demo", "2.0.0" ), "demo", "2.0.0", Action.UPGRADE );
    apply();
    Files.writeString( system.resolve( "demo/settings.xml" ), "<settings>for 2.0</settings>" );

    new Stager( layout, CLOCK ).stageRollback( "demo", "admin" );
    assertEquals( List.of( new Applier.Result( "demo", Action.ROLLBACK, Outcome.APPLIED, "1.0.0", null ) ), apply() );
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    assertEquals( "<settings>for 1.0</settings>", Files.readString( system.resolve( "demo/settings.xml" ) ),
      "the previous version's settings come back with it" );
    assertEquals( "2.0.0", Files.readString( layout.previous( "demo" ).resolve( "version.txt" ) ) );
    assertEquals( "1.0.0", state().path( "plugins" ).path( "demo" ).path( "version" ).asText() );
    assertEquals( 64, state().path( "plugins" ).path( "demo" ).path( "sha256" ).asText().length() );

    new Stager( layout, CLOCK ).stageRollback( "demo", "admin" );
    apply();
    assertEquals( "2.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    assertEquals( "<settings>for 2.0</settings>", Files.readString( system.resolve( "demo/settings.xml" ) ) );
  }

  @Test
  void removeKeepsDataUnlessAskedAndCanBeRolledBack() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    apply();
    Files.createDirectories( system.resolve( "demo/uploads" ) );
    Files.writeString( system.resolve( "demo/uploads/a.csv" ), "a,b" );
    Files.createDirectories( system.resolve( "demo-secrets" ) );
    Files.writeString( system.resolve( "demo-secrets/key" ), "s" );

    new Stager( layout, CLOCK ).stageRemove( "demo", false, "admin" );
    apply();
    assertFalse( Files.exists( system.resolve( "demo" ) ) );
    assertTrue( Files.exists( system.resolve( "demo-secrets/key" ) ) );
    assertTrue( state().path( "plugins" ).path( "demo" ).isMissingNode() );

    // installing again finds the data
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    apply();
    assertEquals( "a,b", Files.readString( system.resolve( "demo/uploads/a.csv" ) ) );

    new Stager( layout, CLOCK ).stageRemove( "demo", true, "admin" );
    apply();
    assertFalse( Files.exists( system.resolve( "demo-secrets" ) ) );
    assertFalse( Files.exists( layout.previous( "demo" ).resolve( "uploads" ) ) );
    assertTrue( Files.exists( layout.previous( "demo" ).resolve( "version.txt" ) ), "code is kept for a roll back" );

    new Stager( layout, CLOCK ).stageRollback( "demo", "admin" );
    apply();
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
  }

  @Test
  void repositoryDataIsLeftForTheServerToDelete() throws Exception {
    stage( layout, dir, withRepositoryData( "cloud", "1.0.0" ), "cloud", "1.0.0", Action.INSTALL );
    apply();
    java.time.Duration wait = java.time.Duration.ofSeconds( 1 );

    // without "Remove data too": nothing to delete
    new Stager( layout, CLOCK ).stageRemove( "cloud", false, "admin" );
    apply();
    assertEquals( List.of(), RepositoryCleanup.pending( layout, wait ) );

    stage( layout, dir, withRepositoryData( "cloud", "1.0.0" ), "cloud", "1.0.0", Action.INSTALL );
    apply();
    new Stager( layout, CLOCK ).stageRemove( "cloud", true, "admin" );
    apply();
    List<RepositoryCleanup.Entry> todo = RepositoryCleanup.pending( layout, wait );
    assertEquals( 1, todo.size() );
    assertEquals( "cloud", todo.get( 0 ).plugin() );
    assertEquals( "/etc/cloud/connections.json", todo.get( 0 ).repositoryPath() );
    // asked again (a second start before the server got to it): still one
    assertEquals( todo, RepositoryCleanup.pending( layout, wait ) );

    RepositoryCleanup.done( layout, todo.get( 0 ), wait );
    assertEquals( List.of(), RepositoryCleanup.pending( layout, wait ) );
    assertFalse( Files.exists( layout.repositoryCleanup() ) );
  }

  @Test
  void anInstallAgainCancelsTheRepositoryCleanup() throws Exception {
    stage( layout, dir, withRepositoryData( "cloud", "1.0.0" ), "cloud", "1.0.0", Action.INSTALL );
    apply();
    new Stager( layout, CLOCK ).stageRemove( "cloud", true, "admin" );
    apply();
    stage( layout, dir, withRepositoryData( "cloud", "1.0.0" ), "cloud", "1.0.0", Action.INSTALL );
    apply();
    assertEquals( List.of(), RepositoryCleanup.pending( layout, java.time.Duration.ofSeconds( 1 ) ) );
    assertFalse( Files.exists( layout.repositoryCleanup() ) );
  }

  @Test
  void aPdiInstallationHasNoRepository() throws Exception {
    Path plugins = dir.resolve( "plugins" );
    Files.createDirectories( plugins );
    Layout pdi = Layout.pdi( plugins );
    TestPackages p = withRepositoryData( "cloud", "1.0.0" );
    p.text( "helix-plugin.json", new String( p.files.get( "helix-plugin.json" ), java.nio.charset.StandardCharsets.UTF_8 )
      .replace( "\"kind\":\"server\"", "\"kind\":\"pdi\"" ).replace( "\"helix\":\">=1.0.0 <2.0.0\"", "\"kettle\":[\"10.1\"]" ) );
    p.files.remove( "server/plugin.xml" );
    p.files.remove( "server/version.txt" );
    p.text( "pdi/cloud.jar", "jar" );
    Files.createDirectories( dir.resolve( "pdi-pkgs" ) );
    stage( pdi, dir.resolve( "pdi-pkgs" ), p, "cloud", "1.0.0", Action.INSTALL );
    new Applier( pdi, CLOCK ).applyAll();
    new Stager( pdi, CLOCK ).stageRemove( "cloud", true, "admin" );
    new Applier( pdi, CLOCK ).applyAll();
    assertFalse( Files.exists( pdi.repositoryCleanup() ) );
  }

  @Test
  void repositoryPathsStayBelowEtc() {
    assertTrue( RepositoryCleanup.valid( "etc/datasets/secure/vfs-connections.json" ) );
    for ( String bad : new String[] { "home/admin", "etc", "etc/", "etc/../home", "etc/./x", "etc//x", "/etc/x", "etc\\x", null } ) {
      assertFalse( RepositoryCleanup.valid( bad ), bad );
    }
  }

  @Test
  void removeIsRefusedWhileAnotherPluginNeedsIt() throws Exception {
    stage( layout, dir, server( "base", "1.0.0" ), "base", "1.0.0", Action.INSTALL );
    var user = new org.pentaho.helix.plugins.pkg.TestPackages();
    user.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"user\",\"name\":\"user\",\"version\":\"1.0.0\","
      + "\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\",\"requires\":{\"helix\":\"*\","
      + "\"plugins\":[{\"id\":\"base\",\"version\":\"^1.0.0\"}]}}" );
    user.text( "server/plugin.xml", "<plugin/>" );
    user.text( "sbom.json", "{}" );
    stage( layout, dir, user, "user", "1.0.0", Action.INSTALL );
    apply();
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> new Stager( layout, CLOCK ).stageRemove( "base", false, "admin" ) );
    assertTrue( e.getMessage().contains( "user needs it" ), e.getMessage() );
  }

  @Test
  void cancelDropsAWaitingChange() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    assertTrue( new Stager( layout, CLOCK ).cancel( "demo", "admin" ) );
    assertFalse( new Stager( layout, CLOCK ).cancel( "demo", "admin" ) );
    assertTrue( apply().isEmpty() );
    assertFalse( Files.exists( system.resolve( "demo" ) ) );
    assertEquals( "cancel", state().path( "history" ).get( 1 ).path( "action" ).asText() );
  }

  @Test
  void pdiFolderUsesTheManifestsFolderNameAndHidesFromKettle() throws Exception {
    Path plugins = dir.resolve( "plugins" );
    Files.createDirectories( plugins );
    Layout pdiLayout = Layout.pdi( plugins );
    stage( pdiLayout, dir, pdi( "cdc", "cdc-plugin", "1.0.0" ), "cdc", "1.0.0", Action.INSTALL );
    assertTrue( Files.exists( plugins.resolve( Layout.ROOT ).resolve( Layout.KETTLE_IGNORE ) ) );
    new Applier( pdiLayout, CLOCK ).applyAll();
    assertEquals( "jar 1.0.0", Files.readString( plugins.resolve( "cdc-plugin/cdc-plugin.jar" ) ) );
    stage( pdiLayout, dir, pdi( "cdc", "cdc-plugin", "1.1.0" ), "cdc", "1.1.0", Action.UPGRADE );
    new Applier( pdiLayout, CLOCK ).applyAll();
    assertEquals( "1.1.0", Files.readString( plugins.resolve( "cdc-plugin/version.txt" ) ) );
    assertEquals( "1.0.0", Files.readString( pdiLayout.previous( "cdc" ).resolve( "version.txt" ) ) );
    assertEquals( Reason.BAD_MANIFEST, refusal( () -> stage( pdiLayout, dir, server( "demo", "1.0.0" ), "demo",
      "1.0.0", Action.INSTALL ) ), "a server-only package in PDI" );
  }

  @Test
  void aFailedChangeIsUndoneAndKeptWhileTheOthersApply() throws Exception {
    stage( layout, dir, server( "aaa", "1.0.0" ), "aaa", "1.0.0", Action.INSTALL );
    stage( layout, dir, server( "bbb", "1.0.0" ), "bbb", "1.0.0", Action.INSTALL );
    // someone copies a folder in by hand after staging: the install finds it in the way
    Files.createDirectories( system.resolve( "aaa" ) );
    Files.writeString( system.resolve( "aaa/by-hand.txt" ), "x" );
    List<Applier.Result> r = apply();
    assertEquals( Outcome.APPLIED, r.stream().filter( x -> x.id().equals( "bbb" ) ).findFirst().orElseThrow()
      .outcome() );
    Applier.Result a = r.stream().filter( x -> x.id().equals( "aaa" ) ).findFirst().orElseThrow();
    assertEquals( Outcome.FAILED, a.outcome() );
    assertTrue( a.message().contains( "in the way" ), a.message() );
    assertEquals( "x", Files.readString( system.resolve( "aaa/by-hand.txt" ) ), "the folder in the way is untouched" );
    assertFalse( Files.exists( layout.action( "aaa" ) ) );
    assertEquals( 1, Files.list( layout.failed() ).count() );
    assertTrue( apply().isEmpty(), "a failed change is not tried again at every start" );
    boolean recorded = false;
    for ( JsonNode e : state().path( "history" ) ) {
      recorded |= e.path( "action" ).asText().equals( "apply-failed" ) && e.path( "id" ).asText().equals( "aaa" );
    }
    assertTrue( recorded );
  }

  @Test
  void aFailedApplyLeavesNoJournalSoNothingLooksCutOff() throws Exception {
    // CWDI-416: a failure used to leave journal.json with nothing in it
    stage( layout, dir, server( "aaa", "1.0.0" ), "aaa", "1.0.0", Action.INSTALL );
    Files.createDirectories( system.resolve( "aaa" ) );
    Files.writeString( system.resolve( "aaa/by-hand.txt" ), "x" );
    assertEquals( Outcome.FAILED, apply().get( 0 ).outcome() );
    assertFalse( Files.exists( layout.journal() ) );
    assertFalse( Applier.unfinished( layout ) );
    assertFalse( new Applier( layout, CLOCK ).hasWork(), "a start after a failure doesn't take the lock" );
  }

  @Test
  void anEmptyJournalFromAnOlderVersionIsNotAnApplyCutOffAndIsCleanedUp() throws Exception {
    Fs.writeJson( layout.journal(), Fs.JSON.createObjectNode().put( "version", 1 ).set( "applying",
      Fs.JSON.createObjectNode() ) );
    assertFalse( Applier.unfinished( layout ) );
    assertFalse( new Applier( layout, CLOCK ).hasWork() );
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    assertEquals( Outcome.APPLIED, apply().get( 0 ).outcome() );
    assertFalse( Files.exists( layout.journal() ) );
  }

  @Test
  void aJournalThatNamesAPluginIsAnApplyCutOff() throws Exception {
    Fs.writeJson( layout.journal(), Fs.JSON.createObjectNode().put( "version", 1 ).set( "applying",
      Fs.JSON.createObjectNode().set( "demo", Fs.JSON.createObjectNode() ) ) );
    assertTrue( Applier.unfinished( layout ) );
    assertTrue( new Applier( layout, CLOCK ).hasWork() );
    Files.writeString( layout.journal(), "{ not json" );
    assertTrue( Applier.unfinished( layout ), "unreadable: applyAll reports it" );
  }

  @Test
  void anUnreadableActionFileFailsOnlyThatPlugin() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    Files.writeString( layout.action( "demo" ), "{ not json" );
    List<Applier.Result> r = apply();
    assertEquals( Outcome.FAILED, r.get( 0 ).outcome() );
    assertFalse( Files.exists( system.resolve( "demo" ) ) );
  }

  @Test
  void leftoversFromAStagingCutOffAreCleanedUp() throws Exception {
    stage( layout, dir, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    Files.createDirectories( layout.pending().resolve( ".stage-x-123" ) );
    apply();
    assertFalse( Files.exists( layout.pending().resolve( ".stage-x-123" ) ) );
  }
}
