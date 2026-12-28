/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.sign.TrustedKeys;

/**
 * What the checks of an installation read from its files: the trusted keys and the allow-unsigned setting in its
 * {@code .plugin-manager} folder, and for PDI the Kettle line. The command line, Kettle's start-up (CWDI-361, CWDI-362)
 * and the server read the same files the same way.
 */
public final class PluginSettings {

  /** The trusted-keys list, next to the Plugin Manager's other files (the same file the server reads). */
  public static final String TRUSTED_KEYS = "trusted-keys.json";
  /** The settings file; {@code allow-unsigned=true} is the only way to accept unsigned packages, for development. */
  public static final String SETTINGS = "plugin-manager.properties";

  private static final Pattern KETTLE_JAR = Pattern.compile( "^kettle-core-(\\d+)\\.(\\d+)[.\\-].*\\.jar$" );

  private PluginSettings() {
  }

  /** The installation's trusted keys; none when it has no list, so every signed package is refused. */
  public static TrustedKeys trustedKeys( Layout layout ) throws IOException {
    Path f = layout.root().resolve( TRUSTED_KEYS );
    return Files.isRegularFile( f ) ? TrustedKeys.read( f ) : TrustedKeys.of( List.of() );
  }

  /** {@code allow-unsigned} from the settings file; false when there is none. */
  public static boolean allowUnsigned( Layout layout ) throws IOException {
    return Boolean.parseBoolean( value( layout, "allow-unsigned" ).orElse( "false" ) );
  }

  /** One setting from the settings file, trimmed; empty when the file or the setting is missing or blank. */
  public static Optional<String> value( Layout layout, String key ) throws IOException {
    Path f = layout.root().resolve( SETTINGS );
    if ( !Files.isRegularFile( f ) ) {
      return Optional.empty();
    }
    Properties p = new Properties();
    try ( InputStream in = Files.newInputStream( f ) ) {
      p.load( in );
    }
    String v = p.getProperty( key );
    return v == null || v.isBlank() ? Optional.empty() : Optional.of( v.trim() );
  }

  /**
   * The Kettle line of a PDI installation, from {@code lib/kettle-core-*.jar} under {@code home} (the
   * {@code data-integration} folder). The jar manifest's {@code Implementation-Upstream} names it for the crosswalk
   * PDI builds ({@code kettle-core-2.1.0.jar} is 10.1); otherwise the jar name does ({@code kettle-core-9.4.0.0-343.jar}
   * is 9.4). Empty when there is no such jar.
   */
  public static Optional<String> kettleLine( Path home ) throws IOException {
    Path lib = home.resolve( "lib" );
    if ( !Files.isDirectory( lib ) ) {
      return Optional.empty();
    }
    List<Path> jars = new ArrayList<>();
    try ( Stream<Path> files = Files.list( lib ) ) {
      files.filter( f -> f.getFileName().toString().startsWith( "kettle-core-" ) ).sorted().forEach( jars::add );
    }
    for ( Path jar : jars ) {
      try ( JarFile j = new JarFile( jar.toFile() ) ) {
        String upstream = j.getManifest() == null ? null
          : j.getManifest().getMainAttributes().getValue( "Implementation-Upstream" );
        if ( upstream != null && upstream.matches( "\\d+\\.\\d+" ) ) {
          return Optional.of( upstream );
        }
      } catch ( IOException ignored ) {
        // fall back to the name
      }
      Matcher m = KETTLE_JAR.matcher( jar.getFileName().toString() );
      if ( m.matches() && Integer.parseInt( m.group( 1 ) ) >= 9 ) {
        return Optional.of( m.group( 1 ) + "." + m.group( 2 ) );
      }
    }
    return Optional.empty();
  }
}
