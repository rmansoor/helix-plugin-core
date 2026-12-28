/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Driver;

/**
 * Drivers the customer supplies (CWBA-623), for connectors whose driver may not be bundled. The administrator puts the
 * jar in {@code system/connector-drivers/<connector-id>/}, outside the signed connector package, or uploads it there.
 * A jar is used only when its name matches one of the descriptor's {@code driver.files} and it is one of the accepted
 * builds: its SHA-256 is in {@code driver.accepted.sha256}, or the version in its manifest is in
 * {@code driver.accepted.versions}. Drivers are checked every time the connectors load, so a driver survives a
 * connector upgrade while the new descriptor still accepts it. The server never downloads a driver.
 */
public final class CustomerDrivers {

  /** The folder of customer-supplied drivers, in {@code pentaho-solutions/system}. */
  public static final String FOLDER = "connector-drivers";

  /** The largest driver jar accepted: the biggest vendor drivers with their dependencies are well under this. */
  public static final long MAX_BYTES = 256L * 1024 * 1024;

  private static final Pattern SAFE_NAME = Pattern.compile( "^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.jar$" );
  private static final Pattern VERSION = Pattern.compile( "^\\s*v?(\\d+(?:\\.\\d+){0,3})" );
  private static final Attributes.Name BUNDLE_VERSION = new Attributes.Name( "Bundle-Version" );

  /**
   * Packages the platform provides: a driver jar that carries classes of one of them is refused (CWBA-772), so a
   * supplied jar can't stand in for the platform's own classes.
   */
  public static final List<String> PLATFORM_PACKAGES = List.of( "java/", "javax/", "jakarta/", "org/pentaho/",
    "org/springframework/", "org/slf4j/", "org/apache/logging/" );

  private CustomerDrivers() {
  }

  /** Whether a jar may be used, and why not. */
  public sealed interface Verdict permits Accepted, Refused {
    String fileName();
  }

  /** The jar is one of the accepted builds: by its checksum, or by its version (null when the checksum decided). */
  public record Accepted( String fileName, String sha256, String version ) implements Verdict { }

  /** The jar is not used; {@code reason} is for the administrator and never holds the jar's content. */
  public record Refused( String fileName, String reason ) implements Verdict { }

  /** What a connector's drivers folder holds: the jars to load, the ones refused, and expected files not there. */
  public record Found( List<Accepted> accepted, List<Refused> refused, List<String> missing, List<Path> jars ) {
    /** True when every expected file is there and accepted. */
    public boolean ready() {
      return missing.isEmpty() && !jars.isEmpty();
    }

    /** Why the connector can't load yet, for the administrator. */
    public String reason() {
      List<String> parts = new ArrayList<>();
      if ( !missing.isEmpty() ) {
        parts.add( "waiting for its driver (" + String.join( ", ", missing ) + ")" );
      }
      for ( Refused r : refused ) {
        parts.add( r.fileName() + " is not used: " + r.reason() );
      }
      return String.join( "; ", parts );
    }
  }

  /** The folder for connector {@code connectorId}'s driver files under {@code driversRoot}. */
  public static Path folder( Path driversRoot, String connectorId ) {
    Path f = driversRoot.resolve( connectorId ).normalize();
    if ( !f.getParent().equals( driversRoot.normalize() ) ) {
      throw new IllegalArgumentException( "not a connector id: " + connectorId );
    }
    return f;
  }

  /** Whether {@code fileName} is one of the files the connector's driver is made of. */
  public static boolean expected( Driver driver, String fileName ) {
    return fileName != null && SAFE_NAME.matcher( fileName ).matches()
      && driver.files().stream().anyMatch( p -> glob( p ).matcher( fileName ).matches() );
  }

  /**
   * Checks one jar against the descriptor's accepted builds. The jar is read, never loaded: no class in it runs.
   */
  public static Verdict check( Driver driver, String fileName, Path jar ) {
    if ( driver.source() != Driver.Source.CUSTOMER ) {
      return new Refused( fileName, "this connector carries its own driver" );
    }
    if ( !expected( driver, fileName ) ) {
      return new Refused( fileName, "the connector expects " + String.join( " or ", driver.files() ) );
    }
    try {
      if ( !Files.isRegularFile( jar, LinkOption.NOFOLLOW_LINKS ) ) {
        return new Refused( fileName, "not a file" );
      }
      if ( Files.size( jar ) > MAX_BYTES ) {
        return new Refused( fileName, "larger than " + ( MAX_BYTES / ( 1024 * 1024 ) ) + " MB" );
      }
      String sha = sha256( jar );
      String version;
      try ( JarFile j = new JarFile( jar.toFile(), true ) ) {
        version = version( j.getManifest() );
        String content = content( j, driver.files().size() == 1 ? driver.className() : null );
        if ( content != null ) {
          return new Refused( fileName, content );
        }
      } catch ( SecurityException e ) {
        return new Refused( fileName, "the jar's signature doesn't match its contents" );
      } catch ( IOException e ) {
        return new Refused( fileName, "not a jar file" );
      }
      if ( driver.acceptedSha256().contains( sha ) ) {
        return new Accepted( fileName, sha, null );
      }
      if ( driver.acceptedVersions() != null ) {
        if ( version == null ) {
          return new Refused( fileName, "its manifest gives no version and its checksum (" + sha
            + ") is not one of the accepted builds" );
        }
        boolean inRange;
        try {
          inRange = driver.acceptedVersions().contains( version );
        } catch ( IllegalArgumentException e ) {
          // a manifest version the range can't compare, such as Teradata's 20.00.00.62 (leading zeros): refused, not an error
          return new Refused( fileName, "its manifest version (" + version + ") is not one this check can compare with"
            + " the accepted versions, and its checksum (" + sha + ") is not one of the accepted builds" );
        }
        if ( inRange ) {
          return new Accepted( fileName, sha, version );
        }
        return new Refused( fileName, "version " + version + " is not one the connector accepts ("
          + driver.acceptedVersions() + ")" );
      }
      return new Refused( fileName, "its checksum (" + sha + ") is not one of the accepted builds" );
    } catch ( IOException e ) {
      return new Refused( fileName, "can't be read" );
    }
  }

  /**
   * Reads every entry of {@code j} (a signed jar's signatures are checked while its entries are read): why the jar is
   * refused, or null. {@code className}, when given, must be one of its classes.
   */
  static String content( JarFile j, String className ) throws IOException {
    String want = className == null ? null : className.replace( '.', '/' ) + ".class";
    boolean found = false;
    byte[] buf = new byte[ 64 * 1024 ];
    for ( java.util.Enumeration<java.util.jar.JarEntry> e = j.entries(); e.hasMoreElements(); ) {
      java.util.jar.JarEntry entry = e.nextElement();
      String name = entry.getName();
      if ( name.startsWith( "META-INF/versions/" ) ) {
        int at = name.indexOf( '/', "META-INF/versions/".length() );
        name = at < 0 ? name : name.substring( at + 1 );
      }
      if ( name.endsWith( ".class" ) ) {
        for ( String p : PLATFORM_PACKAGES ) {
          if ( name.startsWith( p ) ) {
            return "the jar carries classes of " + p.substring( 0, p.length() - 1 ).replace( '/', '.' )
              + ", which Helix provides";
          }
        }
      }
      found |= name.equals( want );
      if ( !entry.isDirectory() ) {
        try ( InputStream in = j.getInputStream( entry ) ) {
          while ( in.read( buf ) > 0 ) {
            // reading the entry makes JarFile check it against the jar's signature, when it has one
          }
        }
      }
    }
    return want == null || found ? null : "the jar has no " + className;
  }

  /** Checks every jar in the connector's drivers folder. */
  public static Found find( ConnectorDescriptor descriptor, Path driversRoot ) throws IOException {
    Driver driver = descriptor.driver();
    List<Accepted> accepted = new ArrayList<>();
    List<Refused> refused = new ArrayList<>();
    List<Path> jars = new ArrayList<>();
    Path dir = driversRoot == null ? null : folder( driversRoot, descriptor.id() );
    List<Path> files = new ArrayList<>();
    if ( dir != null && Files.isDirectory( dir, LinkOption.NOFOLLOW_LINKS ) ) {
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( dir, "*.jar" ) ) {
        s.forEach( files::add );
      }
    }
    Collections.sort( files );
    for ( Path p : files ) {
      Verdict v = check( driver, p.getFileName().toString(), p );
      if ( v instanceof Accepted a ) {
        accepted.add( a );
        jars.add( p );
      } else {
        refused.add( (Refused) v );
      }
    }
    if ( dir != null ) {
      // jars put in the folder by hand that failed the checks were moved aside at start-up, with their reason
      Path aside = dir.resolve( DriverStore.REFUSED );
      for ( String name : DriverStore.jarNames( aside ) ) {
        Path why = aside.resolve( name + ".reason.txt" );
        String reason = Files.isRegularFile( why, LinkOption.NOFOLLOW_LINKS )
          ? Files.readString( why ).strip() : "refused";
        refused.add( new Refused( name, reason ) );
      }
    }
    List<String> missing = new ArrayList<>();
    for ( String pattern : driver.files() ) {
      Pattern g = glob( pattern );
      if ( accepted.stream().noneMatch( a -> g.matcher( a.fileName() ).matches() ) ) {
        missing.add( pattern );
      }
    }
    if ( missing.isEmpty() && driver.className() != null && driver.files().size() > 1 && !hasClass( jars,
      driver.className() ) ) {
      missing.add( driver.className() );
    }
    return new Found( List.copyOf( accepted ), List.copyOf( refused ), List.copyOf( missing ), List.copyOf( jars ) );
  }

  private static boolean hasClass( List<Path> jars, String className ) throws IOException {
    String want = className.replace( '.', '/' ) + ".class";
    for ( Path p : jars ) {
      try ( JarFile j = new JarFile( p.toFile(), false ) ) {
        if ( j.getEntry( want ) != null ) {
          return true;
        }
      }
    }
    return false;
  }

  /** The SHA-256 of a file, in lower-case hex. */
  public static String sha256( Path file ) throws IOException {
    try ( InputStream in = Files.newInputStream( file ) ) {
      MessageDigest md = MessageDigest.getInstance( "SHA-256" );
      byte[] buf = new byte[ 64 * 1024 ];
      for ( int n; ( n = in.read( buf ) ) > 0; ) {
        md.update( buf, 0, n );
      }
      return HexFormat.of().formatHex( md.digest() );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  /** The build's version from its manifest, as up to four numbers; null when it gives none. */
  static String version( Manifest m ) {
    if ( m == null ) {
      return null;
    }
    Attributes a = m.getMainAttributes();
    for ( Object key : List.of( Attributes.Name.IMPLEMENTATION_VERSION, BUNDLE_VERSION,
      Attributes.Name.SPECIFICATION_VERSION ) ) {
      String v = a.getValue( (Attributes.Name) key );
      if ( v != null ) {
        Matcher match = VERSION.matcher( v );
        if ( match.find() ) {
          return match.group( 1 );
        }
      }
    }
    return null;
  }

  private static Pattern glob( String pattern ) {
    StringBuilder b = new StringBuilder( "^" );
    String[] parts = pattern.split( "\\*", -1 );
    for ( int i = 0; i < parts.length; i++ ) {
      if ( i > 0 ) {
        b.append( "[A-Za-z0-9._-]*" );
      }
      if ( !parts[ i ].isEmpty() ) {
        b.append( Pattern.quote( parts[ i ] ) );
      }
    }
    return Pattern.compile( b.append( '$' ).toString() );
  }
}
