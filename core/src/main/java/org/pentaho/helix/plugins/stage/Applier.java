/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;

/**
 * Applies staged changes; run once at start-up, before plugins are loaded (docs/staging.md).
 *
 * <p>Each change becomes a short plan of steps (delete, rename, copy settings, write the manifest, record), written
 * to {@code journal.json} before the first step; after each step the journal records how far it got. Every step can
 * be run again safely, so a start after a crash (the process killed at any point) finishes the change from where it
 * stopped. A step that fails puts back what the earlier renames moved, keeps the change under {@code failed/}, and
 * records the failure; the other changes are still applied.
 *
 * <p>With nothing staged it touches nothing, not even the {@code .plugin-manager} folder. Two processes starting at
 * once take turns through the {@link PluginLock}; the second finds nothing left to do.
 */
public final class Applier {

  /** How one change ended. */
  public enum Outcome { APPLIED, FAILED }

  /** One applied (or failed) change. {@code message} says why it failed. */
  public record Result( String id, Action action, Outcome outcome, String version, String message ) { }

  private final Layout layout;
  private final Clock clock;
  private Duration lockWait = Duration.ofMinutes( 2 );
  private StepHook afterStep = ( id, done, journaled ) -> { };

  /** For tests: called after each step, before and after the journal records it. */
  interface StepHook {
    void after( String id, int done, boolean journaled );
  }

  public Applier( Layout layout, Clock clock ) {
    this.layout = layout;
    this.clock = clock;
  }

  /** How long to wait for another process that holds the {@link PluginLock} (default 2 minutes). */
  public Applier lockWait( Duration wait ) {
    this.lockWait = wait;
    return this;
  }

  /** For tests: called after each step with the plugin id and the number of steps done. */
  Applier afterStep( StepHook hook ) {
    this.afterStep = hook;
    return this;
  }

  /** True when there is something to apply or to finish. Reads only; safe to call without the lock. */
  public boolean hasWork() throws IOException {
    return unfinished( layout ) || !actionFiles().isEmpty();
  }

  /**
   * True when an apply was cut off (a crash) and the next start or apply finishes it: the journal names a plugin.
   * A journal with nothing in it (left by an older version after a failed apply, CWDI-416) is not one.
   */
  public static boolean unfinished( Layout layout ) throws IOException {
    if ( !Fs.exists( layout.journal() ) ) {
      return false;
    }
    try {
      JsonNode j = Fs.JSON.readTree( layout.journal().toFile() );
      return !( j instanceof ObjectNode o ) || o.path( "applying" ).size() > 0;
    } catch ( IOException e ) {
      return true; // unreadable: applyAll reports it
    }
  }

  /**
   * Finishes any change a crash cut off, then applies every staged change.
   *
   * @throws PluginLock.Busy when another process held the lock for longer than the wait
   */
  public List<Result> applyAll() throws IOException {
    List<Result> results = new ArrayList<>();
    if ( !hasWork() ) {
      return results;
    }
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      ObjectNode journal = readJournal();
      ObjectNode applying = journal.with( "applying" );
      List<String> unfinished = new ArrayList<>();
      applying.fieldNames().forEachRemaining( unfinished::add );
      for ( String id : unfinished ) {
        results.add( run( id, (ObjectNode) applying.get( id ), journal ) );
      }
      for ( Path actionFile : actionFiles() ) {
        String name = actionFile.getFileName().toString();
        String id = name.substring( 0, name.length() - ".json".length() );
        if ( results.stream().noneMatch( r -> r.id().equals( id ) ) ) {
          results.add( start( id, actionFile, journal ) );
        }
      }
      cleanUp();
    }
    return results;
  }

  /**
   * Applies the one change staged for {@code id} now, while the server runs (CWBA-633: a new connector-only plugin).
   * Nothing is applied, and the change waits for the next start, when nothing is staged for it or when a change cut
   * off earlier is unfinished (only a start finishes those). Other staged changes are left alone.
   *
   * @return the result, or empty when nothing was applied
   * @throws PluginLock.Busy when another process held the lock for longer than the wait
   */
  public Optional<Result> apply( String id ) throws IOException {
    if ( !Fs.exists( layout.action( id ) ) ) {
      return Optional.empty();
    }
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      Path actionFile = layout.action( id );
      if ( !Fs.exists( actionFile ) ) {
        return Optional.empty();
      }
      ObjectNode journal = readJournal();
      if ( journal.path( "applying" ).size() > 0 ) {
        return Optional.empty();
      }
      return Optional.of( start( id, actionFile, journal ) );
    }
  }

  private Result start( String id, Path actionFile, ObjectNode journal ) throws IOException {
    JsonNode action;
    Action kind;
    try {
      action = Fs.JSON.readTree( actionFile.toFile() );
      kind = Action.fromJson( action.path( "action" ).asText() );
      if ( !id.equals( action.path( "id" ).asText() ) ) {
        throw new IOException( "it names the plugin " + action.path( "id" ).asText() );
      }
    } catch ( IOException | IllegalArgumentException e ) {
      String applyId = UUID.randomUUID().toString();
      keepFailed( id, applyId );
      String why = actionFile.getFileName() + " can't be read: " + e.getMessage();
      recordFailure( id, null, null, applyId, why );
      return new Result( id, null, Outcome.FAILED, null, why );
    }
    ObjectNode entry = Fs.JSON.createObjectNode();
    entry.put( "applyId", UUID.randomUUID().toString() );
    entry.set( "change", action );
    entry.put( "done", 0 );
    try {
      entry.set( "plan", plan( id, kind, action ) );
    } catch ( IOException | PackageRefusedException e ) {
      keepFailed( id, entry.path( "applyId" ).asText() );
      recordFailure( id, kind, action, entry.path( "applyId" ).asText(), e.getMessage() );
      return new Result( id, kind, Outcome.FAILED, version( action ), e.getMessage() );
    }
    journal.with( "applying" ).set( id, entry );
    Fs.writeJson( layout.journal(), journal );
    return run( id, entry, journal );
  }

  /** Runs a plan from the first step not yet done. */
  private Result run( String id, ObjectNode entry, ObjectNode journal ) throws IOException {
    JsonNode change = entry.path( "change" );
    Action kind = Action.fromJson( change.path( "action" ).asText() );
    ArrayNode plan = (ArrayNode) entry.path( "plan" );
    String applyId = entry.path( "applyId" ).asText();
    for ( int i = entry.path( "done" ).asInt(); i < plan.size(); i++ ) {
      try {
        execute( id, plan.get( i ), entry );
      } catch ( IOException | RuntimeException e ) {
        undo( plan, i );
        journal.with( "applying" ).remove( id );
        saveJournal( journal );
        keepFailed( id, applyId );
        String why = "step " + ( i + 1 ) + " (" + plan.get( i ).path( "op" ).asText() + ") failed: " + e;
        recordFailure( id, kind, change, applyId, why );
        return new Result( id, kind, Outcome.FAILED, version( change ), why );
      }
      afterStep.after( id, i + 1, false );
      entry.put( "done", i + 1 );
      Fs.writeJson( layout.journal(), journal );
      afterStep.after( id, i + 1, true );
    }
    journal.with( "applying" ).remove( id );
    saveJournal( journal );
    return new Result( id, kind, Outcome.APPLIED, version( change ), null );
  }

  /** Writes the journal back, or deletes it when no plugin is being applied, after a success or a failure alike. */
  private void saveJournal( ObjectNode journal ) throws IOException {
    if ( journal.with( "applying" ).isEmpty() ) {
      Files.deleteIfExists( layout.journal() );
    } else {
      Fs.writeJson( layout.journal(), journal );
    }
  }

  // ---- plans ----

  private ArrayNode plan( String id, Action kind, JsonNode action ) throws IOException, PackageRefusedException {
    ArrayNode plan = Fs.JSON.createArrayNode();
    Path v = layout.previous( id );
    Path vm = layout.previousManifest( id );
    Path im = layout.installedManifest( id );
    Optional<Manifest> installed = Stager.manifest( im );
    switch ( kind ) {
      case INSTALL, UPGRADE -> {
        Manifest m = ManifestReader.read( action.path( "manifest" ) );
        if ( !m.id().equals( id ) ) {
          throw new IOException( "the staged manifest is for " + m.id() );
        }
        Path p = layout.pending( id );
        if ( !Files.isDirectory( p ) ) {
          throw new IOException( "the staged files " + layout.relative( p ) + " are missing" );
        }
        Path oldLive = layout.live( layout.folderName( installed.orElse( m ) ) );
        Path live = layout.live( layout.folderName( m ) );
        // an install expects no folder: one copied in by hand since staging is in the way, and the install fails
        boolean replacing = kind == Action.UPGRADE && Fs.exists( oldLive );
        if ( replacing ) {
          plan.add( step( "delete", v, null ) );
          plan.add( step( "delete", vm, null ) );
          plan.add( step( "move", oldLive, v ) );
          if ( Fs.exists( im ) ) {
            plan.add( step( "move", im, vm ) );
          }
        }
        plan.add( step( "move", p, live ) );
        if ( replacing || Fs.exists( v ) ) {
          ObjectNode carry = step( "carry", v, live );
          ArrayNode paths = carry.putArray( "paths" );
          m.settings().forEach( paths::add );
          m.data().stream().filter( d -> "plugin".equals( d.root() ) ).forEach( d -> paths.add( d.path() ) );
          if ( !paths.isEmpty() ) {
            plan.add( carry );
          }
        }
        plan.add( step( "manifest", null, im ) );
      }
      case ROLLBACK -> {
        if ( !Fs.exists( v ) ) {
          throw new IOException( id + " has no kept previous version" );
        }
        Optional<Manifest> previous = Stager.manifest( vm );
        Path curLive = layout.live( installed.map( layout::folderName ).orElse( id ) );
        Path live = layout.live( previous.map( layout::folderName ).orElse( installed.map( layout::folderName )
          .orElse( id ) ) );
        Path w = layout.work().resolve( id );
        Path wm = layout.work().resolve( id + ".json" );
        boolean hasCurrent = Fs.exists( curLive );
        boolean hasIm = Fs.exists( im );
        plan.add( step( "delete", w, null ) );
        plan.add( step( "delete", wm, null ) );
        if ( hasCurrent ) {
          plan.add( step( "move", curLive, w ) );
        }
        if ( hasIm ) {
          plan.add( step( "move", im, wm ) );
        }
        plan.add( step( "move", v, live ) );
        if ( Fs.exists( vm ) ) {
          plan.add( step( "move", vm, im ) );
        }
        if ( hasCurrent ) {
          plan.add( step( "move", w, v ) );
        }
        if ( hasIm ) {
          plan.add( step( "move", wm, vm ) );
        }
      }
      case REMOVE -> {
        Path live = layout.live( installed.map( layout::folderName ).orElse( id ) );
        if ( !Fs.exists( live ) ) {
          throw new IOException( id + " is not installed" );
        }
        plan.add( step( "delete", v, null ) );
        plan.add( step( "delete", vm, null ) );
        plan.add( step( "move", live, v ) );
        if ( Fs.exists( im ) ) {
          plan.add( step( "move", im, vm ) );
        }
        if ( action.path( "removeData" ).asBoolean( false ) && installed.isPresent() ) {
          for ( Manifest.DataFolder d : installed.get().data() ) {
            switch ( d.root() ) {
              case "plugin" -> plan.add( step( "delete", v.resolve( d.path() ), null ) );
              case "system" -> {
                if ( layout.kind() == Layout.Kind.SERVER ) {
                  plan.add( step( "delete", layout.base().resolve( d.path() ), null ) );
                }
              }
              case "repository" -> {
                // the repository isn't up while this runs: the server deletes it once it is (RepositoryCleanup)
                if ( layout.kind() == Layout.Kind.SERVER ) {
                  ObjectNode s = Fs.JSON.createObjectNode();
                  s.put( "op", "repository-cleanup" );
                  s.put( "path", d.path() );
                  plan.add( s );
                }
              }
              case "kettle-home" -> {
                if ( layout.kettleHome().isPresent() ) {
                  ObjectNode s = Fs.JSON.createObjectNode();
                  s.put( "op", "delete-home" );
                  s.put( "path", d.path() );
                  plan.add( s );
                }
              }
              default -> {
                // a root this version doesn't know: kept
              }
            }
          }
        }
      }
      default -> throw new IllegalStateException( kind.toString() );
    }
    plan.add( step( "record", null, null ) );
    return plan;
  }

  private ObjectNode step( String op, Path from, Path to ) throws IOException {
    ObjectNode s = Fs.JSON.createObjectNode();
    s.put( "op", op );
    if ( from != null ) {
      s.put( op.equals( "delete" ) ? "path" : "from", inside( from ) );
    }
    if ( to != null ) {
      s.put( "to", inside( to ) );
    }
    return s;
  }

  private String inside( Path p ) throws IOException {
    Path n = p.toAbsolutePath().normalize();
    if ( !n.startsWith( layout.base() ) || n.equals( layout.base() ) ) {
      throw new IOException( p + " is outside " + layout.base() );
    }
    return layout.relative( n );
  }

  // ---- steps: each can be run again after a crash ----

  private void execute( String id, JsonNode s, ObjectNode entry ) throws IOException {
    switch ( s.path( "op" ).asText() ) {
      case "delete" -> Fs.deleteTree( layout.resolve( s.path( "path" ).asText() ) );
      case "delete-home" -> {
        Path home = layout.kettleHome().orElseThrow( () -> new IOException( "no Kettle home given" ) );
        Path p = home.resolve( s.path( "path" ).asText() ).normalize();
        if ( !p.startsWith( home ) || p.equals( home ) ) {
          throw new IOException( s.path( "path" ).asText() + " is outside " + home );
        }
        Fs.deleteTree( p );
      }
      case "repository-cleanup" -> RepositoryCleanup.add( layout, id, s.path( "path" ).asText(), clock );
      case "move" -> {
        Path from = layout.resolve( s.path( "from" ).asText() );
        Path to = layout.resolve( s.path( "to" ).asText() );
        if ( Fs.exists( from ) ) {
          if ( Fs.exists( to ) ) {
            throw new IOException( layout.relative( to ) + " is in the way" );
          }
          Fs.move( from, to );
        } else if ( !Fs.exists( to ) ) {
          throw new IOException( layout.relative( from ) + " is missing" );
        } // else: moved before a crash
      }
      case "carry" -> {
        Path from = layout.resolve( s.path( "from" ).asText() );
        Path to = layout.resolve( s.path( "to" ).asText() );
        for ( JsonNode rel : s.path( "paths" ) ) {
          Path src = from.resolve( rel.asText() ).normalize();
          Path dst = to.resolve( rel.asText() ).normalize();
          if ( !src.startsWith( from ) || !dst.startsWith( to ) ) {
            throw new IOException( rel.asText() + " is outside the plugin folder" );
          }
          if ( Fs.exists( src ) ) {
            Fs.deleteTree( dst );
            Fs.copyTree( src, dst );
          }
        }
      }
      case "manifest" -> Fs.writeJson( layout.resolve( s.path( "to" ).asText() ), entry.path( "change" )
        .path( "manifest" ) );
      case "record" -> record( id, entry );
      default -> throw new IOException( "unknown step " + s.path( "op" ).asText() );
    }
  }

  /** Puts back what the renames before step {@code failed} moved, newest first. Deletions stay done. */
  private void undo( ArrayNode plan, int failed ) {
    for ( int j = failed - 1; j >= 0; j-- ) {
      JsonNode s = plan.get( j );
      if ( !"move".equals( s.path( "op" ).asText() ) ) {
        continue;
      }
      try {
        Path from = layout.resolve( s.path( "from" ).asText() );
        Path to = layout.resolve( s.path( "to" ).asText() );
        if ( Fs.exists( to ) && !Fs.exists( from ) ) {
          Fs.move( to, from );
        }
      } catch ( IOException | RuntimeException ignored ) {
        // keep undoing the rest; the failure is recorded by the caller
      }
    }
  }

  private void record( String id, ObjectNode entry ) throws IOException {
    JsonNode c = entry.path( "change" );
    Action kind = Action.fromJson( c.path( "action" ).asText() );
    String applyId = entry.path( "applyId" ).asText();
    String now = Instant.now( clock ).toString();
    Map<String, String> plugin = null;
    String version = version( c );
    if ( kind != Action.REMOVE ) {
      Optional<Manifest> m = Stager.manifest( layout.installedManifest( id ) );
      version = m.map( x -> x.version().toString() ).orElse( version );
      plugin = new LinkedHashMap<>();
      plugin.put( "version", version );
      plugin.put( "folder", m.map( layout::folderName ).orElse( id ) );
      if ( kind != Action.ROLLBACK ) {
        plugin.put( "sha256", c.path( "sha256" ).asText( null ) );
        plugin.put( "source", c.path( "source" ).asText( null ) );
        plugin.put( "signedBy", c.path( "signedBy" ).asText( null ) );
      } else {
        // the version put back keeps what was recorded when it was installed
        JsonNode before = previousEntry( id );
        plugin.put( "sha256", before.path( "sha256" ).asText( null ) );
        plugin.put( "source", before.path( "source" ).asText( null ) );
        plugin.put( "signedBy", before.path( "signedBy" ).asText( null ) );
      }
      plugin.put( "installedBy", c.path( "stagedBy" ).asText( null ) );
      plugin.put( "installedAt", now );
    }
    Map<String, String> event = new LinkedHashMap<>();
    event.put( "at", now );
    event.put( "by", c.path( "stagedBy" ).asText( null ) );
    event.put( "action", "apply-" + kind.json() );
    event.put( "id", id );
    event.put( "version", version );
    event.put( "source", c.path( "source" ).asText( null ) );
    event.put( "sha256", c.path( "sha256" ).asText( null ) );
    event.put( "signedBy", c.path( "signedBy" ).asText( null ) );
    event.put( "applyId", applyId );
    new StateFile( layout.state() ).record( id, plugin, event, applyId );
    Files.deleteIfExists( layout.action( id ) );
  }

  /** The newest history event that installed {@code id} at the version now kept as previous, for a roll back. */
  private JsonNode previousEntry( String id ) throws IOException {
    Optional<Manifest> m = Stager.manifest( layout.installedManifest( id ) );
    if ( m.isEmpty() ) {
      return Fs.JSON.createObjectNode();
    }
    String version = m.get().version().toString();
    JsonNode history = new StateFile( layout.state() ).read().path( "history" );
    JsonNode found = Fs.JSON.createObjectNode();
    for ( JsonNode e : history ) {
      String a = e.path( "action" ).asText();
      if ( id.equals( e.path( "id" ).asText() ) && version.equals( e.path( "version" ).asText() )
        && ( a.equals( "apply-install" ) || a.equals( "apply-upgrade" ) ) ) {
        found = e;
      }
    }
    return found;
  }

  private void recordFailure( String id, Action kind, JsonNode change, String applyId, String why )
    throws IOException {
    Map<String, String> event = new LinkedHashMap<>();
    event.put( "at", Instant.now( clock ).toString() );
    event.put( "by", change == null ? null : change.path( "stagedBy" ).asText( null ) );
    event.put( "action", "apply-failed" );
    event.put( "id", id );
    event.put( "change", kind == null ? null : kind.json() );
    event.put( "version", change == null ? null : version( change ) );
    event.put( "applyId", applyId );
    event.put( "reason", why );
    new StateFile( layout.state() ).append( event );
  }

  /** Moves a failed change's files to {@code failed/<id>-<applyId>/} for an administrator to look at. */
  private void keepFailed( String id, String applyId ) throws IOException {
    Path dest = layout.failed().resolve( id + "-" + applyId );
    Files.createDirectories( dest );
    if ( Fs.exists( layout.action( id ) ) ) {
      Fs.move( layout.action( id ), dest.resolve( id + ".json" ) );
    }
    if ( Fs.exists( layout.pending( id ) ) ) {
      Fs.move( layout.pending( id ), dest.resolve( id ) );
    }
  }

  /** Removes what staging or applying left half made: {@code pending/.stage-*}, and {@code work/}. */
  private void cleanUp() throws IOException {
    if ( Files.isDirectory( layout.pending() ) ) {
      try ( Stream<Path> files = Files.list( layout.pending() ) ) {
        for ( Path p : (Iterable<Path>) files::iterator ) {
          if ( p.getFileName().toString().startsWith( ".stage-" ) ) {
            Fs.deleteTree( p );
          }
        }
      }
    }
    if ( !unfinished( layout ) ) {
      Files.deleteIfExists( layout.journal() ); // an empty one, left by an older version after a failed apply
      Fs.deleteTree( layout.work() );
    }
  }

  private List<Path> actionFiles() throws IOException {
    List<Path> out = new ArrayList<>();
    if ( !Files.isDirectory( layout.pending() ) ) {
      return out;
    }
    try ( Stream<Path> files = Files.list( layout.pending() ) ) {
      for ( Iterator<Path> it = files.sorted().iterator(); it.hasNext(); ) {
        Path f = it.next();
        String name = f.getFileName().toString();
        if ( !name.startsWith( "." ) && name.endsWith( ".json" ) && Files.isRegularFile( f ) ) {
          out.add( f );
        }
      }
    }
    return out;
  }

  private ObjectNode readJournal() throws IOException {
    if ( !Fs.exists( layout.journal() ) ) {
      ObjectNode j = Fs.JSON.createObjectNode();
      j.put( "version", 1 );
      return j;
    }
    JsonNode j = Fs.JSON.readTree( layout.journal().toFile() );
    if ( !( j instanceof ObjectNode o ) ) {
      throw new IOException( layout.journal() + " is not a JSON object" );
    }
    return o;
  }

  private static String version( JsonNode change ) {
    return change.path( "pluginVersion" ).asText( null );
  }
}
