/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.version;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A version: semantic versions ({@code 1.2.3-rc.1}) and the platform's four-part numbers ({@code 11.1.0.0-SNAPSHOT}).
 * Numbers compare part by part (missing parts are 0); a pre-release sorts before its release and pre-release parts
 * compare as semver says. Build metadata ({@code +...}) is ignored.
 */
public final class Version implements Comparable<Version> {

  private static final Pattern FORM =
    Pattern.compile( "^(0|[1-9][0-9]*)(?:\\.(0|[1-9][0-9]*)){0,3}(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z.-]+)?$" );
  private static final Pattern NUMBERS = Pattern.compile( "^([0-9]+(?:\\.[0-9]+)*)" );

  private final int[] numbers;
  private final String[] pre;
  private final String text;

  private Version( int[] numbers, String[] pre, String text ) {
    this.numbers = numbers;
    this.pre = pre;
    this.text = text;
  }

  /** Parses a version, or throws {@link IllegalArgumentException}. */
  public static Version parse( String text ) {
    if ( text == null || !FORM.matcher( text ).matches() ) {
      throw new IllegalArgumentException( "not a version: " + text );
    }
    Matcher m = NUMBERS.matcher( text );
    m.find();
    String[] parts = m.group( 1 ).split( "\\." );
    int[] numbers = new int[ parts.length ];
    for ( int i = 0; i < parts.length; i++ ) {
      numbers[ i ] = Integer.parseInt( parts[ i ] );
    }
    String rest = text.substring( m.end() );
    int plus = rest.indexOf( '+' );
    if ( plus >= 0 ) {
      rest = rest.substring( 0, plus );
    }
    String[] pre = rest.startsWith( "-" ) ? rest.substring( 1 ).split( "\\." ) : new String[ 0 ];
    return new Version( numbers, pre, text );
  }

  /** True when {@code text} is a semantic version with exactly three numbers. */
  public static boolean isSemver( String text ) {
    try {
      return parse( text ).numbers.length == 3;
    } catch ( IllegalArgumentException e ) {
      return false;
    }
  }

  public int part( int i ) {
    return i < numbers.length ? numbers[ i ] : 0;
  }

  public int parts() {
    return numbers.length;
  }

  public boolean isPreRelease() {
    return pre.length > 0;
  }

  /** The same numbers without a pre-release. */
  public Version release() {
    StringBuilder b = new StringBuilder();
    for ( int i = 0; i < numbers.length; i++ ) {
      b.append( i == 0 ? "" : "." ).append( numbers[ i ] );
    }
    return new Version( numbers, new String[ 0 ], b.toString() );
  }

  @Override
  public int compareTo( Version o ) {
    int n = Math.max( numbers.length, o.numbers.length );
    for ( int i = 0; i < n; i++ ) {
      int c = Integer.compare( part( i ), o.part( i ) );
      if ( c != 0 ) {
        return c;
      }
    }
    if ( pre.length == 0 && o.pre.length == 0 ) {
      return 0;
    }
    if ( pre.length == 0 || o.pre.length == 0 ) {
      return pre.length == 0 ? 1 : -1; // a release sorts after its pre-releases
    }
    for ( int i = 0; i < Math.min( pre.length, o.pre.length ); i++ ) {
      int c = comparePre( pre[ i ], o.pre[ i ] );
      if ( c != 0 ) {
        return c;
      }
    }
    return Integer.compare( pre.length, o.pre.length );
  }

  private static int comparePre( String a, String b ) {
    boolean an = a.chars().allMatch( Character::isDigit ), bn = b.chars().allMatch( Character::isDigit );
    if ( an && bn ) {
      return new java.math.BigInteger( a ).compareTo( new java.math.BigInteger( b ) );
    }
    if ( an != bn ) {
      return an ? -1 : 1;
    }
    return a.compareTo( b );
  }

  @Override
  public boolean equals( Object o ) {
    return o instanceof Version v && compareTo( v ) == 0;
  }

  @Override
  public int hashCode() {
    List<Integer> n = new ArrayList<>();
    for ( int x : numbers ) {
      n.add( x );
    }
    while ( !n.isEmpty() && n.get( n.size() - 1 ) == 0 ) {
      n.remove( n.size() - 1 );
    }
    return Objects.hash( n, String.join( ".", pre ) );
  }

  @Override
  public String toString() {
    return text;
  }
}
