/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pentaho.helix.plugins.stage.StageFixture.CLOCK;
import static org.pentaho.helix.plugins.stage.StageFixture.server;
import static org.pentaho.helix.plugins.stage.StageFixture.stage;
import static org.pentaho.helix.plugins.stage.StageFixture.tree;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pentaho.helix.plugins.stage.Applier.Outcome;

/**
 * Crash points: a process that stops after any step of an apply (in this JVM, by an Error the applier doesn't catch,
 * and in a second JVM killed for real) leaves a state the next start finishes, ending exactly where an apply without
 * a crash ends. And the lock: two processes never apply the same change twice.
 */
class CrashTest {

  @TempDir
  Path dir;

  /** Stops the applier like a kill: not an Exception, so nothing is undone and the journal stays. */
  static final class Crash extends Error {
    Crash() {
      super( "simulated crash" );
    }
  }

  enum Scenario { INSTALL, UPGRADE, ROLLBACK, REMOVE, REMOVE_DATA }

  /** Prepares a system folder with {@code scenario} staged. */
  static void prepare( Path dir, Path system, Scenario scenario ) throws Exception {
    Layout layout = Layout.server( system );
    Path pkgs = dir.resolve( "pkgs" );
    Files.createDirectories( pkgs );
    if ( scenario == Scenario.INSTALL ) {
      stage( layout, pkgs, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
      return;
    }
    stage( layout, pkgs, server( "demo", "1.0.0" ), "demo", "1.0.0", Action.INSTALL );
    new Applier( layout, CLOCK ).applyAll();
    Files.writeString( system.resolve( "demo/settings.xml" ), "<settings>mine</settings>" );
    Files.createDirectories( system.resolve( "demo/uploads" ) );
    Files.writeString( system.resolve( "demo/uploads/a.csv" ), "a,b" );
    Files.createDirectories( system.resolve( "demo-secrets" ) );
    Files.writeString( system.resolve( "demo-secrets/key" ), "s" );
    switch ( scenario ) {
      case UPGRADE -> stage( layout, pkgs, server( "demo", "1.1.0" ), "demo", "1.1.0", Action.UPGRADE );
      case ROLLBACK -> {
        stage( layout, pkgs, server( "demo", "1.1.0" ), "demo", "1.1.0", Action.UPGRADE );
        new Applier( layout, CLOCK ).applyAll();
        new Stager( layout, CLOCK ).stageRollback( "demo", "admin" );
      }
      case REMOVE -> new Stager( layout, CLOCK ).stageRemove( "demo", false, "admin" );
      case REMOVE_DATA -> new Stager( layout, CLOCK ).stageRemove( "demo", true, "admin" );
      default -> throw new IllegalStateException();
    }
  }

  /** The end state without any crash, and the number of steps the plan has. */
  record Expected( Map<String, String> tree, int steps, JsonNode plugins, List<String> applyEvents ) { }

  Expected expected( Scenario scenario ) throws Exception {
    Path system = dir.resolve( "expected-" + scenario );
    Files.createDirectories( system );
    prepare( dir, system, scenario );
    int[] steps = { 0 };
    List<Applier.Result> r = new Applier( Layout.server( system ), CLOCK ).afterStep( ( id, done, journaled ) -> steps[ 0 ] = done )
      .applyAll();
    assertEquals( Outcome.APPLIED, r.get( 0 ).outcome() );
    return new Expected( tree( system ), steps[ 0 ], new StateFile( Layout.server( system ).state() ).read()
      .path( "plugins" ), applyEvents( system ) );
  }

  @ParameterizedTest
  @EnumSource( Scenario.class )
  void aCrashAfterAnyStepIsFinishedAtTheNextStart( Scenario scenario ) throws Exception {
    Expected want = expected( scenario );
    assertTrue( want.steps() >= 3 );
    // k steps done; the crash comes just before or just after the journal records step k
    for ( int k = 0; k < want.steps(); k++ ) {
     for ( boolean journaled : new boolean[] { false, true } ) {
      if ( k == 0 && !journaled ) {
        continue;
      }
      Path system = dir.resolve( scenario + "-crash-after-" + k + ( journaled ? "-journaled" : "" ) );
      Files.createDirectories( system );
      prepare( dir, system, scenario );
      final int stopAt = k;
      final boolean stopJournaled = journaled;
      Applier crashing = new Applier( Layout.server( system ), CLOCK ).afterStep( ( id, done, j ) -> {
        if ( done == stopAt && j == stopJournaled ) {
          throw new Crash();
        }
      } );
      if ( k > 0 ) {
        assertThrows( Crash.class, crashing::applyAll );
      }
      List<Applier.Result> r = new Applier( Layout.server( system ), CLOCK ).applyAll();
      assertEquals( 1, r.size(), "after " + k + " steps" );
      assertEquals( Outcome.APPLIED, r.get( 0 ).outcome(), "after " + k + " steps: " + r.get( 0 ).message() );
      assertEquals( want.tree(), tree( system ), "end state after a crash after " + k + " steps" );
      assertEquals( want.plugins(), new StateFile( Layout.server( system ).state() ).read().path( "plugins" ) );
      assertEquals( want.applyEvents(), applyEvents( system ), "recorded once after " + k + " steps" );
     }
    }
  }

  /** The history's apply events, without their times and apply ids. */
  static List<String> applyEvents( Path system ) throws Exception {
    List<String> out = new ArrayList<>();
    for ( JsonNode e : new StateFile( Layout.server( system ).state() ).read().path( "history" ) ) {
      if ( e.path( "action" ).asText().startsWith( "apply-" ) ) {
        out.add( e.path( "action" ).asText() + " " + e.path( "id" ).asText() + " " + e.path( "version" ).asText() );
      }
    }
    return out;
  }

  // ---- real processes ----

  static Process child( String... args ) throws Exception {
    List<String> cmd = new ArrayList<>();
    cmd.add( ProcessHandle.current().info().command().orElse( "java" ) );
    cmd.add( "-cp" );
    cmd.add( System.getProperty( "java.class.path" ) );
    cmd.add( StageChild.class.getName() );
    cmd.addAll( List.of( args ) );
    return new ProcessBuilder( cmd ).redirectErrorStream( true ).redirectOutput( ProcessBuilder.Redirect.DISCARD )
      .start();
  }

  static void waitFor( Path marker ) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos( 60 );
    while ( !Files.exists( marker ) ) {
      if ( System.nanoTime() > deadline ) {
        throw new AssertionError( "the child process did not get to " + marker.getFileName() );
      }
      Thread.sleep( 20 );
    }
  }

  @ParameterizedTest
  @ValueSource( ints = { 1, 3, 5, 7 } )
  void aProcessKilledDuringAnUpgradeIsFinishedAtTheNextStart( int step ) throws Exception {
    Expected want = expected( Scenario.UPGRADE );
    Path system = dir.resolve( "killed-" + step );
    Files.createDirectories( system );
    prepare( dir, system, Scenario.UPGRADE );
    Path marker = dir.resolve( "marker-" + step );
    Process p = child( "hang-after", system.toString(), Integer.toString( Math.min( step, want.steps() - 1 ) ),
      marker.toString() );
    try {
      waitFor( marker );
    } finally {
      p.destroyForcibly().waitFor( 30, TimeUnit.SECONDS );
    }
    List<Applier.Result> r = new Applier( Layout.server( system ), CLOCK ).applyAll();
    assertEquals( Outcome.APPLIED, r.get( 0 ).outcome(), String.valueOf( r ) );
    assertEquals( want.tree(), tree( system ) );
  }

  @Test
  void aSecondProcessWaitsForTheLock() throws Exception {
    Path system = dir.resolve( "locked" );
    Files.createDirectories( system );
    prepare( dir, system, Scenario.UPGRADE );
    Path marker = dir.resolve( "holding" );
    Process p = child( "hold-lock", system.toString(), marker.toString() );
    try {
      waitFor( marker );
      Applier waiting = new Applier( Layout.server( system ), CLOCK ).lockWait( Duration.ofMillis( 300 ) );
      assertThrows( PluginLock.Busy.class, waiting::applyAll );
      assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ), "nothing applied meanwhile" );
    } finally {
      p.destroyForcibly().waitFor( 30, TimeUnit.SECONDS );
    }
    // the operating system released the dead process's lock
    List<Applier.Result> r = new Applier( Layout.server( system ), CLOCK ).lockWait( Duration.ofSeconds( 10 ) )
      .applyAll();
    assertEquals( Outcome.APPLIED, r.get( 0 ).outcome() );
  }

  @Test
  void twoProcessesStartingAtOnceApplyOnce() throws Exception {
    Path system = dir.resolve( "race" );
    Files.createDirectories( system );
    prepare( dir, system, Scenario.UPGRADE );
    Path go = dir.resolve( "go" );
    Process a = child( "apply-on", system.toString(), go.toString() );
    Process b = child( "apply-on", system.toString(), go.toString() );
    Thread.sleep( 500 );
    Files.writeString( go, "go" );
    assertTrue( a.waitFor( 60, TimeUnit.SECONDS ) && b.waitFor( 60, TimeUnit.SECONDS ) );
    assertEquals( 0, a.exitValue() );
    assertEquals( 0, b.exitValue() );
    assertEquals( "1.1.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    long upgrades = 0;
    for ( JsonNode e : new StateFile( Layout.server( system ).state() ).read().path( "history" ) ) {
      upgrades += e.path( "action" ).asText().equals( "apply-upgrade" ) ? 1 : 0;
    }
    assertEquals( 1, upgrades );
  }

  @Test
  void threadsOfOneProcessTakeTurns() throws Exception {
    Path system = dir.resolve( "threads" );
    Files.createDirectories( system );
    prepare( dir, system, Scenario.UPGRADE );
    List<Throwable> errors = new ArrayList<>();
    List<Applier.Result> all = new ArrayList<>();
    AtomicBoolean start = new AtomicBoolean();
    Consumer<Void> run = v -> {
      while ( !start.get() ) {
        Thread.onSpinWait();
      }
      try {
        List<Applier.Result> r = new Applier( Layout.server( system ), CLOCK ).applyAll();
        synchronized ( all ) {
          all.addAll( r );
        }
      } catch ( Throwable t ) {
        synchronized ( errors ) {
          errors.add( t );
        }
      }
    };
    List<Thread> threads = new ArrayList<>();
    for ( int i = 0; i < 4; i++ ) {
      Thread t = new Thread( () -> run.accept( null ) );
      t.start();
      threads.add( t );
    }
    start.set( true );
    for ( Thread t : threads ) {
      t.join( 60_000 );
    }
    assertEquals( List.of(), errors );
    assertEquals( 1, all.size() );
    assertEquals( "1.1.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
  }
}
