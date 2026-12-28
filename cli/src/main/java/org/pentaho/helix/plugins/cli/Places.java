/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.stage.Action;
import org.pentaho.helix.plugins.stage.Layout;
import org.pentaho.helix.plugins.stage.Stager;

/**
 * The places of one installation, worked on together (CWBA-710). On a server a package can have two parts: its
 * {@code server/} part goes into {@code system/}, its {@code pdi/} part into the server's Kettle plugins folder,
 * {@code system/kettle/plugins}, the same two places the server's own Plugin Manager uses (CWBA-589). In PDI there is
 * one place, so everything here does what a single {@link Stager} does.
 */
final class Places {

  private final List<Layout> layouts;
  private final Clock clock;

  Places( Installation inst, Clock clock ) {
    this.layouts = inst.places();
    this.clock = clock;
  }

  List<Layout> layouts() {
    return layouts;
  }

  /** The installation's own place: {@code system/} on a server, the plugins folder in PDI. */
  Layout main() {
    return layouts.get( 0 );
  }

  Stager stager( Layout l ) {
    return new Stager( l, clock );
  }

  /** True when the plugin is in this place: its folder is there and, outside the main place, the manager put it. */
  boolean has( Layout l, String id ) {
    if ( l == main() ) {
      Optional<Manifest> m = stager( l ).installed( id );
      return Files.exists( l.live( m.map( l::folderName ).orElse( id ) ) );
    }
    return stager( l ).installed( id ).map( m -> Files.exists( l.live( l.folderName( m ) ) ) ).orElse( false );
  }

  /** The installed version's manifest: the main place's, else the other's. */
  Optional<Manifest> installed( String id ) {
    for ( Layout l : layouts ) {
      Optional<Manifest> m = stager( l ).installed( id );
      if ( m.isPresent() ) {
        return m;
      }
    }
    return Optional.empty();
  }

  /** Every plugin the manager installed, once each. */
  List<Manifest> installed() throws IOException {
    Map<String, Manifest> out = new LinkedHashMap<>();
    for ( Layout l : layouts ) {
      for ( Manifest m : stager( l ).installed() ) {
        out.putIfAbsent( m.id(), m );
      }
    }
    return List.copyOf( out.values() );
  }

  /** The changes waiting for the next start, once per plugin. */
  List<Stager.Change> pending() throws IOException {
    Map<String, Stager.Change> out = new LinkedHashMap<>();
    for ( Layout l : layouts ) {
      for ( Stager.Change c : stager( l ).pending() ) {
        out.putIfAbsent( c.id(), c );
      }
    }
    return List.copyOf( out.values() );
  }

  /** The places a package has a part for, in order. */
  List<Layout> placesFor( PluginPackage pkg ) {
    return layouts.stream().filter( l -> pkg.hasPart( l.kind().part() ) ).toList();
  }

  /**
   * Stages an install or upgrade of every part the package has here. Upgrade or install is decided per place, since a
   * new version may add a part the installed one did not have. If one place refuses, the places before are undone.
   */
  Stager.Staged stage( PluginPackage pkg, SignatureVerifier.Verified verified, Action action, String user,
                       String source ) throws PackageRefusedException, IOException {
    List<Layout> where = placesFor( pkg );
    String id = pkg.manifest().id();
    if ( where.isEmpty() ) {
      // the main place's refusal says why (a library, or a package for the other product)
      return stager( main() ).stage( pkg, verified, action, user, source );
    }
    if ( action == Action.UPGRADE && layouts.stream().noneMatch( l -> has( l, id ) ) ) {
      // the main place's refusal says it is not installed
      return stager( where.get( 0 ) ).stage( pkg, verified, action, user, source );
    }
    return each( where, id, user, s -> s.stage( pkg, verified,
      action == Action.UPGRADE && has( s.layout(), id ) ? Action.UPGRADE : Action.INSTALL, user, source ) );
  }

  /** Stages taking the plugin out of every place it is in. */
  Stager.Staged stageRemove( String id, boolean removeData, String user ) throws PackageRefusedException,
    IOException {
    List<Layout> where = layouts.stream().filter( l -> has( l, id ) ).toList();
    if ( where.isEmpty() ) {
      return stager( main() ).stageRemove( id, removeData, user );
    }
    return each( where, id, user, s -> s.stageRemove( id, removeData, user ) );
  }

  /** Stages putting back the kept previous version of every part that has one. */
  Stager.Staged stageRollback( String id, String user ) throws PackageRefusedException, IOException {
    List<Layout> where = layouts.stream().filter( l -> Files.exists( l.previous( id ) ) ).toList();
    if ( where.isEmpty() ) {
      return stager( main() ).stageRollback( id, user );
    }
    return each( where, id, user, s -> s.stageRollback( id, user ) );
  }

  /** Cancels the waiting change in every place; false when none waited. */
  boolean cancel( String id, String user ) throws IOException {
    boolean any = false;
    for ( Layout l : layouts ) {
      any |= stager( l ).cancel( id, user );
    }
    return any;
  }

  @FunctionalInterface
  private interface Step {
    Stager.Staged run( PlacedStager s ) throws PackageRefusedException, IOException;
  }

  /** A stager that knows its place. */
  record PlacedStager( Layout layout, Stager stager ) {
    Stager.Staged stage( PluginPackage pkg, SignatureVerifier.Verified v, Action a, String user, String source )
      throws PackageRefusedException, IOException {
      return stager.stage( pkg, v, a, user, source );
    }

    Stager.Staged stageRemove( String id, boolean removeData, String user ) throws PackageRefusedException,
      IOException {
      return stager.stageRemove( id, removeData, user );
    }

    Stager.Staged stageRollback( String id, String user ) throws PackageRefusedException, IOException {
      return stager.stageRollback( id, user );
    }
  }

  /** Runs the step in each place in turn; if one refuses, the places before are undone. Returns the first result. */
  private Stager.Staged each( List<Layout> where, String id, String user, Step step )
    throws PackageRefusedException, IOException {
    List<Layout> done = new ArrayList<>();
    Stager.Staged first = null;
    try {
      for ( Layout l : where ) {
        Stager.Staged s = step.run( new PlacedStager( l, stager( l ) ) );
        done.add( l );
        first = first == null ? s : first;
      }
    } catch ( PackageRefusedException | IOException | RuntimeException e ) {
      for ( Layout l : done ) {
        try {
          stager( l ).cancel( id, user );
        } catch ( IOException ignored ) {
          e.addSuppressed( new IOException( "The change staged for " + id + " in " + l.base()
            + " could not be taken back; cancel it", ignored ) );
        }
      }
      throw e;
    }
    return first;
  }
}
