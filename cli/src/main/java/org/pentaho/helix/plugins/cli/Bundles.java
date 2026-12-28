/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.pentaho.helix.plugins.wanted.WantedPlan;
import org.pentaho.helix.plugins.wanted.WantedState;

/**
 * Offline bundles (CWBA-567): {@code bundle --for plugins.yaml --out bundle.zip} puts the packages a wanted-state file
 * needs, with the file itself, into one zip for a site without internet; {@code install --bundle bundle.zip} installs
 * from it. Packages carry their own signatures, which are checked at install as for any package; {@code bundle.json}
 * adds each package's SHA-256 so a damaged copy is caught before anything is staged.
 *
 * <pre>
 * bundle.json         {"schema":1,"made":"...","tool":"...","packages":[{"id","version","file","sha256"}]}
 * plugins.yaml        the wanted-state file, with packages: packages
 * packages/&lt;id&gt;-&lt;version&gt;.hpk
 * </pre>
 */
final class Bundles {

  static final String INDEX = "bundle.json";
  static final String WANTED = "plugins.yaml";
  static final String PACKAGES = "packages";
  /** The most a bundle may unpack to. */
  static final long MAX_TOTAL = 4L * 1024 * 1024 * 1024;
  static final int MAX_ENTRIES = 2_000;

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern PACKAGE_ENTRY = Pattern.compile( PACKAGES + "/[a-z][a-z0-9-]*-\\d+\\.\\d+[0-9A-Za-z.+-]*\\.hpk" );

  private Bundles() {
  }

  /** What went into a bundle. */
  record Made( List<WantedPlan.Available> packages, List<String> problems ) { }

  /**
   * Picks the newest package in range for every plugin the file lists, from its packages folder, and writes the
   * bundle. Nothing is written when a plugin has no package (unless keep-installed, which is reported).
   */
  static Made make( Path wantedFile, Path out, Clock clock, String tool ) throws IOException, Main.Refused {
    WantedState wanted;
    try {
      wanted = WantedState.read( wantedFile );
    } catch ( WantedState.Invalid e ) {
      throw new Main.Refused( Main.ERROR, e.getMessage() );
    }
    if ( wanted.packages().isEmpty() ) {
      throw new Main.Refused( Main.ERROR, wantedFile + " names no packages folder to take the packages from" );
    }
    List<WantedPlan.Available> available = WantedPlan.scan( wanted.packages().get() );
    // against an empty installation, every listed plugin resolves to its newest package in range
    WantedPlan plan = WantedPlan.compute( wanted, List.of(), Set.of(), Set.of(), id -> false, available );
    List<String> problems = plan.problems().stream().map( s -> s.id() + ": " + s.message() ).toList();
    List<WantedPlan.Available> chosen = plan.changes().stream().map( s -> available.stream()
      .filter( a -> a.file().equals( s.pkg() ) ).findFirst().orElseThrow() ).toList();
    if ( !problems.isEmpty() ) {
      return new Made( chosen, problems );
    }
    String yaml = Files.readString( wantedFile, StandardCharsets.UTF_8 );
    String bundled = rewritePackages( yaml );
    ObjectNode index = JSON.createObjectNode();
    index.put( "schema", 1 );
    index.put( "made", clock.instant().toString() );
    index.put( "tool", tool );
    ArrayNode list = index.putArray( "packages" );
    Path tmp = out.resolveSibling( out.getFileName() + ".tmp" );
    try ( OutputStream os = Files.newOutputStream( tmp ); ZipOutputStream zip = new ZipOutputStream( os ) ) {
      for ( WantedPlan.Available a : chosen ) {
        String name = a.file().getFileName().toString();
        zip.putNextEntry( new ZipEntry( PACKAGES + "/" + name ) );
        MessageDigest sha = sha256();
        try ( InputStream in = Files.newInputStream( a.file() ) ) {
          byte[] buf = new byte[ 64 * 1024 ];
          for ( int n; ( n = in.read( buf ) ) > 0; ) {
            zip.write( buf, 0, n );
            sha.update( buf, 0, n );
          }
        }
        zip.closeEntry();
        list.addObject().put( "id", a.id() ).put( "version", a.version().toString() ).put( "file", name )
          .put( "sha256", HexFormat.of().formatHex( sha.digest() ) );
      }
      zip.putNextEntry( new ZipEntry( WANTED ) );
      zip.write( bundled.getBytes( StandardCharsets.UTF_8 ) );
      zip.closeEntry();
      zip.putNextEntry( new ZipEntry( INDEX ) );
      zip.write( JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes( index ) );
      zip.closeEntry();
    } catch ( IOException | RuntimeException e ) {
      Files.deleteIfExists( tmp );
      throw e;
    }
    Files.move( tmp, out, StandardCopyOption.REPLACE_EXISTING );
    return new Made( chosen, List.of() );
  }

  /**
   * The file with its packages: line pointing at the bundle's folder (added when missing), and offline: a bundle is
   * for a site that can't reach a catalog mirror (CWBA-568), so a catalog: line becomes catalog: offline.
   */
  static String rewritePackages( String yaml ) {
    Pattern line = Pattern.compile( "(?m)^packages:.*$" );
    String y = Pattern.compile( "(?m)^catalog:.*$" ).matcher( yaml ).replaceFirst( "catalog: offline" );
    return line.matcher( y ).find() ? line.matcher( y ).replaceFirst( "packages: " + PACKAGES )
      : "packages: " + PACKAGES + "\n" + y;
  }

  /**
   * Unpacks a bundle into an empty folder and checks every package against bundle.json. Only the three kinds of entry
   * are accepted; anything else, a path outside the folder, or a checksum that differs is refused.
   *
   * @return the bundle's plugins.yaml, whose packages: points at the unpacked packages
   */
  static Path unpack( Path bundle, Path into ) throws IOException, Main.Refused {
    if ( !Files.isRegularFile( bundle ) ) {
      throw new IllegalArgumentException( bundle + " is not a file" );
    }
    Map<String, String> sums = new LinkedHashMap<>();
    long total = 0;
    try ( ZipFile zip = new ZipFile( bundle.toFile() ) ) {
      if ( zip.size() > MAX_ENTRIES ) {
        throw new Main.Refused( Main.SIGNATURE, bundle + " has too many entries to be a bundle" );
      }
      ZipEntry indexEntry = zip.getEntry( INDEX );
      if ( indexEntry == null || zip.getEntry( WANTED ) == null ) {
        throw new Main.Refused( Main.ERROR, bundle + " is not a plugin bundle (no " + INDEX + " or " + WANTED + ")" );
      }
      JsonNode index;
      try ( InputStream in = zip.getInputStream( indexEntry ) ) {
        index = JSON.readTree( in.readNBytes( 1024 * 1024 ) );
      }
      if ( index.path( "schema" ).asInt() != 1 ) {
        throw new Main.Refused( Main.ERROR, bundle + ": bundle schema " + index.path( "schema" ) + " is not known" );
      }
      for ( JsonNode p : index.path( "packages" ) ) {
        sums.put( PACKAGES + "/" + p.path( "file" ).asText(), p.path( "sha256" ).asText() );
      }
      Files.createDirectories( into.resolve( PACKAGES ) );
      for ( ZipEntry e : java.util.Collections.list( zip.entries() ) ) {
        String name = e.getName();
        if ( e.isDirectory() && name.equals( PACKAGES + "/" ) ) {
          continue;
        }
        if ( !( name.equals( INDEX ) || name.equals( WANTED ) || PACKAGE_ENTRY.matcher( name ).matches() ) ) {
          throw new Main.Refused( Main.SIGNATURE, bundle + ": unexpected entry " + name );
        }
        Path to = into.resolve( name ).normalize();
        if ( !to.startsWith( into ) ) {
          throw new Main.Refused( Main.SIGNATURE, bundle + ": entry " + name + " points outside the bundle" );
        }
        MessageDigest sha = sha256();
        try ( InputStream in = zip.getInputStream( e ); OutputStream os = Files.newOutputStream( to ) ) {
          byte[] buf = new byte[ 64 * 1024 ];
          for ( int n; ( n = in.read( buf ) ) > 0; ) {
            total += n;
            if ( total > MAX_TOTAL ) {
              throw new Main.Refused( Main.SIGNATURE, bundle + " unpacks to more than " + MAX_TOTAL / ( 1L << 30 )
                + " GB" );
            }
            os.write( buf, 0, n );
            sha.update( buf, 0, n );
          }
        }
        if ( name.startsWith( PACKAGES + "/" ) ) {
          String want = sums.remove( name );
          String got = HexFormat.of().formatHex( sha.digest() );
          if ( want == null || !want.equalsIgnoreCase( got ) ) {
            throw new Main.Refused( Main.SIGNATURE, bundle + ": " + name + ( want == null ? " is not listed in "
              + INDEX : " differs from its checksum in " + INDEX ) );
          }
        }
      }
    }
    if ( !sums.isEmpty() ) {
      throw new Main.Refused( Main.SIGNATURE, bundle + ": " + String.join( ", ", sums.keySet() ) + " listed in "
        + INDEX + " but missing" );
    }
    Path wanted = into.resolve( WANTED );
    // the packages: line must point at the unpacked folder, whatever the file says
    Files.writeString( wanted, rewritePackages( Files.readString( wanted, StandardCharsets.UTF_8 ) ) );
    return wanted;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance( "SHA-256" );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }
}
