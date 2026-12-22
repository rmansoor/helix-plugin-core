package org.pentaho.helix.plugins.stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * The entry point Kettle calls at start-up, before it scans its plugin folders (CWDI-361). Kettle calls it by
 * reflection, with plain types only, so Kettle has no build-time dependency on this library: the PDI build only puts
 * the helix-plugin-core jar in {@code data-integration/lib}. The method never throws; every outcome comes back as a
 * line for Kettle's log.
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
    List<String> lines = new ArrayList<>();
    try {
      Path folder = Path.of( pluginsFolder );
      if ( !Files.isDirectory( folder.resolve( Layout.ROOT ) ) ) {
        return new String[ 0 ];
      }
      Layout layout = Layout.pdi( folder );
      if ( dotKettle != null && !dotKettle.isBlank() ) {
        layout = layout.withKettleHome( Path.of( dotKettle ) );
      }
      Applier applier = new Applier( layout, Clock.systemUTC() );
      if ( !applier.hasWork() ) {
        return new String[ 0 ];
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
}
