/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.resolve.ServerFacts;
import org.pentaho.helix.plugins.sign.TrustedKeys;
import org.pentaho.helix.plugins.stage.Layout;
import org.pentaho.helix.plugins.stage.PluginSettings;

/**
 * The installation the command line works on: a Helix server's {@code pentaho-solutions/system} folder or a PDI
 * plugins folder, with what the checks need from it (trusted keys, the allow-unsigned setting, the Helix version or
 * the Kettle line).
 */
final class Installation {

  /** The trusted-keys list, next to the Plugin Manager's other files (the same file the server reads). */
  static final String TRUSTED_KEYS = PluginSettings.TRUSTED_KEYS;
  /** The settings file; {@code allow-unsigned=true} is the only way to accept unsigned packages, for development. */
  static final String SETTINGS = PluginSettings.SETTINGS;

  final Layout layout;
  /** The folder whose processes must be stopped before {@code apply}: the server or data-integration folder. */
  final Path home;
  private final String kettleLineOption;

  private Installation( Layout layout, Path home, String kettleLineOption ) {
    this.layout = layout;
    this.home = home;
    this.kettleLineOption = kettleLineOption;
  }

  static Installation server( Path systemFolder ) throws IOException {
    Path system = systemFolder.toAbsolutePath().normalize();
    if ( !Files.isDirectory( system ) ) {
      throw new IOException( system + " is not a folder; give the server's pentaho-solutions/system folder" );
    }
    // pentaho-server/pentaho-solutions/system -> pentaho-server
    Path home = system.getParent() != null && system.getParent().getParent() != null
      ? system.getParent().getParent() : system;
    return new Installation( Layout.server( system ), home, null );
  }

  static Installation pdi( Path pluginsFolder, String kettleLine ) throws IOException {
    Path plugins = pluginsFolder.toAbsolutePath().normalize();
    if ( !Files.isDirectory( plugins ) ) {
      throw new IOException( plugins + " is not a folder; give PDI's data-integration/plugins folder" );
    }
    Path home = plugins.getParent() != null ? plugins.getParent() : plugins;
    Layout layout = Layout.pdi( plugins );
    Path dotKettle = kettleHome();
    if ( dotKettle != null ) {
      layout = layout.withKettleHome( dotKettle );
    }
    return new Installation( layout, home, kettleLine );
  }

  /** {@code KETTLE_HOME/.kettle}, or {@code ~/.kettle}. */
  private static Path kettleHome() {
    String env = System.getenv( "KETTLE_HOME" );
    String base = env != null && !env.isBlank() ? env : System.getProperty( "user.home" );
    return base == null ? null : Path.of( base, ".kettle" );
  }

  /**
   * Where packages go: on a server, {@code system/} for server parts and the server's Kettle plugins folder,
   * {@code system/kettle/plugins}, for pdi parts (CWBA-710, as the server itself does since CWBA-589); in PDI, the
   * plugins folder.
   */
  List<Layout> places() {
    return isPdi() ? List.of( layout ) : List.of( layout, kettle() );
  }

  /** The server's Kettle plugins folder; only for a server. */
  Layout kettle() {
    return Layout.pdi( layout.base().resolve( "kettle" ).resolve( "plugins" ) );
  }

  boolean isPdi() {
    return layout.kind() == Layout.Kind.PDI;
  }

  TrustedKeys trustedKeys() throws IOException {
    return PluginSettings.trustedKeys( layout );
  }

  boolean allowUnsigned() throws IOException {
    return PluginSettings.allowUnsigned( layout );
  }

  /** What a package is checked against, and any warning about what could not be checked. */
  Resolver.Target target( List<Manifest> installed, List<String> warnings ) throws IOException,
    PackageRefusedException {
    if ( isPdi() ) {
      Optional<String> line = kettleLine();
      if ( line.isEmpty() ) {
        warnings.add( "The Kettle line of " + home + " could not be found (no lib/kettle-core jar); give --kettle-line" );
      }
      return Resolver.Target.pdi( line.orElse( null ), installed );
    }
    if ( !Files.isRegularFile( layout.base().resolve( ServerFacts.PATH ) ) ) {
      // fail closed: without it the Helix version and the server libraries can't be checked
      throw new PackageRefusedException( Refusal.Reason.HELIX_VERSION, "This server has no " + ServerFacts.PATH
        + " (the server build writes it, CWBA-554), so its Helix version and libraries can't be checked" );
    }
    return Resolver.Target.server( ServerFacts.read( layout.base() ), withBuiltIn( installed ) );
  }

  /** Markers that keep a plugin folder from loading, as the server reads them (PluginInventory.SKIP_MARKERS). */
  static final List<String> SKIP_MARKERS = List.of( ".kettle-ignore", ".plugin-manager-delete", ".helix-disabled" );

  /**
   * The installed plugins plus those that ship with the server and carry their manifest in their own folder, as the
   * server counts them (CWBA-1116): a package may require one (studio-reporting requires the reporting runtime). A
   * built-in plugin counts when its folder holds a helix-plugin.json of its own id and a plugin.xml, the manager didn't
   * install it, and no marker turns it off.
   */
  List<Manifest> withBuiltIn( List<Manifest> installed ) throws IOException {
    List<Manifest> out = new ArrayList<>( installed );
    Set<String> have = new HashSet<>();
    installed.forEach( m -> have.add( m.id() ) );
    Path base = layout.base();
    Path managed = base.resolve( Layout.ROOT ).resolve( "installed" );
    try ( Stream<Path> dirs = Files.list( base ) ) {
      for ( Path d : (Iterable<Path>) dirs.sorted()::iterator ) {
        String folder = d.getFileName().toString();
        if ( folder.startsWith( "." ) || have.contains( folder ) || Files.isDirectory( managed.resolve( folder ) )
          || !Files.isRegularFile( d.resolve( "plugin.xml" ) )
          || SKIP_MARKERS.stream().anyMatch( m -> Files.exists( d.resolve( m ) ) ) ) {
          continue;
        }
        Path file = d.resolve( "helix-plugin.json" );
        if ( !Files.isRegularFile( file ) ) {
          continue;
        }
        try ( InputStream in = Files.newInputStream( file ) ) {
          Manifest m = ManifestReader.read( in );
          if ( m.id().equals( folder ) ) {
            out.add( m );
          }
        } catch ( IOException | PackageRefusedException e ) {
          // an unreadable manifest doesn't make the plugin count; the server's own check says the same
        }
      }
    }
    return out;
  }

  /**
   * The Kettle line: {@code --kettle-line}, else from {@code lib/kettle-core-*.jar} next to the plugins folder. The jar
   * manifest's {@code Implementation-Upstream} names it for the crosswalk PDI builds ({@code kettle-core-2.1.0.jar}
   * is 10.1); otherwise the jar name does ({@code kettle-core-9.4.0.0-343.jar} is 9.4).
   */
  Optional<String> kettleLine() throws IOException {
    return kettleLineOption != null ? Optional.of( kettleLineOption ) : PluginSettings.kettleLine( home );
  }
}
