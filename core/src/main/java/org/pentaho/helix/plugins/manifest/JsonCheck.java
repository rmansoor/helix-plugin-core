/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.manifest;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.version.Version;
import org.pentaho.helix.plugins.version.VersionRange;

/**
 * Collects problems while reading a JSON file of the package format (the manifest, a connector descriptor), so its
 * author sees all of them at once. Every problem is a {@link Reason#BAD_MANIFEST} refusal prefixed with the file's name.
 */
public final class JsonCheck {
  public final List<Refusal> problems = new ArrayList<>();
  private final String file;

  public JsonCheck( String file ) {
    this.file = file;
  }

  public void fail( String message ) {
    problems.add( new Refusal( Reason.BAD_MANIFEST, file + ": " + message ) );
  }

  public void only( JsonNode node, String prefix, String... allowed ) {
    Set<String> names = Set.of( allowed );
    for ( Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
      String f = it.next();
      if ( !names.contains( f ) ) {
        fail( "unknown field " + prefix + f );
      }
    }
  }

  public String text( JsonNode node, String field, Pattern pattern, boolean required ) {
    JsonNode v = node.get( field );
    if ( v == null || v.isNull() ) {
      if ( required ) {
        fail( field + " is missing" );
      }
      return null;
    }
    if ( !v.isTextual() ) {
      fail( field + " must be text" );
      return null;
    }
    if ( pattern != null && !pattern.matcher( v.textValue() ).matches() ) {
      fail( field + " has a value that isn't allowed: " + v.textValue() );
      return null;
    }
    return v.textValue();
  }

  public String text( JsonNode node, String field, int min, int max, boolean required ) {
    String s = text( node, field, null, required );
    if ( s != null && ( s.length() < min || s.length() > max ) ) {
      fail( field + " must be " + min + " to " + max + " characters long" );
    }
    return s;
  }

  public Version version( JsonNode node, String field, boolean required ) {
    String s = text( node, field, null, required );
    if ( s == null ) {
      return null;
    }
    if ( !Version.isSemver( s ) ) {
      fail( field + " must be a semantic version (1.2.3 or 1.2.3-rc.1), not " + s );
      return null;
    }
    return Version.parse( s );
  }

  public VersionRange range( JsonNode node, String field, String label ) {
    String s = text( node, field, null, false );
    if ( s == null ) {
      return null;
    }
    boolean ok = s.equals( "*" ) || ( !s.isEmpty() && !s.startsWith( " " ) && !s.endsWith( " " )
      && !s.contains( "  " ) && List.of( s.split( " " ) ).stream().allMatch( t -> ManifestReader.RANGE_TOKEN.matcher( t ).matches() ) );
    if ( !ok ) {
      fail( label + " is not a version range: " + s );
      return null;
    }
    return VersionRange.parse( s );
  }

  public JsonNode object( JsonNode node, String field ) {
    JsonNode v = node.get( field );
    if ( v == null ) {
      return null;
    }
    if ( !v.isObject() ) {
      fail( field + " must be an object" );
      return null;
    }
    return v;
  }

  public List<String> strings( JsonNode node, String field, String label, Pattern pattern, boolean unique ) {
    JsonNode v = node.get( field );
    if ( v == null ) {
      return List.of();
    }
    if ( !v.isArray() ) {
      fail( label + " must be a list" );
      return List.of();
    }
    List<String> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for ( JsonNode e : v ) {
      if ( !e.isTextual() || !pattern.matcher( e.textValue() ).matches() ) {
        fail( label + " has a value that isn't allowed: " + e );
      } else if ( unique && !seen.add( e.textValue() ) ) {
        fail( label + " names " + e.textValue() + " twice" );
      } else {
        out.add( e.textValue() );
      }
    }
    return List.copyOf( out );
  }

  public <T> List<T> objects( JsonNode node, String field, String label, Function<JsonNode, T> read ) {
    JsonNode v = node.get( field );
    if ( v == null ) {
      return List.of();
    }
    if ( !v.isArray() ) {
      fail( label + " must be a list" );
      return List.of();
    }
    List<T> out = new ArrayList<>();
    for ( JsonNode e : v ) {
      if ( !e.isObject() ) {
        fail( label + " entries must be objects" );
      } else {
        out.add( read.apply( e ) );
      }
    }
    return List.copyOf( out );
  }
}
