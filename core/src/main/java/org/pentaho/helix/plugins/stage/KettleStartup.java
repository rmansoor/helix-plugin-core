/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.pentaho.helix.plugins.wanted.WantedApply;
import org.pentaho.helix.plugins.wanted.WantedState;

/**
 * The entry point Kettle calls at start-up, before it scans its plugin folders (CWDI-361). Kettle calls it by
 * reflection, with plain types only, so Kettle has no build-time dependency on this library: the PDI build only puts
 * the helix-plugin-core jar in {@code data-integration/lib}. The method never throws; every outcome comes back as a
 * line for Kettle's log.
 *
 * <p>A PDI or Carte machine can list the plugins it must have in a {@code plugins.yaml} (CWDI-362), in the same format
 * as the server's: {@code data-integration/plugins.yaml}, or the file {@code HELIX_PLUGINS_FILE} names. Before the
 * staged changes are applied, what it takes to match the file is staged, with the same checks as any install
 * ({@link org.pentaho.helix.plugins.stage.PackageCheck}): a package with a bad checksum or signature, or one that is
 * unsigned, is refused and logged, and the rest goes ahead.
 */
public final class KettleStartup {

  /** Each line starts with one of these, so Kettle can pick the log level. */
  public static final String INFO = "INFO ";
  public static final String ERROR = "ERROR ";

  private KettleStartup() {
  }

  /**
   * Applies the changes staged in one Kettle plugins folder, finishing any apply a crash cut off.
   *
   * @param pluginsFolder a Kettle plugin base folder, such as {@code data-integration/plugins}
   * @param dotKettle     the {@code .kettle} folder ({@code KETTLE_HOME/.kettle}), for "Remove data too"; may be null
   * @return log lines, each starting with {@link #INFO} or {@link #ERROR}; none when nothing was staged
   */
  public static String[] applyPdi( String pluginsFolder, String dotKettle ) {
    return applyPdi( pluginsFolder, dotKettle, System.getenv(), Clock.systemUTC() );
  }

  /** The environment variable that names the plugins.yaml, as on the server. */
  public static final String WANTED_ENV = "HELIX_PLUGINS_FILE";
  /** The plugins.yaml in the data-integration folder, used when {@link #WANTED_ENV} isn't set. */
  public static final String WANTED_FILE = "plugins.yaml";

  static String[] applyPdi( String pluginsFolder, String dotKettle, Map<String, String> env, Clock clock ) {
    List<String> lines = new ArrayList<>();
    try {
      Path folder = Path.of( pluginsFolder ).toAbsolutePath().normalize();
      Optional<Path> wanted = wantedFile( folder, env, lines );
      if ( wanted.isEmpty() && !Files.isDirectory( folder.resolve( Layout.ROOT ) ) ) {
        return lines.toArray( new String[ 0 ] );
      }
      Layout layout = Layout.pdi( folder );
      if ( dotKettle != null && !dotKettle.isBlank() ) {
        layout = layout.withKettleHome( Path.of( dotKettle ) );
      }
      if ( wanted.isPresent() ) {
        stageWanted( layout, wanted.get(), clock, lines );
      }
      Applier applier = new Applier( layout, clock );
      if ( !applier.hasWork() ) {
        return lines.toArray( new String[ 0 ] );
      }
      for ( Applier.Result r : applier.applyAll() ) {
        String what = ( r.action() == null ? "change" : r.action().json() ) + " " + r.id()
          + ( r.version() == null ? "" : " " + r.version() );
        if ( r.outcome() == Applier.Outcome.APPLIED ) {
          lines.add( INFO + "Plugin Manager: applied " + what + " in " + layout.base() );
        } else {
          lines.add( ERROR + "Plugin Manager: could not apply " + what + " in " + layout.base() + ": " + r.message()
            + " (kept in " + layout.failed() + ")" );
        }
      }
    } catch ( PluginLock.Busy e ) {
      lines.add( ERROR + "Plugin Manager: staged plugin changes were not applied: " + e.getMessage()
        + "; they apply at the next start" );
    } catch ( Exception | LinkageError e ) {
      lines.add( ERROR + "Plugin Manager: staged plugin changes in " + pluginsFolder + " were not applied: " + e );
    }
    return lines.toArray( new String[ 0 ] );
  }

  /**
   * The plugins.yaml for this folder: only the installation's own plugins folder ({@code data-integration/plugins},
   * next to {@code lib/}) has one, so a second plugin folder such as {@code ~/.kettle/plugins} is never matched to it.
   */
  private static Optional<Path> wantedFile( Path folder, Map<String, String> env, List<String> lines ) {
    Path home = folder.getParent();
    if ( home == null || !"plugins".equals( String.valueOf( folder.getFileName() ) )
      || !Files.isDirectory( home.resolve( "lib" ) ) ) {
      return Optional.empty();
    }
    String named = env.get( WANTED_ENV );
    if ( named != null && !named.isBlank() ) {
      Path f = Path.of( named.trim() );
      if ( !Files.isRegularFile( f ) ) {
        lines.add( ERROR + "Plugin Manager: " + WANTED_ENV + " names " + f + ", which is not a file; no wanted plugins "
          + "are applied" );
        return Optional.empty();
      }
      return Optional.of( f );
    }
    Path f = home.resolve( WANTED_FILE );
    return Files.isRegularFile( f ) ? Optional.of( f ) : Optional.empty();
  }

  /** Stages what the plugins.yaml asks for (CWDI-362); the apply step below then applies it in this start. */
  private static void stageWanted( Layout layout, Path file, Clock clock, List<String> lines ) {
    WantedState wanted;
    try {
      wanted = WantedState.read( file );
    } catch ( WantedState.Invalid e ) {
      lines.add( ERROR + "Plugin Manager: " + e.getMessage() + "; no wanted plugins are applied at this start" );
      return;
    } catch ( Exception e ) {
      lines.add( ERROR + "Plugin Manager: " + file + " could not be read: " + e + "; no wanted plugins are applied" );
      return;
    }
    try {
      Path home = layout.base().getParent();
      String line = home == null ? null : PluginSettings.kettleLine( home ).orElse( null );
      for ( WantedApply.Result r : WantedApply.stage( layout, wanted, line, clock ) ) {
        String what = r.kind().json() + " " + r.id() + ( r.to() == null ? "" : " " + r.to() );
        switch ( r.kind() ) {
          case INSTALL, UPGRADE -> lines.add( INFO + "Plugin Manager: plugins.yaml: " + what + " staged ("
            + ( r.signedBy() == null ? "unsigned, allowed by allow-unsigned" : "signed by " + r.signedBy() )
            + "); it applies now" );
          case REMOVE -> lines.add( INFO + "Plugin Manager: plugins.yaml: remove " + r.id() + " staged (not listed, "
            + "remove-others); its data is kept; it applies now" );
          case PROBLEM -> lines.add( ERROR + "Plugin Manager: plugins.yaml: " + r.id() + ": " + r.message() );
          default -> {
            // in place
          }
        }
      }
    } catch ( PluginLock.Busy e ) {
      lines.add( ERROR + "Plugin Manager: plugins.yaml was not applied: " + e.getMessage() + "; it applies at the "
        + "next start" );
    } catch ( Exception | LinkageError e ) {
      lines.add( ERROR + "Plugin Manager: " + file + " could not be applied: " + e );
    }
  }
}
