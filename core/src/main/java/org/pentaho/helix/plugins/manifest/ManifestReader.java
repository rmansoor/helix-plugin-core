package org.pentaho.helix.plugins.manifest;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.version.Version;
import org.pentaho.helix.plugins.version.VersionRange;

/**
 * Reads and checks a manifest. The rules are those of schema/helix-plugin.schema.json (ManifestReaderTest checks
 * that both accept and refuse the same manifests); every problem found is reported, not only the first.
 */
public final class ManifestReader {

  static final Pattern PLUGIN_ID = Pattern.compile( "^[a-z][a-z0-9-]{1,63}$" );
  static final Pattern LICENSE = Pattern.compile( "^(none|[a-z][a-z0-9]*(\\.[a-z0-9][a-z0-9-]*)+)$" );
  static final Pattern KETTLE_LINE = Pattern.compile( "^[0-9]+\\.[0-9]+$" );
  static final Pattern NAME = Pattern.compile( "^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$" );
  static final Pattern REST_PATH = Pattern.compile( "^/[A-Za-z0-9._~/-]+$" );
  static final Pattern PERMISSION = Pattern.compile( "^[a-z][a-z0-9]*(\\.[a-zA-Z0-9-]+)+$" );
  static final Pattern LIBRARY = Pattern.compile( "^[a-z][a-z0-9.-]*$" );
  static final Pattern SHA256 = Pattern.compile( "^[0-9a-f]{64}$" );
  static final Pattern RELATIVE_PATH =
    Pattern.compile( "^(?!.*(^|/)\\.{1,2}(/|$))[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$" );
  static final Pattern RANGE_TOKEN =
    Pattern.compile( "^(>=|<=|>|<|=|\\^|~)?[0-9]+(\\.[0-9]+){0,3}(-[0-9A-Za-z.-]+)?$" );

  /** Manifests are small; a larger file is refused before it is parsed. */
  public static final int MAX_BYTES = 256 * 1024;

  private static final ObjectMapper JSON = JsonMapper.builder()
    .enable( DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY )
    .enable( JsonParser.Feature.STRICT_DUPLICATE_DETECTION )
    .build();

  static {
    JSON.getFactory().setStreamReadConstraints(
      StreamReadConstraints.builder().maxNestingDepth( 32 ).maxStringLength( 16 * 1024 ).build() );
  }

  private ManifestReader() {
  }

  public static Manifest read( InputStream in ) throws PackageRefusedException {
    byte[] bytes;
    try {
      bytes = in.readNBytes( MAX_BYTES + 1 );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "helix-plugin.json can't be read: " + e.getMessage() );
    }
    if ( bytes.length > MAX_BYTES ) {
      throw new PackageRefusedException( Reason.TOO_LARGE, "helix-plugin.json is larger than " + MAX_BYTES + " bytes" );
    }
    JsonNode root;
    try {
      root = JSON.readTree( bytes );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST,
        "helix-plugin.json is not valid JSON: " + ( e instanceof com.fasterxml.jackson.core.JsonProcessingException j ? j.getOriginalMessage() : e.getMessage() ) );
    }
    return read( root );
  }

  public static Manifest read( JsonNode root ) throws PackageRefusedException {
    Check c = new Check();
    if ( root == null || !root.isObject() ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "helix-plugin.json must hold a JSON object" );
    }
    c.only( root, "", "manifestVersion", "id", "name", "version", "vendor", "description", "kind", "license",
      "requires", "provides", "permissions", "settings", "data", "pdi", "safety" );

    JsonNode mv = root.get( "manifestVersion" );
    int manifestVersion = mv != null && mv.isInt() ? mv.intValue() : -1;
    if ( manifestVersion != 1 ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "manifestVersion " + ( mv == null ? "is missing" : mv
        + " is not one this version of the Plugin Manager reads (1)" ) );
    }
    String id = c.text( root, "id", PLUGIN_ID, true );
    String name = c.text( root, "name", 1, 80, true );
    Version version = c.version( root, "version", true );
    String vendor = c.text( root, "vendor", 1, 80, true );
    String description = c.text( root, "description", 0, 1000, false );
    String kindText = c.text( root, "kind", null, true );
    Manifest.Kind kind = null;
    if ( kindText != null ) {
      if ( Set.of( "server", "pdi", "both", "library" ).contains( kindText ) ) {
        kind = Manifest.Kind.valueOf( kindText.toUpperCase( Locale.ROOT ) );
      } else {
        c.fail( "kind must be server, pdi, both or library, not " + kindText );
      }
    }
    String license = c.text( root, "license", LICENSE, true );

    Manifest.Requires requires = Manifest.Requires.NONE;
    JsonNode r = c.object( root, "requires" );
    if ( r != null ) {
      c.only( r, "requires.", "helix", "kettle", "java", "libraries", "plugins" );
      VersionRange helix = c.range( r, "helix", "requires.helix" );
      List<String> kettle = c.strings( r, "kettle", "requires.kettle", KETTLE_LINE, true );
      if ( r.has( "kettle" ) && kettle.isEmpty() ) {
        c.fail( "requires.kettle needs at least one Kettle line" );
      }
      Integer java = null;
      if ( r.has( "java" ) ) {
        if ( r.get( "java" ).isInt() && r.get( "java" ).intValue() >= 8 ) {
          java = r.get( "java" ).intValue();
        } else {
          c.fail( "requires.java must be a Java version number such as 17" );
        }
      }
      List<Manifest.LibraryRequirement> libraries = c.objects( r, "libraries", "requires.libraries", ( n ) -> {
        c.only( n, "requires.libraries[].", "name", "version", "sha256" );
        String lib = c.text( n, "name", LIBRARY, true );
        VersionRange v = c.range( n, "version", "requires.libraries[" + lib + "].version" );
        List<String> sha = c.strings( n, "sha256", "requires.libraries[" + lib + "].sha256", SHA256, false );
        if ( n.has( "sha256" ) && sha.isEmpty() ) {
          c.fail( "requires.libraries[" + lib + "].sha256 needs at least one checksum" );
        }
        return new Manifest.LibraryRequirement( lib, v, sha );
      } );
      List<Manifest.PluginRequirement> plugins = c.objects( r, "plugins", "requires.plugins", ( n ) -> {
        c.only( n, "requires.plugins[].", "id", "version" );
        String pid = c.text( n, "id", PLUGIN_ID, true );
        return new Manifest.PluginRequirement( pid, c.range( n, "version", "requires.plugins[" + pid + "].version" ) );
      } );
      requires = new Manifest.Requires( helix, kettle, java, libraries, plugins );
    }
    if ( kind != null && kind.hasServerPart() && requires.helix() == null ) {
      c.fail( "a " + kind.json() + " plugin must state requires.helix, the Helix versions it runs on" );
    }
    if ( kind != null && kind.hasPdiPart() && requires.kettle().isEmpty() ) {
      c.fail( "a " + kind.json() + " plugin must state requires.kettle, the Kettle lines it is built for" );
    }

    Manifest.Provides provides = Manifest.Provides.NOTHING;
    JsonNode p = c.object( root, "provides" );
    if ( p != null ) {
      c.only( p, "provides.", "contentTypes", "menus", "adminTabs", "restPaths", "steps", "jobEntries", "bundles" );
      List<Manifest.Bundle> bundles = c.objects( p, "bundles", "provides.bundles", ( n ) -> {
        c.only( n, "provides.bundles[].", "id", "version" );
        return new Manifest.Bundle( c.text( n, "id", PLUGIN_ID, true ), c.version( n, "version", true ) );
      } );
      provides = new Manifest.Provides(
        c.strings( p, "contentTypes", "provides.contentTypes", NAME, true ),
        c.strings( p, "menus", "provides.menus", NAME, true ),
        c.strings( p, "adminTabs", "provides.adminTabs", NAME, true ),
        c.strings( p, "restPaths", "provides.restPaths", REST_PATH, true ),
        c.strings( p, "steps", "provides.steps", NAME, true ),
        c.strings( p, "jobEntries", "provides.jobEntries", NAME, true ),
        bundles );
    }

    List<Manifest.Permission> permissions = c.objects( root, "permissions", "permissions", ( n ) -> {
      c.only( n, "permissions[].", "id", "name", "defaultRoles" );
      return new Manifest.Permission( c.text( n, "id", PERMISSION, true ), c.text( n, "name", 1, 80, true ),
        c.strings( n, "defaultRoles", "permissions[].defaultRoles", Pattern.compile( "^.+$" ), false ) );
    } );
    List<String> settings = c.strings( root, "settings", "settings", RELATIVE_PATH, true );
    List<Manifest.DataFolder> data = c.objects( root, "data", "data", ( n ) -> {
      c.only( n, "data[].", "root", "path", "secret" );
      String dataRoot = c.text( n, "root", null, true );
      if ( dataRoot != null && !Set.of( "system", "plugin", "kettle-home" ).contains( dataRoot ) ) {
        c.fail( "data[].root must be system, plugin or kettle-home, not " + dataRoot );
      }
      String path = c.text( n, "path", RELATIVE_PATH, true );
      JsonNode s = n.get( "secret" );
      if ( s != null && !s.isBoolean() ) {
        c.fail( "data[].secret must be true or false" );
      }
      return new Manifest.DataFolder( dataRoot, path, s != null && s.booleanValue() );
    } );
    String pdiFolder = null;
    JsonNode pdi = c.object( root, "pdi" );
    if ( pdi != null ) {
      c.only( pdi, "pdi.", "folder" );
      pdiFolder = c.text( pdi, "folder", PLUGIN_ID, false );
    }
    List<String> safety = c.strings( root, "safety", "safety", Pattern.compile( "^sign-in$" ), true );

    if ( !c.problems.isEmpty() ) {
      throw new PackageRefusedException( c.problems );
    }
    return new Manifest( manifestVersion, id, name, version, vendor, description, kind, license, requires, provides,
      permissions, settings, data, pdiFolder, safety );
  }

  /** Collects problems while reading, so a manifest's author sees all of them at once. */
  private static final class Check {
    final List<Refusal> problems = new ArrayList<>();

    void fail( String message ) {
      problems.add( new Refusal( Reason.BAD_MANIFEST, "helix-plugin.json: " + message ) );
    }

    void only( JsonNode node, String prefix, String... allowed ) {
      Set<String> names = Set.of( allowed );
      for ( Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
        String f = it.next();
        if ( !names.contains( f ) ) {
          fail( "unknown field " + prefix + f );
        }
      }
    }

    String text( JsonNode node, String field, Pattern pattern, boolean required ) {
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

    String text( JsonNode node, String field, int min, int max, boolean required ) {
      String s = text( node, field, null, required );
      if ( s != null && ( s.length() < min || s.length() > max ) ) {
        fail( field + " must be " + min + " to " + max + " characters long" );
      }
      return s;
    }

    Version version( JsonNode node, String field, boolean required ) {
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

    VersionRange range( JsonNode node, String field, String label ) {
      String s = text( node, field, null, false );
      if ( s == null ) {
        return null;
      }
      boolean ok = s.equals( "*" ) || ( !s.isEmpty() && !s.startsWith( " " ) && !s.endsWith( " " )
        && !s.contains( "  " ) && List.of( s.split( " " ) ).stream().allMatch( t -> RANGE_TOKEN.matcher( t ).matches() ) );
      if ( !ok ) {
        fail( label + " is not a version range: " + s );
        return null;
      }
      return VersionRange.parse( s );
    }

    JsonNode object( JsonNode node, String field ) {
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

    List<String> strings( JsonNode node, String field, String label, Pattern pattern, boolean unique ) {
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

    <T> List<T> objects( JsonNode node, String field, String label, Function<JsonNode, T> read ) {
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
}
