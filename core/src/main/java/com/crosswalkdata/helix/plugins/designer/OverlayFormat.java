/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.plugins.designer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;

/**
 * The format of a Pipeline Designer overlay (CWDI-507): the JSON a step or job entry plugin ships at
 * {@code META-INF/helix-designer/steps/<id>.json} (job entries: {@code .../entries/<id>.json}) to give its settings
 * titles, widgets, tabs and their place in the XML Kettle writes. The designer merges it over the form it derives from
 * the step.
 *
 * <p>This class is the one place the format is written down: its keys and widgets. The Plugin Manager checks a
 * plugin's overlays with it at install, and Studio Pipelines tests that it renders exactly {@link #WIDGETS}, so the two
 * can't drift apart.
 *
 * <p>An overlay is refused only when it can't be read as one: it isn't JSON, its parts have the wrong shape, or its
 * {@code x-format} is newer than {@link #VERSION}. Anything else the designer doesn't know (a key, a widget, an XML path
 * that isn't a plain relative element path) is a warning: the designer leaves it out, and that setting shows as the
 * derived form. So a newer plugin still installs on an older server.
 *
 * <p>An overlay is data only. Its texts are shown as plain text, and it has no place for code, markup or addresses.
 */
public final class OverlayFormat {

  /** The newest overlay format this version understands; an overlay names its own in {@code x-format}. */
  public static final int VERSION = 1;

  /** Where overlays sit in a plugin's jar. */
  public static final String FOLDER = "META-INF/helix-designer/";

  /** The largest overlay read; bigger ones are refused. */
  public static final int MAX_BYTES = 1 << 20;

  /** What an overlay is for, with its folder under {@link #FOLDER}. */
  public enum Kind {
    STEP( "step", "steps" ),
    ENTRY( "entry", "entries" );

    private final String key;
    private final String folder;

    Kind( String key, String folder ) {
      this.key = key;
      this.folder = folder;
    }

    /** As the manifest writes it: {@code step} or {@code entry}. */
    public String key() {
      return key;
    }

    /** Its folder under {@link #FOLDER}: {@code steps} or {@code entries}. */
    public String folder() {
      return folder;
    }

    /** The kind the manifest names, or null. */
    public static Kind of( String key ) {
      for ( Kind k : values() ) {
        if ( k.key.equals( key ) ) {
          return k;
        }
      }
      return null;
    }
  }

  /** The keys of the overlay itself. */
  public static final Set<String> TOP_KEYS = Set.of( "x-format", "properties", "x-hide", "x-tabs", "x-file" );

  /** The keys of one setting (an entry of {@code properties}, or the {@code items} of a list). */
  public static final Set<String> SETTING_KEYS = Set.of(
    // what the setting is
    "type", "title", "description", "enum", "default", "format", "minimum", "maximum", "required", "properties",
    "items",
    // how the form shows it
    "x-widget", "x-enum-names", "x-file-filter", "x-enabled-by", "x-helper", "x-source", "x-get-fields",
    "x-get-fields-from", "x-get-fields-also",
    // where Kettle writes it
    "x-xml-path", "x-xml-item", "x-xml-parallel", "x-xml-numbered", "x-xml-count", "x-true", "x-false",
    "x-enum-xml", "x-enum-java" );

  /** The widgets the designer renders. A setting without one gets one from its type. */
  public static final Set<String> WIDGETS = Set.of( "text", "number", "toggle", "select", "code", "password",
    "connection", "step", "path", "file", "folder", "file-save", "repository" );

  /** A plain relative element path, such as {@code fields/field/name}. */
  private static final Pattern XML_PATH = Pattern.compile( "[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*)*" );

  /** Strict JSON: no comments, no trailing commas, no duplicate keys. */
  private static final ObjectMapper JSON = JsonMapper.builder()
    .disable( JsonReadFeature.ALLOW_JAVA_COMMENTS )
    .enable( com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION )
    .build();

  private OverlayFormat() {
  }

  /** Where the overlay of this step or entry sits in its jar. */
  public static String path( Kind kind, String id ) {
    return FOLDER + kind.folder() + "/" + id + ".json";
  }

  /**
   * Checks an overlay.
   *
   * @param bytes the overlay
   * @param where its name in messages, for example the jar and the path in it
   * @return the warnings: what the designer will leave out (empty when it uses all of it)
   * @throws PackageRefusedException when it can't be read as an overlay, or its format is newer than {@link #VERSION}
   */
  public static List<String> check( byte[] bytes, String where ) throws PackageRefusedException {
    if ( bytes.length > MAX_BYTES ) {
      throw refused( Refusal.Reason.TOO_LARGE, where + " is more than " + ( MAX_BYTES >> 10 ) + " KB" );
    }
    JsonNode root;
    try {
      root = JSON.readTree( bytes );
    } catch ( JsonProcessingException e ) {
      throw refused( Refusal.Reason.NOT_A_PACKAGE, where + " isn't valid JSON: " + e.getOriginalMessage() );
    } catch ( java.io.IOException e ) {
      throw refused( Refusal.Reason.NOT_A_PACKAGE, where + " can't be read: " + e.getMessage() );
    }
    if ( root == null || !root.isObject() ) {
      throw refused( Refusal.Reason.NOT_A_PACKAGE, where + " must be a JSON object" );
    }
    List<String> bad = new ArrayList<>();
    List<String> warnings = new ArrayList<>();

    JsonNode format = root.get( "x-format" );
    if ( format == null ) {
      bad.add( "x-format is missing; this version writes " + VERSION );
    } else if ( !format.isInt() || format.intValue() < 1 ) {
      bad.add( "x-format must be a whole number from 1" );
    } else if ( format.intValue() > VERSION ) {
      throw refused( Refusal.Reason.HELIX_VERSION, where + " is overlay format " + format.intValue()
        + "; this server reads up to format " + VERSION + ". Upgrade Helix to install this plugin" );
    }
    unknownKeys( root, TOP_KEYS, "", warnings );

    JsonNode props = root.get( "properties" );
    if ( props != null ) {
      if ( !props.isObject() ) {
        bad.add( "properties must be an object" );
      } else {
        settings( props, "properties.", bad, warnings );
      }
    }
    strings( root, "x-hide", bad );
    JsonNode tabs = root.get( "x-tabs" );
    if ( tabs != null ) {
      if ( !tabs.isArray() ) {
        bad.add( "x-tabs must be a list" );
      } else {
        for ( JsonNode t : tabs ) {
          if ( !t.isObject() || !t.path( "title" ).isTextual() || !t.path( "properties" ).isArray() ) {
            bad.add( "each of x-tabs must be an object with a title and a list of properties" );
            break;
          }
          strings( t, "properties", bad );
        }
      }
    }
    JsonNode file = root.get( "x-file" );
    if ( file != null ) {
      if ( !file.isObject() ) {
        bad.add( "x-file must be an object" );
      } else {
        // x-file: {"<setting>": {"widget": "file-save"}}
        file.fields().forEachRemaining( e -> {
          JsonNode w = e.getValue().get( "widget" );
          if ( !e.getValue().isObject() || w != null && !w.isTextual() ) {
            bad.add( "x-file." + e.getKey() + " must be an object with a widget" );
          } else if ( w != null && !WIDGETS.contains( w.asText() ) ) {
            warnings.add( "x-file." + e.getKey() + " uses the widget \"" + w.asText() + "\", which the designer "
              + "doesn't know; it shows as the derived form" );
          }
        } );
      }
    }

    if ( !bad.isEmpty() ) {
      throw refused( Refusal.Reason.NOT_A_PACKAGE, where + ": " + String.join( "; ", bad ) );
    }
    return warnings.stream().map( w -> where + ": " + w ).toList();
  }

  /**
   * The settings whose {@code x-xml-path} isn't an element Kettle writes for the step: the conformance check of a
   * plugin's overlay (CWDI-507). Kettle-free: the caller writes the step's XML with its default settings and gives the
   * element paths in it, relative to the step's element (for example {@code fields}, {@code fields/field/name}).
   *
   * <p>A setting is checked at its own path; a list only at its container, as a new step's lists are empty. Paths
   * that aren't plain relative element paths are left out here; {@link #check} warns about them.
   *
   * @param overlay an overlay that passes {@link #check}
   * @param written the element paths in the XML Kettle writes for the step
   * @return one line per setting whose path isn't written, naming the setting and the path; empty when all are
   * @throws PackageRefusedException when the overlay can't be read
   */
  public static List<String> pathsNotWritten( byte[] overlay, Set<String> written ) throws PackageRefusedException {
    check( overlay, "the overlay" );
    JsonNode root;
    try {
      root = JSON.readTree( overlay );
    } catch ( java.io.IOException e ) {
      throw refused( Refusal.Reason.NOT_A_PACKAGE, "the overlay can't be read: " + e.getMessage() );
    }
    List<String> out = new ArrayList<>();
    JsonNode props = root.get( "properties" );
    if ( props != null ) {
      props.fields().forEachRemaining( e -> {
        JsonNode path = e.getValue().get( "x-xml-path" );
        if ( path != null && XML_PATH.matcher( path.asText() ).matches() && !written.contains( path.asText() ) ) {
          out.add( "properties." + e.getKey() + ".x-xml-path \"" + path.asText() + "\" isn't an element Kettle "
            + "writes for this step" );
        }
      } );
    }
    return out;
  }

  /** Checks each setting of a {@code properties} object. */
  private static void settings( JsonNode props, String prefix, List<String> bad, List<String> warnings ) {
    Iterator<Map.Entry<String, JsonNode>> it = props.fields();
    while ( it.hasNext() ) {
      Map.Entry<String, JsonNode> e = it.next();
      setting( e.getValue(), prefix + e.getKey(), bad, warnings );
    }
  }

  private static void setting( JsonNode s, String at, List<String> bad, List<String> warnings ) {
    if ( !s.isObject() ) {
      bad.add( at + " must be an object" );
      return;
    }
    unknownKeys( s, SETTING_KEYS, at + ".", warnings );
    for ( String text : List.of( "type", "title", "description", "x-widget", "x-xml-path", "x-xml-item",
      "x-file-filter" ) ) {
      JsonNode v = s.get( text );
      if ( v != null && !v.isTextual() ) {
        bad.add( at + "." + text + " must be text" );
      }
    }
    JsonNode widget = s.get( "x-widget" );
    if ( widget != null && widget.isTextual() && !WIDGETS.contains( widget.asText() ) ) {
      warnings.add( at + " uses the widget \"" + widget.asText() + "\", which the designer doesn't know; "
        + "it shows as the derived form" );
    }
    for ( String path : List.of( "x-xml-path", "x-xml-item" ) ) {
      JsonNode v = s.get( path );
      if ( v != null && v.isTextual() && !XML_PATH.matcher( v.asText() ).matches() ) {
        warnings.add( at + "." + path + " \"" + v.asText() + "\" isn't a plain relative element path; "
          + "the designer leaves it out" );
      }
    }
    JsonNode en = s.get( "enum" );
    if ( en != null && !en.isArray() ) {
      bad.add( at + ".enum must be a list" );
    }
    JsonNode props = s.get( "properties" );
    if ( props != null ) {
      if ( !props.isObject() ) {
        bad.add( at + ".properties must be an object" );
      } else {
        settings( props, at + ".properties.", bad, warnings );
      }
    }
    JsonNode items = s.get( "items" );
    if ( items != null ) {
      setting( items, at + ".items", bad, warnings );
    }
  }

  private static void unknownKeys( JsonNode node, Set<String> known, String prefix, List<String> warnings ) {
    node.fieldNames().forEachRemaining( k -> {
      if ( !known.contains( k ) ) {
        warnings.add( prefix + k + " isn't an overlay key the designer knows; it leaves it out" );
      }
    } );
  }

  private static void strings( JsonNode node, String field, List<String> bad ) {
    JsonNode v = node.get( field );
    if ( v == null ) {
      return;
    }
    if ( !v.isArray() ) {
      bad.add( field + " must be a list of keys" );
      return;
    }
    for ( JsonNode k : v ) {
      if ( !k.isTextual() ) {
        bad.add( field + " must be a list of keys" );
        return;
      }
    }
  }

  private static PackageRefusedException refused( Refusal.Reason reason, String message ) {
    return new PackageRefusedException( reason, message );
  }
}
