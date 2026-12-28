/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import com.crosswalkdata.helix.plugins.designer.OverlayFormat;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorReader;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;

/**
 * A plugin package ({@code <id>-<version>.hpk}) that has been read and checked: its layout, its manifest, and the
 * checksum of every file against {@code SHA256SUMS}. The signature over {@code SHA256SUMS} is checked separately
 * (CWBA-553). Nothing in a package is run; {@link #unpack} only writes files, and checks every checksum again while it
 * writes, so a package changed after it was read is refused.
 */
public final class PluginPackage implements Closeable {

  public static final String MANIFEST = "helix-plugin.json";
  public static final String SUMS = "SHA256SUMS";
  public static final String SIGNATURE = "SHA256SUMS.sig";
  public static final String SBOM = "sbom.json";
  public static final String SERVER = "server";
  public static final String PDI = "pdi";

  private static final Set<String> TOP_FILES = Set.of( MANIFEST, SUMS, SIGNATURE, SBOM );
  private static final Pattern SUM_LINE = Pattern.compile( "^([0-9a-f]{64})  (\\S(?:.*\\S)?)$" );
  private static final Pattern SEGMENT = Pattern.compile( "^[^/\\\\:*?\"<>|\\x00-\\x1f]+$" );

  private final Path file;
  private final ZipFile zip;
  private final Limits limits;
  private final Manifest manifest;
  private final List<ConnectorDescriptor> connectors;
  private final List<String> overlayWarnings;
  private final Map<String, String> sums;
  private final byte[] sumsBytes;
  private final byte[] signature;
  private final String sha256;

  private PluginPackage( Path file, ZipFile zip, Limits limits, Manifest manifest, Map<String, String> sums,
                         byte[] sumsBytes, byte[] signature, String sha256, List<ConnectorDescriptor> connectors,
                         List<String> overlayWarnings ) {
    this.connectors = connectors;
    this.overlayWarnings = overlayWarnings;
    this.file = file;
    this.zip = zip;
    this.limits = limits;
    this.manifest = manifest;
    this.sums = sums;
    this.sumsBytes = sumsBytes;
    this.signature = signature;
    this.sha256 = sha256;
  }

  public static PluginPackage open( Path file ) throws PackageRefusedException {
    return open( file, file.getFileName().toString(), Limits.DEFAULT );
  }

  /**
   * Reads and checks a package.
   *
   * @param file     the package
   * @param fileName its name as given (an upload is stored under another name); must be {@code <id>-<version>.hpk}
   * @param limits   size limits
   */
  public static PluginPackage open( Path file, String fileName, Limits limits ) throws PackageRefusedException {
    long size;
    try {
      size = Files.size( file );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, fileName + " can't be read: " + e.getMessage() );
    }
    if ( size > limits.packageBytes() ) {
      throw new PackageRefusedException( Reason.TOO_LARGE,
        fileName + " is " + mb( size ) + ", more than the " + mb( limits.packageBytes() ) + " a package may be" );
    }
    String fileSha;
    try ( InputStream in = Files.newInputStream( file ) ) {
      fileSha = sha256( in );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, fileName + " can't be read: " + e.getMessage() );
    }
    ZipFile zip;
    try {
      zip = new ZipFile( file.toFile(), StandardCharsets.UTF_8 );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, fileName + " is not a plugin package (not a zip file)" );
    }
    try {
      return check( file, fileName, zip, limits, fileSha );
    } catch ( PackageRefusedException | RuntimeException e ) {
      closeQuietly( zip );
      throw e;
    }
  }

  private static PluginPackage check( Path file, String fileName, ZipFile zip, Limits limits, String fileSha )
    throws PackageRefusedException {
    // 1. entries: names, count, declared sizes
    Map<String, ZipEntry> files = new LinkedHashMap<>();
    Set<String> folded = new HashSet<>();
    int count = 0;
    long declared = 0;
    for ( Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
      ZipEntry e = en.nextElement();
      if ( ++count > limits.entries() ) {
        throw new PackageRefusedException( Reason.TOO_LARGE,
          fileName + " has more than " + limits.entries() + " entries" );
      }
      String name = e.getName();
      String path = e.isDirectory() ? name.substring( 0, name.length() - 1 ) : name;
      Optional<String> why = unsafe( path );
      if ( why.isPresent() ) {
        throw new PackageRefusedException( Reason.UNSAFE_PATH, name + " is not a safe name in a package: "
          + why.get() );
      }
      if ( !folded.add( path.toLowerCase( Locale.ROOT ) ) ) {
        throw new PackageRefusedException( Reason.UNSAFE_PATH,
          fileName + " has " + name + " twice (names that differ only in case count as the same)" );
      }
      String top = path.contains( "/" ) ? path.substring( 0, path.indexOf( '/' ) ) : path;
      boolean folderPart = top.equals( SERVER ) || top.equals( PDI );
      if ( !( folderPart || ( !e.isDirectory() && !path.contains( "/" ) && TOP_FILES.contains( path ) ) ) ) {
        throw new PackageRefusedException( Reason.NOT_A_PACKAGE,
          fileName + " has " + name + " at the top level; a package holds only helix-plugin.json, server/, pdi/, "
            + "SHA256SUMS, SHA256SUMS.sig and sbom.json" );
      }
      if ( !e.isDirectory() ) {
        if ( e.getSize() > limits.fileBytes() ) {
          throw new PackageRefusedException( Reason.TOO_LARGE, name + " is " + mb( e.getSize() )
            + " unpacked, more than the " + mb( limits.fileBytes() ) + " one file may be" );
        }
        declared += Math.max( 0, e.getSize() );
        files.put( path, e );
      }
    }
    if ( declared > limits.unpackedBytes() ) {
      throw new PackageRefusedException( Reason.TOO_LARGE, fileName + " unpacks to " + mb( declared )
        + ", more than the " + mb( limits.unpackedBytes() ) + " a package may" );
    }
    for ( String required : List.of( MANIFEST, SUMS, SBOM ) ) {
      if ( !files.containsKey( required ) ) {
        throw new PackageRefusedException( Reason.NOT_A_PACKAGE, fileName + " has no " + required );
      }
    }

    // 2. the manifest, and what it says against the file name and the layout
    Manifest manifest;
    try ( InputStream in = zip.getInputStream( files.get( MANIFEST ) ) ) {
      manifest = ManifestReader.read( in );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "helix-plugin.json can't be read: " + e.getMessage() );
    }
    if ( !fileName.equals( manifest.packageFileName() ) ) {
      throw new PackageRefusedException( Reason.WRONG_ID, fileName + " holds " + manifest.id() + " "
        + manifest.version() + ", so it must be named " + manifest.packageFileName() );
    }
    boolean hasServer = files.keySet().stream().anyMatch( p -> p.startsWith( SERVER + "/" ) );
    boolean hasPdi = files.keySet().stream().anyMatch( p -> p.startsWith( PDI + "/" ) );
    Manifest.Kind kind = manifest.kind();
    if ( kind.hasServerPart() && !hasServer ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "a " + kind.json() + " plugin needs files in server/" );
    }
    if ( kind.hasPdiPart() && !hasPdi ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "a " + kind.json() + " plugin needs files in pdi/" );
    }
    if ( kind == Manifest.Kind.PDI && hasServer || kind == Manifest.Kind.SERVER && hasPdi ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "a " + kind.json() + " plugin can't have "
        + ( hasServer ? "server/" : "pdi/" ) + "; make it kind both" );
    }

    // 3. SHA256SUMS lists exactly the other files, with their checksums
    byte[] sumsBytes = read( zip, files.get( SUMS ), 4L << 20, SUMS );
    Map<String, String> sums = parseSums( sumsBytes );
    List<Refusal> bad = new ArrayList<>();
    for ( String path : files.keySet() ) {
      if ( !path.equals( SUMS ) && !path.equals( SIGNATURE ) && !sums.containsKey( path ) ) {
        bad.add( new Refusal( Reason.BAD_CHECKSUM, path + " is not listed in SHA256SUMS" ) );
      }
    }
    for ( String path : sums.keySet() ) {
      if ( !files.containsKey( path ) ) {
        bad.add( new Refusal( Reason.BAD_CHECKSUM, "SHA256SUMS lists " + path + ", which is not in the package" ) );
      }
    }
    long total = 0;
    for ( Map.Entry<String, String> s : sums.entrySet() ) {
      ZipEntry e = files.get( s.getKey() );
      if ( e == null ) {
        continue;
      }
      try ( InputStream in = new Bounded( zip.getInputStream( e ), limits.fileBytes(), s.getKey() ) ) {
        Bounded b = (Bounded) in;
        String actual = sha256( b );
        total += b.count;
        if ( !actual.equals( s.getValue() ) ) {
          bad.add( new Refusal( Reason.BAD_CHECKSUM, s.getKey() + " does not match its checksum in SHA256SUMS" ) );
        }
      } catch ( TooLarge t ) {
        throw new PackageRefusedException( Reason.TOO_LARGE, t.getMessage() );
      } catch ( IOException ex ) {
        throw new PackageRefusedException( Reason.NOT_A_PACKAGE, s.getKey() + " can't be read: " + ex.getMessage() );
      }
      if ( total > limits.unpackedBytes() ) {
        throw new PackageRefusedException( Reason.TOO_LARGE, fileName + " unpacks to more than "
          + mb( limits.unpackedBytes() ) );
      }
    }
    if ( !bad.isEmpty() ) {
      throw new PackageRefusedException( bad );
    }
    // 4. connectors (CWBA-617): exactly the declared ones, each with a valid connector.json in its own folder
    List<ConnectorDescriptor> connectors = connectors( zip, files, manifest );
    // 5. designer overlays (CWDI-507): each declared one is in a jar of pdi/ and is an overlay this version reads
    List<String> overlayWarnings = designerOverlays( zip, files, manifest, limits );
    byte[] signature = files.containsKey( SIGNATURE ) ? read( zip, files.get( SIGNATURE ), 64 << 10, SIGNATURE ) : null;
    return new PluginPackage( file, zip, limits, manifest, Collections.unmodifiableMap( sums ), sumsBytes, signature,
      fileSha, connectors, overlayWarnings );
  }

  /** Where connectors sit in a package: {@code server/connectors/}. */
  public static final String CONNECTORS = SERVER + "/" + ConnectorDescriptor.FOLDER + "/";

  /**
   * The connectors in the package: {@code provides.connectors} must name exactly the folders under
   * {@code server/connectors/}, each holding a {@code connector.json} whose id is its folder name, nothing but that
   * file, {@code icon.svg} and the {@code lib/} and {@code licenses/} folders, and, for a bundled JDBC driver, at least
   * one jar in {@code lib/}.
   */
  private static List<ConnectorDescriptor> connectors( ZipFile zip, Map<String, ZipEntry> files, Manifest manifest )
    throws PackageRefusedException {
    List<String> declared = manifest.provides().connectors();
    Set<String> folders = new java.util.TreeSet<>();
    List<Refusal> bad = new ArrayList<>();
    for ( String path : files.keySet() ) {
      if ( !path.startsWith( CONNECTORS ) ) {
        continue;
      }
      String rest = path.substring( CONNECTORS.length() );
      int slash = rest.indexOf( '/' );
      if ( slash < 0 ) {
        bad.add( new Refusal( Reason.NOT_A_PACKAGE, path + " must be inside a connector's folder, "
          + CONNECTORS + "<id>/" ) );
        continue;
      }
      folders.add( rest.substring( 0, slash ) );
      String inside = rest.substring( slash + 1 );
      boolean allowed = inside.equals( ConnectorDescriptor.FILE ) || inside.equals( "icon.svg" )
        || inside.startsWith( ConnectorDescriptor.LIB + "/" ) && !inside.substring( 4 ).contains( "/" )
        || inside.startsWith( "licenses/" );
      if ( !allowed ) {
        bad.add( new Refusal( Reason.NOT_A_PACKAGE, path + " is not allowed in a connector's folder (connector.json, "
          + "icon.svg, lib/*.jar and licenses/ only)" ) );
      } else if ( inside.startsWith( ConnectorDescriptor.LIB + "/" ) && !inside.endsWith( ".jar" ) ) {
        bad.add( new Refusal( Reason.NOT_A_PACKAGE, path + ": a connector's lib/ holds only .jar files" ) );
      }
    }
    for ( String f : folders ) {
      if ( !declared.contains( f ) ) {
        bad.add( new Refusal( Reason.BAD_MANIFEST, CONNECTORS + f + "/ is not named in provides.connectors" ) );
      }
    }
    List<ConnectorDescriptor> out = new ArrayList<>();
    for ( String id : declared ) {
      String at = CONNECTORS + id + "/" + ConnectorDescriptor.FILE;
      ZipEntry e = files.get( at );
      if ( e == null ) {
        bad.add( new Refusal( Reason.BAD_MANIFEST, "provides.connectors names " + id + ", but " + at
          + " is missing" ) );
        continue;
      }
      try ( InputStream in = zip.getInputStream( e ) ) {
        ConnectorDescriptor d = ConnectorReader.read( in, at );
        if ( !id.equals( d.id() ) ) {
          bad.add( new Refusal( Reason.WRONG_ID, at + " has id " + d.id() + "; it must be its folder name, " + id ) );
        }
        String lib = CONNECTORS + id + "/" + ConnectorDescriptor.LIB + "/";
        boolean hasJar = files.keySet().stream().anyMatch( p -> p.startsWith( lib ) && p.endsWith( ".jar" ) );
        if ( d.driver().source() == ConnectorDescriptor.Driver.Source.BUNDLED && !hasJar ) {
          bad.add( new Refusal( Reason.NOT_A_PACKAGE, "connector " + id + " bundles its driver but " + lib
            + " holds no jar" ) );
        }
        out.add( d );
      } catch ( PackageRefusedException r ) {
        bad.addAll( r.refusals() );
      } catch ( IOException x ) {
        bad.add( new Refusal( Reason.NOT_A_PACKAGE, at + " can't be read: " + x.getMessage() ) );
      }
    }
    if ( !bad.isEmpty() ) {
      throw new PackageRefusedException( bad );
    }
    return List.copyOf( out );
  }

  /**
   * The Pipeline Designer overlays the manifest declares (CWDI-507): each must be in a jar of the {@code pdi/} part
   * and be an overlay this version reads ({@link OverlayFormat#check}). Returns the warnings: what the designer will
   * leave out of them, an overlay found in more than one jar, and overlays in those jars the manifest doesn't declare.
   * Only the jars are read, and only when the manifest declares an overlay.
   */
  private static List<String> designerOverlays( ZipFile zip, Map<String, ZipEntry> files, Manifest manifest,
                                                Limits limits ) throws PackageRefusedException {
    List<Manifest.DesignerOverlay> declared = manifest.provides().designerOverlays();
    if ( declared.isEmpty() ) {
      return List.of();
    }
    Map<String, Manifest.DesignerOverlay> wanted = new TreeMap<>();
    declared.forEach( o -> wanted.put( o.path(), o ) );
    Map<String, List<String>> foundIn = new TreeMap<>();
    List<String> warnings = new ArrayList<>();
    List<Refusal> bad = new ArrayList<>();
    for ( Map.Entry<String, ZipEntry> f : files.entrySet() ) {
      String jar = f.getKey();
      if ( !jar.startsWith( PDI + "/" ) || !jar.endsWith( ".jar" ) ) {
        continue;
      }
      try ( java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(
        new Bounded( zip.getInputStream( f.getValue() ), limits.fileBytes(), jar ), StandardCharsets.UTF_8 ) ) {
        for ( ZipEntry e; ( e = in.getNextEntry() ) != null; ) {
          String name = e.getName();
          if ( e.isDirectory() || !name.startsWith( OverlayFormat.FOLDER ) || !name.endsWith( ".json" ) ) {
            continue;
          }
          String where = jar + "!/" + name;
          if ( !wanted.containsKey( name ) ) {
            warnings.add( where + " isn't listed in provides.designerOverlays, so it wasn't checked" );
            continue;
          }
          foundIn.computeIfAbsent( name, k -> new ArrayList<>() ).add( jar );
          byte[] bytes = in.readNBytes( OverlayFormat.MAX_BYTES + 1 );
          try {
            warnings.addAll( OverlayFormat.check( bytes, where ) );
          } catch ( PackageRefusedException r ) {
            bad.addAll( r.refusals() );
          }
        }
      } catch ( TooLarge t ) {
        throw new PackageRefusedException( Reason.TOO_LARGE, t.getMessage() );
      } catch ( IOException | IllegalArgumentException x ) {
        bad.add( new Refusal( Reason.NOT_A_PACKAGE, jar + " can't be read as a jar: " + x.getMessage() ) );
      }
    }
    for ( Map.Entry<String, Manifest.DesignerOverlay> w : wanted.entrySet() ) {
      List<String> jars = foundIn.get( w.getKey() );
      Manifest.DesignerOverlay o = w.getValue();
      if ( jars == null ) {
        bad.add( new Refusal( Reason.BAD_MANIFEST, "provides.designerOverlays names the " + o.kind().key() + " "
          + o.id() + ", but no jar in " + PDI + "/ holds " + w.getKey() ) );
      } else if ( jars.size() > 1 ) {
        warnings.add( w.getKey() + " is in more than one jar (" + String.join( ", ", jars ) + "); Kettle may load "
          + "any of them" );
      }
    }
    if ( !bad.isEmpty() ) {
      throw new PackageRefusedException( bad );
    }
    return List.copyOf( warnings );
  }

  /**
   * The warnings from checking the package's designer overlays (CWDI-507): what the designer will leave out of them.
   * Empty when it declares none or they're all known.
   */
  public List<String> overlayWarnings() {
    return overlayWarnings;
  }

  /** The connectors the package carries (CWBA-617), checked; empty for a package without connectors. */
  public List<ConnectorDescriptor> connectors() {
    return connectors;
  }

  /** Why a path inside a package isn't safe, if it isn't. */
  static Optional<String> unsafe( String path ) {
    if ( path.isEmpty() ) {
      return Optional.of( "empty name" );
    }
    if ( path.startsWith( "/" ) || path.contains( "\\" ) || path.matches( "^[A-Za-z]:.*" ) ) {
      return Optional.of( "an absolute path or a backslash" );
    }
    for ( String segment : path.split( "/", -1 ) ) {
      if ( segment.isEmpty() || segment.equals( "." ) || segment.equals( ".." ) ) {
        return Optional.of( "an empty, '.' or '..' part" );
      }
      if ( !SEGMENT.matcher( segment ).matches() ) {
        return Optional.of( "a character that isn't allowed in a file name" );
      }
    }
    return Optional.empty();
  }

  private static Map<String, String> parseSums( byte[] bytes ) throws PackageRefusedException {
    Map<String, String> sums = new TreeMap<>();
    String text = new String( bytes, StandardCharsets.UTF_8 );
    int n = 0;
    for ( String line : text.split( "\n", -1 ) ) {
      n++;
      if ( line.isEmpty() ) {
        continue;
      }
      Matcher m = SUM_LINE.matcher( line );
      if ( !m.matches() ) {
        throw new PackageRefusedException( Reason.BAD_CHECKSUM, "SHA256SUMS line " + n + " is not '<sha256>  <path>'" );
      }
      if ( sums.put( m.group( 2 ), m.group( 1 ) ) != null ) {
        throw new PackageRefusedException( Reason.BAD_CHECKSUM, "SHA256SUMS lists " + m.group( 2 ) + " twice" );
      }
      if ( m.group( 2 ).equals( SUMS ) || m.group( 2 ).equals( SIGNATURE ) ) {
        throw new PackageRefusedException( Reason.BAD_CHECKSUM, "SHA256SUMS must not list " + m.group( 2 ) );
      }
    }
    return sums;
  }

  public Manifest manifest() {
    return manifest;
  }

  /** The package file's own SHA-256, recorded in the install history. */
  public String sha256() {
    return sha256;
  }

  public Path file() {
    return file;
  }

  /** The exact bytes of SHA256SUMS: what the signature signs. */
  public byte[] sha256sums() {
    return sumsBytes.clone();
  }

  /** The detached signature over SHA256SUMS, if the package has one. */
  public Optional<byte[]> signature() {
    return Optional.ofNullable( signature ).map( byte[]::clone );
  }

  /** Path inside the package to SHA-256, for every file the package lists. */
  public Map<String, String> checksums() {
    return sums;
  }

  public boolean hasPart( String part ) {
    return sums.keySet().stream().anyMatch( p -> p.startsWith( part + "/" ) );
  }

  /**
   * Writes one part ({@link #SERVER} or {@link #PDI}) into {@code target}, which must not exist yet. Every file's
   * checksum is checked again while it is written; on any problem nothing is left behind.
   */
  public void unpack( String part, Path target ) throws PackageRefusedException, IOException {
    if ( !part.equals( SERVER ) && !part.equals( PDI ) ) {
      throw new IllegalArgumentException( "part must be server or pdi" );
    }
    if ( Files.exists( target ) ) {
      throw new IOException( target + " already exists" );
    }
    Path root = target.toAbsolutePath().normalize();
    Path parent = root.getParent();
    Files.createDirectories( parent );
    Path work = Files.createTempDirectory( parent, "." + root.getFileName() + ".unpack-" );
    try {
      String prefix = part + "/";
      long total = 0;
      Map<String, ZipEntry> folders = new HashMap<>();
      for ( Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
        ZipEntry e = en.nextElement();
        if ( e.isDirectory() && e.getName().startsWith( prefix ) && e.getName().length() > prefix.length() ) {
          folders.put( e.getName(), e );
        }
      }
      for ( String folder : folders.keySet() ) {
        Files.createDirectories( inside( work, folder.substring( prefix.length(), folder.length() - 1 ) ) );
      }
      for ( Map.Entry<String, String> s : sums.entrySet() ) {
        if ( !s.getKey().startsWith( prefix ) ) {
          continue;
        }
        ZipEntry e = zip.getEntry( s.getKey() );
        if ( e == null || e.isDirectory() ) {
          throw new PackageRefusedException( Reason.BAD_CHECKSUM, s.getKey() + " is no longer in the package" );
        }
        Path out = inside( work, s.getKey().substring( prefix.length() ) );
        Files.createDirectories( out.getParent() );
        MessageDigest md = digest();
        try ( InputStream in = new DigestInputStream( new Bounded( zip.getInputStream( e ), limits.fileBytes(),
          s.getKey() ), md ); OutputStream o = Files.newOutputStream( out ) ) {
          total += in.transferTo( o );
        } catch ( TooLarge t ) {
          throw new PackageRefusedException( Reason.TOO_LARGE, t.getMessage() );
        }
        if ( !HexFormat.of().formatHex( md.digest() ).equals( s.getValue() ) ) {
          throw new PackageRefusedException( Reason.BAD_CHECKSUM, s.getKey()
            + " changed after the package was checked" );
        }
        if ( total > limits.unpackedBytes() ) {
          throw new PackageRefusedException( Reason.TOO_LARGE, "the package unpacks to more than "
            + mb( limits.unpackedBytes() ) );
        }
      }
      Files.move( work, root, StandardCopyOption.ATOMIC_MOVE );
    } catch ( PackageRefusedException | IOException | RuntimeException e ) {
      deleteTree( work );
      throw e;
    }
  }

  /** {@code base/relative}, refused unless it stays inside base. */
  private static Path inside( Path base, String relative ) throws PackageRefusedException {
    Optional<String> why = unsafe( relative );
    Path p = base.resolve( relative ).normalize();
    if ( why.isPresent() || !p.startsWith( base ) || p.equals( base ) ) {
      throw new PackageRefusedException( Reason.UNSAFE_PATH, relative + " would be written outside its folder" );
    }
    return p;
  }

  static void deleteTree( Path p ) throws IOException {
    if ( !Files.exists( p ) ) {
      return;
    }
    try ( Stream<Path> w = Files.walk( p ) ) {
      for ( Path q : (Iterable<Path>) w.sorted( Collections.reverseOrder() )::iterator ) {
        Files.deleteIfExists( q );
      }
    }
  }

  @Override
  public void close() throws IOException {
    zip.close();
  }

  private static byte[] read( ZipFile zip, ZipEntry e, long max, String name ) throws PackageRefusedException {
    try ( InputStream in = zip.getInputStream( e ) ) {
      byte[] b = in.readNBytes( (int) max + 1 );
      if ( b.length > max ) {
        throw new PackageRefusedException( Reason.TOO_LARGE, name + " is larger than " + max + " bytes" );
      }
      return b;
    } catch ( ZipException ex ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, name + " can't be read: " + ex.getMessage() );
    } catch ( IOException ex ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, name + " can't be read: " + ex.getMessage() );
    }
  }

  static MessageDigest digest() {
    try {
      return MessageDigest.getInstance( "SHA-256" );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  static String sha256( InputStream in ) throws IOException {
    MessageDigest md = digest();
    byte[] buf = new byte[ 65536 ];
    for ( int n; ( n = in.read( buf ) ) > 0; ) {
      md.update( buf, 0, n );
    }
    return HexFormat.of().formatHex( md.digest() );
  }

  /** SHA-256 of some bytes, as lower-case hex. */
  public static String sha256( byte[] bytes ) {
    try {
      return sha256( new ByteArrayInputStream( bytes ) );
    } catch ( IOException e ) {
      throw new IllegalStateException( e );
    }
  }

  private static String mb( long bytes ) {
    return ( bytes + ( 1 << 20 ) - 1 ) / ( 1 << 20 ) + " MB";
  }

  private static void closeQuietly( ZipFile z ) {
    try {
      z.close();
    } catch ( IOException ignored ) {
      // already failing
    }
  }

  private static final class TooLarge extends IOException {
    TooLarge( String m ) {
      super( m );
    }
  }

  /** Counts what is read and stops at a limit, whatever size the zip entry claims. */
  private static final class Bounded extends java.io.FilterInputStream {
    final long max;
    final String name;
    long count;

    Bounded( InputStream in, long max, String name ) {
      super( in );
      this.max = max;
      this.name = name;
    }

    @Override
    public int read() throws IOException {
      int b = super.read();
      if ( b >= 0 ) {
        add( 1 );
      }
      return b;
    }

    @Override
    public int read( byte[] b, int off, int len ) throws IOException {
      int n = super.read( b, off, len );
      if ( n > 0 ) {
        add( n );
      }
      return n;
    }

    private void add( long n ) throws TooLarge {
      count += n;
      if ( count > max ) {
        throw new TooLarge( name + " unpacks to more than " + mb( max ) );
      }
    }
  }
}
