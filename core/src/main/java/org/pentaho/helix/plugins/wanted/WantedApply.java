/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.wanted;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.sign.TrustedKeys;
import org.pentaho.helix.plugins.stage.Action;
import org.pentaho.helix.plugins.stage.Layout;
import org.pentaho.helix.plugins.stage.PackageCheck;
import org.pentaho.helix.plugins.stage.PluginSettings;
import org.pentaho.helix.plugins.stage.Stager;

/**
 * Brings one plugins folder to what a {@link WantedState} asks for (CWBA-566 on the server, CWDI-362 on PDI and Carte
 * machines). Every package an install or upgrade would use goes through {@link PackageCheck} (checksums, signature
 * against the installation's trusted keys, requirements), as for any other install, before it is staged and when only
 * a plan is asked for. A package that fails is a problem step: it is reported, nothing of it is staged, and the rest
 * goes ahead.
 */
public final class WantedApply {

  /** Who staging through plugins.yaml is recorded as. */
  public static final String USER = "plugins.yaml";

  /** One plugin's outcome. {@code sha256}/{@code signedBy} are set for a staged install or upgrade. */
  public record Result( WantedPlan.Kind kind, String id, String from, String to, String message, String sha256,
                        String signedBy ) {
    static Result of( WantedPlan.Step s ) {
      return new Result( s.kind(), s.id(), s.from(), s.to(), s.message(), null, null );
    }
  }

  private WantedApply() {
  }

  /**
   * Checks the package of every install and upgrade in a plan as an install would; a refused one becomes a problem
   * step with the reason. Changes nothing.
   */
  public static WantedPlan verify( WantedPlan plan, TrustedKeys trusted, boolean allowUnsigned,
                                   PackageCheck.TargetFor targetFor ) throws IOException {
    List<WantedPlan.Step> out = new ArrayList<>();
    for ( WantedPlan.Step s : plan.steps() ) {
      if ( s.kind() != WantedPlan.Kind.INSTALL && s.kind() != WantedPlan.Kind.UPGRADE ) {
        out.add( s );
        continue;
      }
      try ( PackageCheck.Checked c = check( s, trusted, allowUnsigned, targetFor ) ) {
        out.add( s );
      } catch ( PackageRefusedException e ) {
        out.add( refused( s, e ) );
      }
    }
    return WantedPlan.of( out );
  }

  /** The plan for a PDI plugins folder, with every package checked ({@link #verify}). Changes nothing. */
  public static WantedPlan plan( Layout layout, WantedState wanted, String kettleLine, Clock clock )
    throws IOException {
    Stager stager = new Stager( layout, clock );
    List<Manifest> installed = stager.installed();
    try ( WantedSources sources = WantedSources.open( wanted, layout, org.pentaho.helix.plugins.catalog.MirrorClient::new, clock ) ) {
      WantedPlan plan = sources.fetch( compute( layout, stager, installed, wanted, sources.available() ) );
      return verify( plan, PluginSettings.trustedKeys( layout ), PluginSettings.allowUnsigned( layout ),
        pdiTarget( kettleLine, installed ) );
    }
  }

  /**
   * Stages what a PDI plugins folder needs to match {@code wanted}: installs and upgrades from checked packages,
   * removals for remove-others. The caller applies them ({@link org.pentaho.helix.plugins.stage.Applier}).
   */
  public static List<Result> stage( Layout layout, WantedState wanted, String kettleLine, Clock clock )
    throws IOException {
    try ( WantedSources sources = WantedSources.open( wanted, layout, org.pentaho.helix.plugins.catalog.MirrorClient::new, clock ) ) {
      return stage( layout, wanted, kettleLine, clock, sources );
    }
  }

  /** As {@link #stage(Layout, WantedState, String, Clock)}, with the packages from {@code sources}. */
  public static List<Result> stage( Layout layout, WantedState wanted, String kettleLine, Clock clock,
                                    WantedSources sources ) throws IOException {
    Stager stager = new Stager( layout, clock );
    List<Manifest> installed = stager.installed();
    WantedPlan plan = sources.fetch( compute( layout, stager, installed, wanted, sources.available() ) );
    TrustedKeys trusted = PluginSettings.trustedKeys( layout );
    boolean allowUnsigned = PluginSettings.allowUnsigned( layout );
    PackageCheck.TargetFor targetFor = pdiTarget( kettleLine, installed );
    List<Result> out = new ArrayList<>();
    for ( WantedPlan.Step s : plan.steps() ) {
      try {
        switch ( s.kind() ) {
          case INSTALL, UPGRADE -> {
            try ( PackageCheck.Checked c = check( s, trusted, allowUnsigned, targetFor ) ) {
              Stager.Staged st = stager.stage( c.pkg(), c.verified(), s.kind() == WantedPlan.Kind.INSTALL
                ? Action.INSTALL : Action.UPGRADE, USER, "plugins.yaml:" + sources.source( s.pkg() ) );
              out.add( new Result( s.kind(), s.id(), s.from(), s.to(), null, st.sha256(), st.signedBy() ) );
            }
          }
          case REMOVE -> {
            stager.stageRemove( s.id(), false, USER );
            out.add( Result.of( s ) );
          }
          default -> out.add( Result.of( s ) );
        }
      } catch ( PackageRefusedException e ) {
        out.add( Result.of( refused( s, e ) ) );
      }
    }
    return out;
  }

  /** The plan for one folder: the Plugin Manager's plugins there, the others (built in) and what is waiting. */
  private static WantedPlan compute( Layout layout, Stager stager, List<Manifest> installed, WantedState wanted,
                                     List<WantedPlan.Available> available ) throws IOException {
    Set<String> managed = new HashSet<>();
    installed.forEach( m -> managed.add( layout.folderName( m ) ) );
    Set<String> builtIn = new HashSet<>();
    if ( Files.isDirectory( layout.base() ) ) {
      try ( Stream<Path> s = Files.list( layout.base() ) ) {
        s.filter( p -> Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) ).map( p -> p.getFileName().toString() )
          .filter( n -> !n.startsWith( "." ) && !managed.contains( n ) ).forEach( builtIn::add );
      }
    }
    return WantedPlan.compute( wanted, installed, builtIn, stager.pending(), id -> false, available );
  }

  private static PackageCheck.TargetFor pdiTarget( String kettleLine, List<Manifest> installed ) {
    return p -> Resolver.Target.pdi( kettleLine, installed.stream()
      .filter( o -> !o.id().equals( p.manifest().id() ) ).toList() );
  }

  /**
   * {@link PackageCheck#check}, and the package must be the plugin and version the plan picked by its file name: a
   * renamed package is refused.
   */
  private static PackageCheck.Checked check( WantedPlan.Step s, TrustedKeys trusted, boolean allowUnsigned,
                                             PackageCheck.TargetFor targetFor )
    throws PackageRefusedException, IOException {
    PackageCheck.Checked c = PackageCheck.check( s.pkg(), s.pkg().getFileName().toString(), trusted, allowUnsigned,
      targetFor );
    Manifest m = c.pkg().manifest();
    if ( !m.id().equals( s.id() ) || !m.version().toString().equals( s.to() ) ) {
      c.close();
      throw new PackageRefusedException( Refusal.Reason.BAD_MANIFEST, s.pkg().getFileName() + " holds " + m.id()
        + " " + m.version() + ", not what its name says" );
    }
    return c;
  }

  private static WantedPlan.Step refused( WantedPlan.Step s, PackageRefusedException e ) {
    return new WantedPlan.Step( WantedPlan.Kind.PROBLEM, s.id(), s.from(), s.to(), s.pkg(), "refused: "
      + e.getMessage() );
  }
}
