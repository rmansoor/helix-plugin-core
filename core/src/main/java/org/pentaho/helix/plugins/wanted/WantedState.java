/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.wanted;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.catalog.CatalogFiles;
import org.pentaho.helix.plugins.version.VersionRange;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * {@code plugins.yaml}: the plugins a server or PDI installation must have (CWBA-566).
 *
 * <pre>
 * packages: /opt/helix/packages      # .hpk files; relative to this file's folder
 * catalog: https://mirror.example/helix-plugins   # or offline (the default): see below
 * plugins:
 *   studio-reporting: 1.1.x          # 1.1.x, 1.x, ^1.2.0, ~1.2.0, >=1.0.0 &lt;2.0.0, 1.2.3 or *
 *   helix-sso: { version: 1.1.0, keep-installed: true }
 * remove-others: false               # true: Plugin Manager plugins not listed are removed
 * </pre>
 *
 * {@code catalog}: an internal mirror of the portal's plugin catalog (CWBA-568, written by {@code helix-plugins
 * mirror}). Wanted versions are then also chosen from the mirror's catalog, checked with the installation's catalog
 * keys, and only the packages a change uses are downloaded. {@code offline}, or no {@code catalog}, uses the packages
 * folder only.
 *
 * <p>{@code keep-installed}: when no package matches, the installed version stays without it counting as a problem.
 * Unknown keys are refused, so a typo doesn't quietly do nothing.
 */
public record WantedState( Path file, Optional<Path> packages, Map<String, Entry> plugins, boolean removeOthers,
                           Optional<URI> mirror ) {

  /** One wanted plugin. */
  public record Entry( String id, VersionRange version, boolean keepInstalled ) { }

  /** The largest file read. */
  public static final int MAX_BYTES = 256 * 1024;

  private static final Pattern ID = Pattern.compile( "[a-z][a-z0-9-]{1,63}" );
  private static final Pattern X_RANGE = Pattern.compile( "(\\d+)(?:\\.(\\d+))?\\.x" );
  private static final Set<String> TOP = Set.of( "packages", "catalog", "plugins", "remove-others" );
  private static final Set<String> ENTRY = Set.of( "version", "keep-installed" );

  /** A file that can't be used, with why. */
  public static final class Invalid extends Exception {
    public Invalid( String message ) {
      super( message );
    }
  }

  public static WantedState read( Path file ) throws IOException, Invalid {
    if ( Files.size( file ) > MAX_BYTES ) {
      throw new Invalid( file + " is larger than " + MAX_BYTES / 1024 + " KB" );
    }
    return parse( Files.readString( file, StandardCharsets.UTF_8 ), file );
  }

  public static WantedState parse( String text, Path file ) throws Invalid {
    LoaderOptions options = new LoaderOptions();
    options.setAllowDuplicateKeys( false );
    options.setMaxAliasesForCollections( 10 );
    options.setCodePointLimit( MAX_BYTES );
    Object root;
    try {
      root = new Yaml( new SafeConstructor( options ) ).load( text );
    } catch ( YAMLException e ) {
      throw new Invalid( file + " is not valid YAML: " + firstLine( e.getMessage() ) );
    }
    if ( root == null ) {
      root = Map.of();
    }
    if ( !( root instanceof Map<?, ?> top ) ) {
      throw new Invalid( file + ": the top level must be keys such as plugins:" );
    }
    for ( Object k : top.keySet() ) {
      if ( !TOP.contains( String.valueOf( k ) ) ) {
        throw new Invalid( file + ": unknown key '" + k + "' (known: packages, catalog, plugins, remove-others)" );
      }
    }
    Object catalog = top.get( "catalog" );
    Optional<URI> mirror = Optional.empty();
    if ( catalog != null && !"offline".equals( catalog ) ) {
      if ( !( catalog instanceof String c ) || c.isBlank() ) {
        throw new Invalid( file + ": catalog is offline or the address of a mirror of the plugin catalog" );
      }
      try {
        mirror = Optional.of( CatalogFiles.mirrorUri( c ) );
      } catch ( IOException e ) {
        throw new Invalid( file + ": catalog: " + e.getMessage() );
      }
    }
    Optional<Path> packages = Optional.empty();
    Object pk = top.get( "packages" );
    if ( pk != null ) {
      if ( !( pk instanceof String s ) || s.isBlank() ) {
        throw new Invalid( file + ": packages is a folder" );
      }
      Path base = file.toAbsolutePath().getParent();
      packages = Optional.of( base == null ? Path.of( s ) : base.resolve( s ).normalize() );
    }
    Object ro = top.get( "remove-others" );
    if ( ro != null && !( ro instanceof Boolean ) ) {
      throw new Invalid( file + ": remove-others is true or false" );
    }
    Map<String, Entry> plugins = new LinkedHashMap<>();
    Object pl = top.get( "plugins" );
    if ( pl != null && !( pl instanceof Map<?, ?> ) ) {
      throw new Invalid( file + ": plugins lists id: version" );
    }
    if ( pl instanceof Map<?, ?> m ) {
      for ( Map.Entry<?, ?> e : m.entrySet() ) {
        String id = String.valueOf( e.getKey() );
        if ( !ID.matcher( id ).matches() ) {
          throw new Invalid( file + ": '" + id + "' is not a plugin id" );
        }
        plugins.put( id, entry( file, id, e.getValue() ) );
      }
    }
    return new WantedState( file, packages, Map.copyOf( plugins ), Boolean.TRUE.equals( ro ), mirror );
  }

  private static Entry entry( Path file, String id, Object value ) throws Invalid {
    Object version = value;
    boolean keep = false;
    if ( value instanceof Map<?, ?> m ) {
      for ( Object k : m.keySet() ) {
        if ( !ENTRY.contains( String.valueOf( k ) ) ) {
          throw new Invalid( file + ": " + id + ": unknown key '" + k + "' (known: version, keep-installed)" );
        }
      }
      version = m.get( "version" );
      Object k = m.get( "keep-installed" );
      if ( k != null && !( k instanceof Boolean ) ) {
        throw new Invalid( file + ": " + id + ": keep-installed is true or false" );
      }
      keep = Boolean.TRUE.equals( k );
    }
    if ( version == null ) {
      return new Entry( id, VersionRange.ANY, keep );
    }
    if ( version instanceof Number || version instanceof Map<?, ?> || version instanceof List<?> ) {
      throw new Invalid( file + ": " + id + ": write the version as text, in quotes if needed (\"1.2\")" );
    }
    try {
      return new Entry( id, range( String.valueOf( version ).trim() ), keep );
    } catch ( IllegalArgumentException e ) {
      throw new Invalid( file + ": " + id + ": " + e.getMessage() );
    }
  }

  /** A manifest range, plus 1.1.x and 1.x. */
  static VersionRange range( String text ) {
    Matcher x = X_RANGE.matcher( text );
    if ( x.matches() ) {
      int major = Integer.parseInt( x.group( 1 ) );
      return x.group( 2 ) == null
        ? VersionRange.parse( ">=" + major + ".0.0 <" + ( major + 1 ) + ".0.0" )
        : VersionRange.parse( ">=" + major + "." + x.group( 2 ) + ".0 <" + major + "." + ( Integer.parseInt(
          x.group( 2 ) ) + 1 ) + ".0" );
    }
    return VersionRange.parse( text );
  }

  private static String firstLine( String s ) {
    return s == null ? "" : s.lines().findFirst().orElse( "" );
  }
}
