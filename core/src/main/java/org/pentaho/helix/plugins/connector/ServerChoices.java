/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The choices of a {@code server-choice} property (CWBA-1061): the names in the server setting it names
 * ({@link ConnectorDescriptor.Property#choicesFrom()}), for the connection form. The setting is a comma-separated list
 * of {@code name=value} entries or bare names, such as {@code aws,minio=http://localhost:9000}; only the names are
 * given out, never what follows {@code =} (an endpoint is a network target only administrators see). Entries whose name
 * isn't letters, digits, {@code _} and {@code -} (up to 40) are left out. When the setting isn't set, the property's
 * default is the one choice (or there is none).
 *
 * <p>The connector checks the value itself when it connects: the form only offers the names.
 */
public final class ServerChoices {

  /** A choice's name. */
  public static final Pattern NAME = Pattern.compile( "^[A-Za-z0-9_-]{1,40}$" );
  /** At most this many choices are given out. */
  static final int MAX = 100;

  private ServerChoices() {
  }

  /** The names in {@code setting}, in order, each once; the default alone when the setting is empty. */
  public static List<String> names( String setting, Object defaultValue ) {
    Set<String> out = new LinkedHashSet<>();
    if ( setting == null || setting.isBlank() ) {
      if ( defaultValue instanceof String d && NAME.matcher( d ).matches() ) {
        out.add( d );
      }
      return List.copyOf( out );
    }
    for ( String raw : setting.split( "," ) ) {
      String e = raw.trim();
      int eq = e.indexOf( '=' );
      String name = ( eq < 0 ? e : e.substring( 0, eq ) ).trim();
      if ( NAME.matcher( name ).matches() && out.size() < MAX ) {
        out.add( name );
      }
    }
    return List.copyOf( out );
  }

  /**
   * The choices of {@code p} on this server: {@code settings} gives a server setting's value by name (on the
   * platform, {@code System::getProperty}). Empty for a property that isn't a server-choice.
   */
  public static List<String> of( ConnectorDescriptor.Property p, Function<String, String> settings ) {
    if ( p.type() != ConnectorDescriptor.PropertyType.SERVER_CHOICE || p.choicesFrom() == null ) {
      return List.of();
    }
    return names( settings.apply( p.choicesFrom() ), p.defaultValue() );
  }
}
