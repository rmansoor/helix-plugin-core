/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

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
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.version.Version;
import org.pentaho.helix.plugins.version.VersionRange;

/**
 * Reads and checks a manifest. The rules are those of schema/helix-plugin.schema.json (ManifestReaderTest checks
 * that both accept and refuse the same manifests); every problem found is reported, not only the first.
 */
public final class ManifestReader {

  public static final Pattern PLUGIN_ID = Pattern.compile( "^[a-z][a-z0-9-]{1,63}$" );
  static final Pattern LICENSE = Pattern.compile( "^(none|[a-z][a-z0-9]*(\\.[a-z0-9][a-z0-9-]*)+)$" );
  static final Pattern KETTLE_LINE = Pattern.compile( "^[0-9]+\\.[0-9]+$" );
  static final Pattern NAME = Pattern.compile( "^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$" );
  static final Pattern REST_PATH = Pattern.compile( "^/[A-Za-z0-9._~/-]+$" );
  static final Pattern PERMISSION = Pattern.compile( "^[a-z][a-z0-9]*(\\.[a-zA-Z0-9-]+)+$" );
  static final Pattern LIBRARY = Pattern.compile( "^[a-z][a-z0-9.-]*$" );
  static final Pattern SHA256 = Pattern.compile( "^[0-9a-f]{64}$" );
  static final Pattern RELATIVE_PATH =
    Pattern.compile( "^(?!.*(^|/)\\.{1,2}(/|$))[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$" );
  public static final Pattern RANGE_TOKEN =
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
    JsonCheck c = new JsonCheck( "helix-plugin.json" );
    if ( root == null || !root.isObject() ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "helix-plugin.json must hold a JSON object" );
    }
    c.only( root, "", "manifestVersion", "id", "name", "version", "vendor", "description", "kind", "license",
      "requires", "provides", "permissions", "settings", "data", "pdi", "safety", "replaces" );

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
        c.only( n, "requires.plugins[].", "id", "version", "permissions" );
        String pid = c.text( n, "id", PLUGIN_ID, true );
        return new Manifest.PluginRequirement( pid, c.range( n, "version", "requires.plugins[" + pid + "].version" ),
          c.strings( n, "permissions", "requires.plugins[" + pid + "].permissions", PERMISSION, true ) );
      } );
      requires = new Manifest.Requires( helix, kettle, java, libraries, plugins );
    }
    if ( kind != null && kind.hasServerPart() && requires.helix() == null ) {
      c.fail( "a " + kind.json() + " plugin must state requires.helix, the Helix versions it runs on" );
    }
    if ( kind != null && kind.hasPdiPart() && requires.kettle().isEmpty() ) {
      c.fail( "a " + kind.json() + " plugin must state requires.kettle, the Kettle lines it is built for" );
    }

    // permissions first: the guards in provides name them (CWBA-1113)
    List<Manifest.Permission> permissions = c.objects( root, "permissions", "permissions", ( n ) -> {
      c.only( n, "permissions[].", "id", "name", "defaultRoles", "description", "labels", "descriptions",
        "keepAccess", "keepAccessFrom" );
      String pid = c.text( n, "id", PERMISSION, true );
      String where = "permissions[" + pid + "]";
      JsonNode keep = n.get( "keepAccess" );
      if ( keep != null && !keep.isBoolean() ) {
        c.fail( where + ".keepAccess must be true or false" );
      }
      // CWBA-1191: whose holders keep access, from the server's own permissions only
      List<String> from = c.strings( n, "keepAccessFrom", where + ".keepAccessFrom", Pattern.compile( "^.+$" ), true );
      for ( String f : from ) {
        if ( !Manifest.Permission.SYSTEM_PERMISSIONS.contains( f ) ) {
          c.fail( where + ".keepAccessFrom names " + f + ", which is not one of the server's own permissions ("
            + String.join( ", ", new java.util.TreeSet<>( Manifest.Permission.SYSTEM_PERMISSIONS ) ) + ")" );
        }
      }
      if ( !from.isEmpty() && ( keep == null || !keep.booleanValue() ) ) {
        c.fail( where + ".keepAccessFrom needs keepAccess: true" );
      }
      return new Manifest.Permission( pid, c.text( n, "name", 1, 80, true ),
        c.strings( n, "defaultRoles", where + ".defaultRoles", Pattern.compile( "^.+$" ), false ),
        c.text( n, "description", 0, 1000, false ),
        translations( c, n, "labels", where + ".labels", 80 ),
        translations( c, n, "descriptions", where + ".descriptions", 1000 ),
        keep != null && keep.booleanValue(), from );
    } );
    Set<String> declared = new HashSet<>();
    for ( Manifest.Permission permission : permissions ) {
      if ( permission.id() != null && !declared.add( permission.id() ) ) {
        c.fail( "permissions names " + permission.id() + " twice" );
      }
    }
    // permissions another plugin declares, which this one's guards may use (CWBA-1116): only from a plugin it requires,
    // and never declared here as well, so the declaring plugin alone seeds them
    Set<String> guardable = new HashSet<>( declared );
    for ( Manifest.PluginRequirement need : requires.plugins() ) {
      for ( String taken : need.permissions() ) {
        if ( declared.contains( taken ) ) {
          c.fail( "permissions declares " + taken + ", which requires.plugins[" + need.id() + "] takes from "
            + need.id() + ": a permission belongs to the plugin that declares it" );
        } else {
          guardable.add( taken );
        }
      }
    }

    Manifest.Provides provides = Manifest.Provides.NOTHING;
    JsonNode p = c.object( root, "provides" );
    if ( p != null ) {
      c.only( p, "provides.", "contentTypes", "menus", "adminTabs", "restPaths", "steps", "jobEntries", "bundles",
        "connectors", "newItems", "scheduleTypes", "designerOverlays" );
      List<Manifest.Bundle> bundles = c.objects( p, "bundles", "provides.bundles", ( n ) -> {
        c.only( n, "provides.bundles[].", "id", "version" );
        return new Manifest.Bundle( c.text( n, "id", PLUGIN_ID, true ), c.version( n, "version", true ) );
      } );
      List<Manifest.Guarded> guarded = new ArrayList<>();
      List<String> steps = c.strings( p, "steps", "provides.steps", NAME, true );
      List<String> jobEntries = c.strings( p, "jobEntries", "provides.jobEntries", NAME, true );
      List<Manifest.DesignerOverlay> overlays = designerOverlays( c, p, steps, jobEntries );
      provides = new Manifest.Provides(
        items( c, p, Manifest.ItemKind.CONTENT_TYPE, NAME, guardable, guarded ),
        items( c, p, Manifest.ItemKind.MENU, NAME, guardable, guarded ),
        items( c, p, Manifest.ItemKind.ADMIN_TAB, NAME, guardable, guarded ),
        items( c, p, Manifest.ItemKind.REST_PATH, REST_PATH, guardable, guarded ),
        steps,
        jobEntries,
        bundles,
        c.strings( p, "connectors", "provides.connectors", PLUGIN_ID, true ),
        items( c, p, Manifest.ItemKind.NEW_ITEM, NAME, guardable, guarded ),
        items( c, p, Manifest.ItemKind.SCHEDULE_TYPE, NAME, guardable, guarded ),
        List.copyOf( guarded ),
        overlays );
    }

    List<String> settings = c.strings( root, "settings", "settings", RELATIVE_PATH, true );
    List<Manifest.DataFolder> data = c.objects( root, "data", "data", ( n ) -> {
      c.only( n, "data[].", "root", "path", "secret" );
      String dataRoot = c.text( n, "root", null, true );
      if ( dataRoot != null && !Set.of( "system", "plugin", "kettle-home", "repository" ).contains( dataRoot ) ) {
        c.fail( "data[].root must be system, plugin, kettle-home or repository, not " + dataRoot );
      }
      String path = c.text( n, "path", RELATIVE_PATH, true );
      // a server's repository: only below etc/, where plugins keep settings (CWBA-573); never users' folders
      if ( "repository".equals( dataRoot ) && path != null && !path.startsWith( "etc/" ) ) {
        c.fail( "data[].path with root repository must be below etc/, not " + path );
      }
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
    // the ids this plugin had before a rename (CWBA-1113): what was kept for them, such as permissions, passes to it
    List<String> replaces = c.strings( root, "replaces", "replaces", PLUGIN_ID, true );
    if ( id != null && replaces.contains( id ) ) {
      c.fail( "replaces names the plugin's own id " + id );
    }

    if ( !c.problems.isEmpty() ) {
      throw new PackageRefusedException( c.problems );
    }
    return new Manifest( manifestVersion, id, name, version, vendor, description, kind, license, requires, provides,
      permissions, settings, data, pdiFolder, safety, replaces );
  }

  /** Texts in the other {@link Manifest#LANGUAGES}, keyed by language: {"de": "…", "zh-CN": "…"}. */
  private static Map<String, String> translations( JsonCheck c, JsonNode node, String field, String label, int max ) {
    JsonNode v = c.object( node, field );
    if ( v == null ) {
      return Map.of();
    }
    Map<String, String> out = new LinkedHashMap<>();
    for ( Iterator<Map.Entry<String, JsonNode>> it = v.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      if ( !Manifest.LANGUAGES.contains( e.getKey() ) ) {
        c.fail( label + " has a language Helix doesn't offer: " + e.getKey() + " (de, es, fr or zh-CN; English is name)" );
      } else if ( !e.getValue().isTextual() || e.getValue().textValue().isBlank()
        || e.getValue().textValue().length() > max ) {
        c.fail( label + "." + e.getKey() + " must be text of 1 to " + max + " characters" );
      } else {
        out.put( e.getKey(), e.getValue().textValue() );
      }
    }
    return Map.copyOf( out );
  }

  /**
   * One guardable list of {@code provides}: each entry a string (open to everyone) or an object with its id (a REST
   * path: path) and the permissions guarding it (CWBA-1113). Returns the ids; adds the objects' guards to {@code out}.
   */
  private static List<String> items( JsonCheck c, JsonNode provides, Manifest.ItemKind kind, Pattern pattern,
                                     Set<String> declared, List<Manifest.Guarded> out ) {
    JsonNode v = provides.get( kind.key() );
    if ( v == null ) {
      return List.of();
    }
    String label = "provides." + kind.key();
    if ( !v.isArray() ) {
      c.fail( label + " must be a list" );
      return List.of();
    }
    boolean rest = kind == Manifest.ItemKind.REST_PATH;
    String idField = rest ? "path" : "id";
    List<String> ids = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for ( JsonNode e : v ) {
      String id;
      if ( e.isTextual() ) {
        id = e.textValue();
      } else if ( e.isObject() ) {
        if ( rest ) {
          c.only( e, label + "[].", "path", "guards", "methods" );
        } else {
          c.only( e, label + "[].", "id", "guards" );
        }
        JsonNode i = e.get( idField );
        id = i != null && i.isTextual() ? i.textValue() : null;
      } else {
        c.fail( label + " entries must be strings or objects" );
        continue;
      }
      if ( id == null || !pattern.matcher( id ).matches() ) {
        c.fail( label + " has a value that isn't allowed: " + ( id == null ? e : id ) );
        continue;
      }
      if ( !seen.add( id ) ) {
        c.fail( label + " names " + id + " twice" );
        continue;
      }
      ids.add( id );
      if ( e.isObject() ) {
        Manifest.Guarded g = guards( c, e, kind, id, label + "[" + id + "]", declared );
        if ( g != null ) {
          out.add( g );
        }
      }
    }
    return List.copyOf( ids );
  }

  private static Manifest.Guarded guards( JsonCheck c, JsonNode item, Manifest.ItemKind kind, String id, String where,
                                          Set<String> declared ) {
    String allowed = kind.actions().stream().sorted().map( Manifest.Action::json ).collect( Collectors.joining( ", " ) );
    JsonNode gs = item.get( "guards" );
    if ( gs == null || !gs.isObject() || gs.isEmpty() ) {
      c.fail( where + ".guards must name the permission for at least one action (" + allowed + ")" );
      return null;
    }
    Map<Manifest.Action, String> guards = new EnumMap<>( Manifest.Action.class );
    boolean ok = true;
    for ( Iterator<Map.Entry<String, JsonNode>> it = gs.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      Manifest.Action action = action( e.getKey() );
      JsonNode value = e.getValue();
      if ( action == null || !kind.actions().contains( action ) ) {
        c.fail( where + ".guards." + e.getKey() + " isn't an action this kind of item has (" + allowed + ")" );
        ok = false;
      } else if ( !value.isTextual() || !PERMISSION.matcher( value.textValue() ).matches() ) {
        c.fail( where + ".guards." + e.getKey() + " must be a permission id" );
        ok = false;
      } else if ( !declared.contains( value.textValue() ) ) {
        c.fail( where + ".guards." + e.getKey() + " names " + value.textValue()
          + ", which this plugin's permissions don't declare, and no entry of requires.plugins lists it in its "
          + "permissions" );
        ok = false;
      } else {
        guards.put( action, value.textValue() );
      }
    }
    Map<String, Manifest.Action> methods = new LinkedHashMap<>();
    JsonNode ms = item.get( "methods" );
    if ( ms != null ) {
      if ( !ms.isObject() ) {
        c.fail( where + ".methods must be an object: {\"POST\": \"run\"}" );
        return null;
      }
      for ( Iterator<Map.Entry<String, JsonNode>> it = ms.fields(); it.hasNext(); ) {
        Map.Entry<String, JsonNode> e = it.next();
        Manifest.Action action = e.getValue().isTextual() ? action( e.getValue().textValue() ) : null;
        if ( !Manifest.HTTP_METHODS.contains( e.getKey() ) ) {
          c.fail( where + ".methods has " + e.getKey() + ", which isn't an HTTP method (GET, HEAD, OPTIONS, POST, PUT,"
            + " PATCH, DELETE)" );
          ok = false;
        } else if ( action == null ) {
          c.fail( where + ".methods." + e.getKey() + " must be view, run or edit" );
          ok = false;
        } else {
          methods.put( e.getKey(), action );
        }
      }
    }
    if ( !ok ) {
      return null;
    }
    Manifest.Guarded g = new Manifest.Guarded( kind, id, guards, methods );
    for ( Map.Entry<String, Manifest.Action> m : methods.entrySet() ) {
      if ( g.permissionFor( m.getValue() ).isEmpty() ) {
        c.fail( where + ".methods." + m.getKey() + " needs " + m.getValue().json() + ", which nothing in guards covers" );
      }
    }
    return g;
  }

  private static Manifest.Action action( String text ) {
    for ( Manifest.Action a : Manifest.Action.values() ) {
      if ( a.json().equals( text ) ) {
        return a;
      }
    }
    return null;
  }


  /**
   * {@code provides.designerOverlays} (CWDI-507): each {@code {"kind": "step" | "entry", "id": ...}}, for one of the
   * plugin's own {@code steps} or {@code jobEntries}, once.
   */
  private static List<Manifest.DesignerOverlay> designerOverlays( JsonCheck c, JsonNode provides, List<String> steps,
                                                                   List<String> jobEntries ) {
    List<Manifest.DesignerOverlay> out = new ArrayList<>();
    c.objects( provides, "designerOverlays", "provides.designerOverlays",
      ( n ) -> {
        c.only( n, "provides.designerOverlays[].", "kind", "id" );
        String kindText = c.text( n, "kind", null, true );
        String id = c.text( n, "id", NAME, true );
        com.crosswalkdata.helix.plugins.designer.OverlayFormat.Kind kind =
          com.crosswalkdata.helix.plugins.designer.OverlayFormat.Kind.of( kindText );
        if ( kindText != null && kind == null ) {
          c.fail( "provides.designerOverlays[].kind must be step or entry, not " + kindText );
        }
        if ( kind != null && id != null ) {
          out.add( new Manifest.DesignerOverlay( kind, id ) );
        }
        return n;
      } );
    List<Manifest.DesignerOverlay> seen = new ArrayList<>();
    for ( Manifest.DesignerOverlay o : out ) {
      boolean step = o.kind() == com.crosswalkdata.helix.plugins.designer.OverlayFormat.Kind.STEP;
      if ( !( step ? steps : jobEntries ).contains( o.id() ) ) {
        c.fail( "provides.designerOverlays names the " + o.kind().key() + " " + o.id() + ", which isn't in provides."
          + ( step ? "steps" : "jobEntries" ) + "; a plugin overlays only its own" );
      } else if ( seen.contains( o ) ) {
        c.fail( "provides.designerOverlays names the " + o.kind().key() + " " + o.id() + " twice" );
      } else {
        seen.add( o );
      }
    }
    return List.copyOf( seen );
  }
}
