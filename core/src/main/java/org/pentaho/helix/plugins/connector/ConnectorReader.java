/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Auth;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Category;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Driver;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Jdbc;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Kind;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Limits;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Native;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Property;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.PropertyType;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.ShowWhen;
import org.pentaho.helix.plugins.manifest.JsonCheck;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.version.VersionRange;

/**
 * Reads and checks a {@code connector.json} (CWBA-617). It refuses what schema/connector.schema.json refuses
 * (ConnectorSchemaTest holds both to the same examples) and, on top, what JSON Schema can't state: placeholders in the
 * URL template must name properties, secret properties stay out of the URL, the template starts with one of the
 * connector's URL prefixes, {@code showWhen} and {@code auth} name properties that exist, and a default fits its
 * property's type. Every problem found is reported, not only the first.
 */
public final class ConnectorReader {

  public static final int MAX_BYTES = 128 * 1024;

  static final Pattern CLASS_NAME = Pattern.compile( "^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+$" );
  static final Pattern PROPERTY_NAME = Pattern.compile( "^[A-Za-z][A-Za-z0-9_.-]{0,63}$" );
  /** A server-choice's server setting: {@code helix.<connector id>.<name>} (the id is checked separately). */
  static final Pattern CHOICES_FROM = Pattern.compile( "^helix\\.[a-z][a-z0-9-]{1,63}\\.[A-Za-z][A-Za-z0-9]{0,63}$" );
  static final Pattern URL_TEMPLATE = Pattern.compile( "^jdbc:[^\\s]+$" );
  static final Pattern URL_PREFIX = Pattern.compile( "^jdbc:[a-z0-9][a-z0-9:._-]*:$" );
  static final Pattern TYPE_ID = Pattern.compile( "^[A-Za-z0-9][A-Za-z0-9/_-]{0,63}$" );
  static final Pattern DRIVER_FILE = Pattern.compile( "^[A-Za-z0-9*][A-Za-z0-9.*_-]{0,127}$" );
  static final Pattern SHA256 = Pattern.compile( "^[0-9a-f]{64}$" );
  static final Pattern HTTPS = Pattern.compile( "^https://[^\\s]+$" );
  static final Pattern JAVA_CLASS = Pattern.compile( "^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*){1,30}$" );
  static final Pattern PLACEHOLDER = Pattern.compile( "\\{([^{}]*)\\}" );
  static final Set<String> AUTH_IDS = Set.of( "none", "password", "key-pair", "oauth-client-credentials", "oauth-user",
    "iam", "cloud-identity", "token", "kerberos" );
  static final Set<String> GROUPS = Set.of( "basic", "auth", "advanced" );

  private static final ObjectMapper JSON = JsonMapper.builder()
    .enable( DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY )
    .enable( JsonParser.Feature.STRICT_DUPLICATE_DETECTION )
    .build();

  static {
    JSON.getFactory().setStreamReadConstraints(
      StreamReadConstraints.builder().maxNestingDepth( 32 ).maxStringLength( 16 * 1024 ).build() );
  }

  private ConnectorReader() {
  }

  /** Reads a descriptor; {@code label} names it in refusals (for example {@code server/connectors/pg/connector.json}). */
  public static ConnectorDescriptor read( InputStream in, String label ) throws PackageRefusedException {
    byte[] bytes;
    try {
      bytes = in.readNBytes( MAX_BYTES + 1 );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, label + " can't be read: " + e.getMessage() );
    }
    if ( bytes.length > MAX_BYTES ) {
      throw new PackageRefusedException( Reason.TOO_LARGE, label + " is larger than " + MAX_BYTES + " bytes" );
    }
    JsonNode root;
    try {
      root = JSON.readTree( bytes );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, label + " is not valid JSON: "
        + ( e instanceof com.fasterxml.jackson.core.JsonProcessingException j ? j.getOriginalMessage() : e.getMessage() ) );
    }
    return read( root, label );
  }

  public static ConnectorDescriptor read( JsonNode root, String label ) throws PackageRefusedException {
    JsonCheck c = new JsonCheck( label );
    if ( root == null || !root.isObject() ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, label + " must hold a JSON object" );
    }
    c.only( root, "", "descriptorVersion", "id", "name", "description", "category", "kind", "jdbc", "native", "driver",
      "properties", "auth", "capabilities", "limits", "workersDefault" );
    JsonNode dv = root.get( "descriptorVersion" );
    int descriptorVersion = dv != null && dv.isInt() ? dv.intValue() : -1;
    if ( descriptorVersion != 1 ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, label + ": descriptorVersion " + ( dv == null
        ? "is missing" : dv + " is not one this version of Helix reads (1)" ) );
    }
    String id = c.text( root, "id", ManifestReader.PLUGIN_ID, true );
    String name = c.text( root, "name", 1, 80, true );
    String description = c.text( root, "description", 0, 1000, false );
    Category category = enumValue( c, root, "category", Category.class, true );
    Kind kind = enumValue( c, root, "kind", Kind.class, true );

    // properties first: the URL template, showWhen and auth refer to them
    if ( !root.has( "properties" ) ) {
      c.fail( "properties is missing" );
    }
    if ( root.has( "properties" ) && root.get( "properties" ).size() > 100 ) {
      c.fail( "properties may list at most 100 settings" );
    }
    Set<String> names = new HashSet<>();
    List<Property> properties = c.objects( root, "properties", "properties", n -> property( c, n, names ) );
    Map<String, Property> byName = new java.util.HashMap<>();
    properties.forEach( p -> byName.putIfAbsent( p.name(), p ) );
    for ( Property p : properties ) {
      if ( p.showWhen() != null && !byName.containsKey( p.showWhen().property() ) ) {
        c.fail( "properties[" + p.name() + "].showWhen names " + p.showWhen().property() + ", which is not a property" );
      }
      if ( p.showWhen() != null && p.showWhen().property().equals( p.name() ) ) {
        c.fail( "properties[" + p.name() + "].showWhen names the property itself" );
      }
    }
    // CWBA-652: one VFS connection per connection, and only a native connector gets its files
    long vfs = properties.stream().filter( p -> p.type() == PropertyType.VFS_CONNECTION ).count();
    if ( vfs > 1 ) {
      c.fail( "properties may have at most one vfs-connection" );
    }
    if ( vfs > 0 && kind != Kind.NATIVE ) {
      c.fail( "a vfs-connection property is for native connectors only (kind native)" );
    }
    // CWBA-1061: a connector reads only its own server settings (helix.<id>.*), never another's or the platform's
    for ( Property p : properties ) {
      if ( p.choicesFrom() != null && id != null && !p.choicesFrom().startsWith( "helix." + id + "." ) ) {
        c.fail( "properties[" + p.name() + "].choicesFrom must be one of this connector's settings, helix." + id
          + ".<name>, not " + p.choicesFrom() );
      }
    }

    Jdbc jdbc = null;
    JsonNode j = c.object( root, "jdbc" );
    if ( j != null ) {
      c.only( j, "jdbc.", "driverClass", "urlTemplate", "urlPrefixes", "kettleType", "platformDialect",
        "validationQuery", "handshakeTimeoutProperty" );
      String driverClass = c.text( j, "driverClass", CLASS_NAME, true );
      String template = c.text( j, "urlTemplate", URL_TEMPLATE, true );
      if ( template != null && template.length() > 1000 ) {
        c.fail( "jdbc.urlTemplate must be at most 1000 characters long" );
      }
      List<String> prefixes = c.strings( j, "urlPrefixes", "jdbc.urlPrefixes", URL_PREFIX, true );
      if ( prefixes.isEmpty() ) {
        c.fail( "jdbc.urlPrefixes needs at least one prefix, such as jdbc:postgresql:" );
      }
      String kettleType = c.text( j, "kettleType", TYPE_ID, false );
      String platformDialect = c.text( j, "platformDialect", TYPE_ID, false );
      String validationQuery = c.text( j, "validationQuery", 1, 200, false );
      String handshake = c.text( j, "handshakeTimeoutProperty", PROPERTY_NAME, false );
      if ( template != null ) {
        if ( !prefixes.isEmpty() && prefixes.stream().noneMatch( template::startsWith ) ) {
          c.fail( "jdbc.urlTemplate must start with one of jdbc.urlPrefixes" );
        }
        checkTemplate( c, template, byName );
      }
      jdbc = new Jdbc( driverClass, template, prefixes, kettleType, platformDialect, validationQuery, handshake );
    }
    Native nativeImpl = null;
    JsonNode nat = c.object( root, "native" );
    if ( nat != null ) {
      c.only( nat, "native.", "factoryClass" );
      nativeImpl = new Native( c.text( nat, "factoryClass", CLASS_NAME, true ) );
    }
    if ( kind == Kind.JDBC && ( j == null || nat != null ) ) {
      c.fail( "a jdbc connector needs jdbc and has no native" );
    }
    if ( kind == Kind.NATIVE && ( nat == null || j != null ) ) {
      c.fail( "a native connector needs native and has no jdbc" );
    }

    Driver driver = Driver.BUNDLED;
    JsonNode d = c.object( root, "driver" );
    if ( d != null ) {
      driver = driver( c, d );
    }

    List<Auth> auth = c.objects( root, "auth", "auth", n -> {
      c.only( n, "auth[].", "id", "label", "properties" );
      String aid = c.text( n, "id", null, true );
      if ( aid != null && !AUTH_IDS.contains( aid ) ) {
        c.fail( "auth[].id must be one of " + new java.util.TreeSet<>( AUTH_IDS ) + ", not " + aid );
      }
      List<String> uses = c.strings( n, "properties", "auth[" + aid + "].properties", PROPERTY_NAME, true );
      for ( String u : uses ) {
        if ( !byName.containsKey( u ) ) {
          c.fail( "auth[" + aid + "] names " + u + ", which is not a property" );
        }
      }
      return new Auth( aid, c.text( n, "label", 1, 80, true ), uses );
    } );
    if ( root.has( "auth" ) && root.get( "auth" ).size() > 20 ) {
      c.fail( "auth may list at most 20 methods" );
    }

    List<Capability> capabilities = new ArrayList<>();
    if ( !root.has( "capabilities" ) ) {
      c.fail( "capabilities is missing" );
    }
    Set<String> capNames = new LinkedHashSet<>();
    for ( Capability cap : Capability.values() ) {
      capNames.add( cap.json() );
    }
    for ( String s : c.strings( root, "capabilities", "capabilities", Pattern.compile( "^[a-z-]+$" ), true ) ) {
      if ( !capNames.contains( s ) ) {
        c.fail( "capabilities has " + s + ", which is not one of " + capNames );
      } else {
        capabilities.add( Capability.valueOf( s.toUpperCase( Locale.ROOT ).replace( '-', '_' ) ) );
      }
    }
    if ( root.has( "capabilities" ) && !capabilities.contains( Capability.READ )
      && !capabilities.contains( Capability.WRITE ) ) {
      c.fail( "capabilities must include read or write" );
    }
    if ( capabilities.contains( Capability.FILES ) && kind != Kind.JDBC ) {
      c.fail( "capabilities has files, which only a jdbc connector can have (its driver says where the folder is)" );
    }
    if ( capabilities.contains( Capability.DATA_FOLDER ) && kind != Kind.JDBC ) {
      c.fail( "capabilities has data-folder, which only a jdbc connector can have (its driver says which folder)" );
    }

    Limits limits = Limits.NONE;
    JsonNode l = c.object( root, "limits" );
    if ( l != null ) {
      c.only( l, "limits.", "connectTimeoutSeconds", "queryTimeoutSeconds", "fetchSize", "maxPoolSize" );
      limits = new Limits( integer( c, l, "connectTimeoutSeconds", 600 ), integer( c, l, "queryTimeoutSeconds", 86400 ),
        integer( c, l, "fetchSize", 1_000_000 ), integer( c, l, "maxPoolSize", 1000 ) );
    }

    // CWBA-1369: false for a connector whose connections name something only this server reaches (a database file)
    boolean workersDefault = !root.has( "workersDefault" ) || bool( c, root, "workersDefault", "connector" );

    if ( !c.problems.isEmpty() ) {
      throw new PackageRefusedException( c.problems );
    }
    return new ConnectorDescriptor( descriptorVersion, id, name, description, category, kind, jdbc, nativeImpl, driver,
      properties, auth, List.copyOf( capabilities ), limits, workersDefault );
  }

  private static Property property( JsonCheck c, JsonNode n, Set<String> names ) {
    c.only( n, "properties[].", "name", "label", "type", "required", "default", "secret", "values", "group", "showWhen",
      "help", "choicesFrom" );
    String pname = c.text( n, "name", PROPERTY_NAME, true );
    String at = "properties[" + pname + "]";
    if ( pname != null && !names.add( pname ) ) {
      c.fail( "properties names " + pname + " twice" );
    }
    String label = c.text( n, "label", 1, 80, true );
    PropertyType type = enumValue( c, n, "type", PropertyType.class, true );
    boolean required = bool( c, n, "required", at );
    boolean secret = bool( c, n, "secret", at );
    Object def = null;
    JsonNode dn = n.get( "default" );
    if ( dn != null ) {
      if ( secret ) {
        c.fail( at + " is secret and can't have a default" );
      }
      if ( dn.isTextual() && type != PropertyType.INT && type != PropertyType.BOOL ) {
        def = dn.textValue();
      } else if ( dn.isIntegralNumber() && type == PropertyType.INT ) {
        def = dn.longValue();
      } else if ( dn.isBoolean() && type == PropertyType.BOOL ) {
        def = dn.booleanValue();
      } else {
        c.fail( at + ".default doesn't fit its type" );
      }
    }
    if ( type == PropertyType.VFS_CONNECTION && ( secret || dn != null ) ) {
      c.fail( at + " is a vfs-connection: it holds a connection id, so it can't be secret or have a default" );
    }
    List<String> values = c.strings( n, "values", at + ".values", Pattern.compile( "^.{1,200}$" ), true );
    if ( type == PropertyType.ENUM && values.isEmpty() ) {
      c.fail( at + " is an enum and needs values" );
    }
    if ( type != null && type != PropertyType.ENUM && n.has( "values" ) ) {
      c.fail( at + " has values but is not an enum" );
    }
    if ( type == PropertyType.ENUM && def instanceof String s && !values.isEmpty() && !values.contains( s ) ) {
      c.fail( at + ".default is not one of its values" );
    }
    String group = c.text( n, "group", null, false );
    if ( group != null && !GROUPS.contains( group ) ) {
      c.fail( at + ".group must be basic, auth or advanced, not " + group );
    }
    ShowWhen showWhen = null;
    JsonNode sw = c.object( n, "showWhen" );
    if ( sw != null ) {
      c.only( sw, at + ".showWhen.", "property", "equals" );
      String other = c.text( sw, "property", PROPERTY_NAME, true );
      List<Object> equals = new ArrayList<>();
      JsonNode eq = sw.get( "equals" );
      if ( eq == null || !eq.isArray() || eq.isEmpty() ) {
        c.fail( at + ".showWhen.equals needs at least one value" );
      } else {
        for ( JsonNode e : eq ) {
          if ( e.isTextual() ) {
            equals.add( e.textValue() );
          } else if ( e.isIntegralNumber() ) {
            equals.add( e.longValue() );
          } else if ( e.isBoolean() ) {
            equals.add( e.booleanValue() );
          } else {
            c.fail( at + ".showWhen.equals holds text, whole numbers or true/false only" );
          }
        }
      }
      if ( other != null ) {
        showWhen = new ShowWhen( other, List.copyOf( equals ) );
      }
    }
    String help = c.text( n, "help", 0, 500, false );
    // CWBA-1061: the choices of a server-choice come from a server setting; checked against the id by the caller
    String choicesFrom = c.text( n, "choicesFrom", CHOICES_FROM, type == PropertyType.SERVER_CHOICE );
    if ( type != null && type != PropertyType.SERVER_CHOICE && n.has( "choicesFrom" ) ) {
      c.fail( at + " has choicesFrom but is not a server-choice" );
    }
    if ( type == PropertyType.SERVER_CHOICE && secret ) {
      c.fail( at + " is a server-choice: it holds a name the administrator lists, so it can't be secret" );
    }
    if ( type == PropertyType.SERVER_CHOICE && def instanceof String s && !ServerChoices.NAME.matcher( s ).matches() ) {
      c.fail( at + ".default isn't a name (letters, digits, _ and -, up to 40)" );
    }
    return new Property( pname, label, type, required, def, secret, values, group, showWhen, help, choicesFrom );
  }

  private static Driver driver( JsonCheck c, JsonNode d ) {
    c.only( d, "driver.", "source", "files", "accepted", "downloadUrl", "nativeCode", "name", "className", "licence",
      "licenceUrl" );
    String source = c.text( d, "source", null, true );
    Driver.Source src = null;
    if ( "bundled".equals( source ) ) {
      src = Driver.Source.BUNDLED;
    } else if ( "customer".equals( source ) ) {
      src = Driver.Source.CUSTOMER;
    } else if ( source != null ) {
      c.fail( "driver.source must be bundled or customer, not " + source );
    }
    List<String> files = c.strings( d, "files", "driver.files", DRIVER_FILE, true );
    if ( d.has( "files" ) && files.isEmpty() ) {
      c.fail( "driver.files needs at least one file name" );
    }
    VersionRange versions = null;
    List<String> sha = List.of();
    JsonNode a = c.object( d, "accepted" );
    if ( a != null ) {
      c.only( a, "driver.accepted.", "versions", "sha256" );
      versions = c.range( a, "versions", "driver.accepted.versions" );
      sha = c.strings( a, "sha256", "driver.accepted.sha256", SHA256, true );
      if ( a.has( "sha256" ) && sha.isEmpty() ) {
        c.fail( "driver.accepted.sha256 needs at least one checksum" );
      }
      if ( !a.has( "versions" ) && !a.has( "sha256" ) ) {
        c.fail( "driver.accepted needs versions, sha256 or both" );
      }
    }
    String url = c.text( d, "downloadUrl", HTTPS, false );
    if ( url != null && url.length() > 500 ) {
      c.fail( "driver.downloadUrl must be at most 500 characters long" );
    }
    if ( src == Driver.Source.CUSTOMER && ( files.isEmpty() || a == null ) ) {
      c.fail( "a customer-supplied driver needs driver.files and driver.accepted, so only known builds load" );
    }
    boolean nativeCode = bool( c, d, "nativeCode", "driver" );
    String name = c.text( d, "name", 1, 100, false );
    String className = c.text( d, "className", JAVA_CLASS, false );
    String licence = c.text( d, "licence", 1, 200, false );
    String licenceUrl = c.text( d, "licenceUrl", HTTPS, false );
    if ( licenceUrl != null && licenceUrl.length() > 500 ) {
      c.fail( "driver.licenceUrl must be at most 500 characters long" );
    }
    return new Driver( src, files, versions, sha, url, nativeCode, name, className, licence, licenceUrl );
  }

  private static void checkTemplate( JsonCheck c, String template, Map<String, Property> byName ) {
    String rest = PLACEHOLDER.matcher( template ).replaceAll( "" );
    if ( rest.contains( "{" ) || rest.contains( "}" ) ) {
      c.fail( "jdbc.urlTemplate has a { or } that is not part of a {property} placeholder" );
    }
    Matcher m = PLACEHOLDER.matcher( template );
    while ( m.find() ) {
      String p = m.group( 1 );
      Property prop = byName.get( p );
      if ( prop == null ) {
        c.fail( "jdbc.urlTemplate names {" + p + "}, which is not a property" );
      } else if ( prop.secret() ) {
        c.fail( "jdbc.urlTemplate names the secret property {" + p + "}; secrets go to the driver as connection "
          + "properties, never into the URL" );
      }
    }
  }

  private static <E extends Enum<E>> E enumValue( JsonCheck c, JsonNode n, String field, Class<E> type,
                                                  boolean required ) {
    String s = c.text( n, field, null, required );
    if ( s == null ) {
      return null;
    }
    for ( E e : type.getEnumConstants() ) {
      // JSON spells an underscore as a hyphen (vfs-connection)
      if ( e.name().toLowerCase( Locale.ROOT ).replace( '_', '-' ).equals( s ) ) {
        return e;
      }
    }
    c.fail( field + " has a value that isn't allowed: " + s );
    return null;
  }

  private static boolean bool( JsonCheck c, JsonNode n, String field, String at ) {
    JsonNode v = n.get( field );
    if ( v == null ) {
      return false;
    }
    if ( !v.isBoolean() ) {
      c.fail( at + "." + field + " must be true or false" );
      return false;
    }
    return v.booleanValue();
  }

  private static Integer integer( JsonCheck c, JsonNode n, String field, int max ) {
    JsonNode v = n.get( field );
    if ( v == null ) {
      return null;
    }
    if ( !v.isInt() || v.intValue() < 1 || v.intValue() > max ) {
      c.fail( "limits." + field + " must be a whole number from 1 to " + max );
      return null;
    }
    return v.intValue();
  }
}
