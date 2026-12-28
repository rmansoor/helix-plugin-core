/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;

/**
 * Builds a plugin package ({@code <id>-<version>.hpk}) from a manifest, the folders of its parts and its software bill
 * of materials. It writes {@code SHA256SUMS} and lays the zip out as docs/package-format.md describes, then reads the
 * result back with {@link PluginPackage#open}, so a package it writes is one every reader accepts. It does not sign:
 * the {@code sign-hpk} action adds {@code SHA256SUMS.sig} afterwards.
 *
 * <p>The output is reproducible: entries are sorted by path, every entry has the same fixed time and no extra fields,
 * and the manifest is written in one fixed layout. The same input built with the same Java gives the same bytes.
 *
 * <p>Command line (what the {@code build-hpk} action runs):
 * <pre>
 * java -cp &lt;helix-plugin-core and jackson jars&gt; org.pentaho.helix.plugins.pkg.PackageWriter \
 *   --manifest helix-plugin.json [--version 1.2.0] [--server dir] [--pdi dir] --sbom bom.json --out dist
 * </pre>
 * It prints the path of the package it wrote.
 */
public final class PackageWriter {

  /**
   * The time stored for every entry, so it says nothing about the build. It is set through {@link ZipEntry#setTime}
   * from the local time zone, which stores exactly these date fields and no extended-time field;
   * {@code setTimeLocal} would add a UTC time that differs between time zones.
   */
  static final LocalDateTime ENTRY_TIME = LocalDateTime.of( 1980, 1, 1, 12, 0, 0 );

  private static final ObjectMapper JSON = JsonMapper.builder().build();

  private final byte[] manifestSource;
  private String version;
  private Path server;
  private Path pdi;
  private Path sbom;

  private PackageWriter( byte[] manifestSource ) {
    this.manifestSource = manifestSource;
  }

  /** Starts a package from the bytes of a {@code helix-plugin.json}. */
  public static PackageWriter manifest( byte[] helixPluginJson ) {
    return new PackageWriter( helixPluginJson.clone() );
  }

  public static PackageWriter manifest( Path helixPluginJson ) throws IOException {
    return new PackageWriter( Files.readAllBytes( helixPluginJson ) );
  }

  /** Replaces the manifest's version (a build passes the version it builds, so the manifest file needn't change). */
  public PackageWriter version( String version ) {
    this.version = version;
    return this;
  }

  /** The folder whose contents become {@code server/}: what goes into {@code pentaho-solutions/system/<id>/}. */
  public PackageWriter server( Path folder ) {
    this.server = folder;
    return this;
  }

  /** The folder whose contents become {@code pdi/}: what goes into the Kettle plugin folder. */
  public PackageWriter pdi( Path folder ) {
    this.pdi = folder;
    return this;
  }

  /** The CycloneDX software bill of materials, stored as {@code sbom.json}. */
  public PackageWriter sbom( Path file ) {
    this.sbom = file;
    return this;
  }

  /**
   * Writes {@code <id>-<version>.hpk} into {@code outFolder} (made if missing) and returns its path. An existing file
   * of that name is replaced only once the new one is complete and has been read back.
   *
   * @throws PackageRefusedException when the manifest, a file name or the layout breaks the format
   */
  public Path writeTo( Path outFolder ) throws IOException, PackageRefusedException {
    byte[] manifestBytes = manifestBytes();
    Manifest manifest = ManifestReader.read( new ByteArrayInputStream( manifestBytes ) );
    if ( sbom == null || !Files.isRegularFile( sbom, LinkOption.NOFOLLOW_LINKS ) ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "a package needs sbom.json: give the software bill of "
        + "materials as a plain file" + ( sbom == null ? "" : " (" + sbom + " is not one)" ) );
    }
    Manifest.Kind kind = manifest.kind();
    if ( kind != Manifest.Kind.LIBRARY ) {
      if ( kind.hasServerPart() != ( server != null ) ) {
        throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "a " + kind.json() + " plugin "
          + ( server == null ? "needs" : "can't have" ) + " a server/ part" );
      }
      if ( kind.hasPdiPart() != ( pdi != null ) ) {
        throw new PackageRefusedException( Reason.NOT_A_PACKAGE, "a " + kind.json() + " plugin "
          + ( pdi == null ? "needs" : "can't have" ) + " a pdi/ part" );
      }
    }

    // path in the package -> the file its bytes come from (null for the manifest)
    Map<String, Path> files = new TreeMap<>();
    files.put( PluginPackage.MANIFEST, null );
    files.put( PluginPackage.SBOM, sbom );
    if ( server != null ) {
      collect( server, PluginPackage.SERVER, files );
    }
    if ( pdi != null ) {
      collect( pdi, PluginPackage.PDI, files );
    }

    StringBuilder sums = new StringBuilder();
    for ( Map.Entry<String, Path> f : files.entrySet() ) {
      String sha = f.getValue() == null ? PluginPackage.sha256( manifestBytes ) : sha256( f.getValue() );
      sums.append( sha ).append( "  " ).append( f.getKey() ).append( '\n' );
    }
    byte[] sumsBytes = sums.toString().getBytes( StandardCharsets.UTF_8 );

    Files.createDirectories( outFolder );
    Path target = outFolder.resolve( manifest.packageFileName() );
    Path work = Files.createTempFile( outFolder, "." + manifest.packageFileName(), ".part" );
    try {
      Map<String, Object> entries = new TreeMap<>( files );
      entries.put( PluginPackage.SUMS, sumsBytes );
      try ( OutputStream o = Files.newOutputStream( work ); ZipOutputStream z = new ZipOutputStream( o ) ) {
        for ( Map.Entry<String, Object> e : entries.entrySet() ) {
          ZipEntry ze = new ZipEntry( e.getKey() );
          ze.setTime( ENTRY_TIME.atZone( ZoneId.systemDefault() ).toInstant().toEpochMilli() );
          z.putNextEntry( ze );
          Object src = e.getValue();
          if ( src == null ) {
            z.write( manifestBytes );
          } else if ( src instanceof byte[] b ) {
            z.write( b );
          } else {
            Files.copy( (Path) src, z );
          }
          z.closeEntry();
        }
      }
      PluginPackage.open( work, target.getFileName().toString(), Limits.DEFAULT ).close();
      Files.move( work, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
      return target;
    } finally {
      Files.deleteIfExists( work );
    }
  }

  /** The manifest as stored: the source with the version replaced, in one fixed layout. */
  byte[] manifestBytes() throws PackageRefusedException {
    JsonNode root;
    try {
      root = JSON.readTree( manifestSource );
    } catch ( IOException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "helix-plugin.json is not valid JSON: "
        + e.getMessage() );
    }
    if ( root == null || !root.isObject() ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "helix-plugin.json must hold a JSON object" );
    }
    if ( version != null ) {
      ( (ObjectNode) root ).put( "version", version );
    }
    DefaultPrettyPrinter pp = new DefaultPrettyPrinter().withObjectIndenter( new DefaultIndenter( "  ", "\n" ) )
      .withArrayIndenter( new DefaultIndenter( "  ", "\n" ) );
    try {
      return ( JSON.writer( pp ).writeValueAsString( root ) + "\n" ).getBytes( StandardCharsets.UTF_8 );
    } catch ( IOException e ) {
      throw new IllegalStateException( e );
    }
  }

  private static void collect( Path folder, String part, Map<String, Path> files )
    throws IOException, PackageRefusedException {
    if ( !Files.isDirectory( folder, LinkOption.NOFOLLOW_LINKS ) ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, folder + " is not a folder" );
    }
    Path root = folder.toAbsolutePath().normalize();
    List<Path> all = new ArrayList<>();
    try ( Stream<Path> w = Files.walk( root ) ) {
      w.forEach( all::add );
    }
    int count = 0;
    for ( Path p : all ) {
      if ( p.equals( root ) || Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) ) {
        continue;
      }
      String rel = root.relativize( p ).toString().replace( p.getFileSystem().getSeparator(), "/" );
      String path = part + "/" + rel;
      if ( !Files.isRegularFile( p, LinkOption.NOFOLLOW_LINKS ) ) {
        throw new PackageRefusedException( Reason.UNSAFE_PATH, path + " is a link or a special file; a package holds "
          + "only plain files" );
      }
      Optional<String> why = PluginPackage.unsafe( path );
      if ( why.isPresent() ) {
        throw new PackageRefusedException( Reason.UNSAFE_PATH, path + " is not a safe name in a package: "
          + why.get() );
      }
      files.put( path, p );
      count++;
    }
    if ( count == 0 ) {
      throw new PackageRefusedException( Reason.NOT_A_PACKAGE, folder + " has no files for " + part + "/" );
    }
  }

  private static String sha256( Path file ) throws IOException {
    try ( InputStream in = Files.newInputStream( file ) ) {
      return PluginPackage.sha256( in );
    }
  }

  /** The command line the build-hpk action runs. Exit code 0, or 1 with the reason on standard error. */
  public static void main( String[] args ) {
    try {
      System.out.println( run( args ) );
    } catch ( PackageRefusedException | IOException | IllegalArgumentException e ) {
      System.err.println( "build-hpk: " + e.getMessage() );
      System.exit( 1 );
    }
  }

  static Path run( String[] args ) throws IOException, PackageRefusedException {
    List<String> known = List.of( "--manifest", "--version", "--server", "--pdi", "--sbom", "--out" );
    Map<String, String> a = new TreeMap<>();
    for ( int i = 0; i < args.length; i++ ) {
      String k = args[ i ];
      if ( !known.contains( k ) || i + 1 >= args.length ) {
        throw new IllegalArgumentException( "usage: --manifest file [--version v] [--server dir] [--pdi dir] "
          + "--sbom file --out dir (" + k + " is not understood or has no value)" );
      }
      a.put( k, args[ ++i ] );
    }
    for ( String req : List.of( "--manifest", "--sbom", "--out" ) ) {
      if ( a.getOrDefault( req, "" ).isBlank() ) {
        throw new IllegalArgumentException( req + " is required" );
      }
    }
    PackageWriter w = manifest( Path.of( a.get( "--manifest" ) ) ).sbom( Path.of( a.get( "--sbom" ) ) );
    if ( !a.getOrDefault( "--version", "" ).isBlank() ) {
      w.version( a.get( "--version" ) );
    }
    if ( !a.getOrDefault( "--server", "" ).isBlank() ) {
      w.server( Path.of( a.get( "--server" ) ) );
    }
    if ( !a.getOrDefault( "--pdi", "" ).isBlank() ) {
      w.pdi( Path.of( a.get( "--pdi" ) ) );
    }
    return w.writeTo( Path.of( a.get( "--out" ) ) );
  }
}
