/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.version;

import java.util.ArrayList;
import java.util.List;

/**
 * A version range as the manifest writes it: space-separated comparators that must all hold. {@code >=1.0.0 <2.0.0},
 * {@code ^0.2.0} (same major; for 0.x the same minor; for 0.0.x that patch), {@code ~1.2.0} (same minor),
 * {@code 1.2.3} or {@code =1.2.3}, and {@code *}.
 *
 * <p>As in npm, a pre-release version (1.1.0-rc.1) matches only when a comparator names a pre-release of the same
 * numbers, so {@code >=1.0.0 <2.0.0} doesn't accept 2.0.0-rc.1 or 1.5.0-beta.</p>
 */
public final class VersionRange {

  private record Comparator( String op, Version version ) {
    boolean test( Version v ) {
      int c = v.compareTo( version );
      return switch ( op ) {
        case ">=" -> c >= 0;
        case ">" -> c > 0;
        case "<=" -> c <= 0;
        case "<" -> c < 0;
        default -> c == 0;
      };
    }
  }

  private final String text;
  private final List<Comparator> comparators;

  private VersionRange( String text, List<Comparator> comparators ) {
    this.text = text;
    this.comparators = comparators;
  }

  public static final VersionRange ANY = new VersionRange( "*", List.of() );

  /** Parses a range, or throws {@link IllegalArgumentException}. */
  public static VersionRange parse( String text ) {
    if ( text == null || text.isBlank() ) {
      throw new IllegalArgumentException( "empty version range" );
    }
    if ( text.equals( "*" ) ) {
      return ANY;
    }
    List<Comparator> list = new ArrayList<>();
    for ( String token : text.trim().split( " +" ) ) {
      String op = token.startsWith( ">=" ) || token.startsWith( "<=" ) ? token.substring( 0, 2 )
        : token.startsWith( ">" ) || token.startsWith( "<" ) || token.startsWith( "=" ) || token.startsWith( "^" )
          || token.startsWith( "~" ) ? token.substring( 0, 1 ) : "";
      Version v;
      try {
        v = Version.parse( token.substring( op.length() ) );
      } catch ( IllegalArgumentException e ) {
        throw new IllegalArgumentException( "not a version range: " + text );
      }
      switch ( op ) {
        case "^" -> {
          list.add( new Comparator( ">=", v ) );
          list.add( new Comparator( "<", caretLimit( v ) ) );
        }
        case "~" -> {
          list.add( new Comparator( ">=", v ) );
          list.add( new Comparator( "<", Version.parse( v.part( 0 ) + "." + ( v.part( 1 ) + 1 ) + ".0" ) ) );
        }
        case "" -> list.add( new Comparator( "=", v ) );
        default -> list.add( new Comparator( op, v ) );
      }
    }
    return new VersionRange( text, List.copyOf( list ) );
  }

  private static Version caretLimit( Version v ) {
    if ( v.part( 0 ) > 0 ) {
      return Version.parse( ( v.part( 0 ) + 1 ) + ".0.0" );
    }
    if ( v.part( 1 ) > 0 ) {
      return Version.parse( "0." + ( v.part( 1 ) + 1 ) + ".0" );
    }
    return Version.parse( "0.0." + ( v.part( 2 ) + 1 ) );
  }

  public boolean contains( Version v ) {
    if ( v.isPreRelease() && comparators.stream().noneMatch(
      c -> c.version().isPreRelease() && c.version().release().equals( v.release() ) ) ) {
      return false;
    }
    return comparators.stream().allMatch( c -> c.test( v ) );
  }

  /**
   * Whether this range accepts a build of {@code v}: a development build (1.1.0-SNAPSHOT, 1.2.0-rc.1) counts as its
   * release (1.1.0). This is how a server checks its own Helix version and the plugins and libraries it has against
   * what a package requires; {@link #contains(Version)} alone would refuse 1.1.0-SNAPSHOT for {@code >=1.0.0-0 <2.0.0}
   * (CWBA-1224).
   */
  public boolean acceptsBuild( Version v ) {
    return contains( v.release() );
  }

  public boolean contains( String version ) {
    return contains( Version.parse( version ) );
  }

  @Override
  public String toString() {
    return text;
  }
}
