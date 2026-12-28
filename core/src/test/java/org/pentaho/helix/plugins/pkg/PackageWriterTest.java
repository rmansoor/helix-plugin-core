/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;

class PackageWriterTest {

  static final String PDI_MANIFEST = "{\"manifestVersion\":1,\"id\":\"demo-plugin\",\"name\":\"Demo\","
    + "\"version\":\"0.0.0\",\"vendor\":\"Test\",\"kind\":\"pdi\",\"license\":\"plugin.demo\","
    + "\"requires\":{\"kettle\":[\"9.4\",\"10.1\"],\"java\":11},\"provides\":{\"steps\":[\"DemoStep\"]}}";

  @TempDir
  Path dir;

  Path pdi;
  Path sbom;

  @BeforeEach
  void parts() throws Exception {
    pdi = dir.resolve( "build/demo-plugin" );
    Files.createDirectories( pdi.resolve( "lib" ) );
    Files.writeString( pdi.resolve( "demo-plugin.jar" ), "step jar" );
    Files.writeString( pdi.resolve( "lib/zlib.jar" ), "a library" );
    Files.writeString( pdi.resolve( "lib/alib.jar" ), "another library" );
    sbom = dir.resolve( "build/bom.json" );
    Files.writeString( sbom, "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
  }

  PackageWriter writer() {
    return PackageWriter.manifest( PDI_MANIFEST.getBytes( StandardCharsets.UTF_8 ) ).version( "1.2.0" ).pdi( pdi )
      .sbom( sbom );
  }

  @Test
  void writesAPackageEveryReaderAccepts() throws Exception {
    Path hpk = writer().writeTo( dir.resolve( "dist" ) );
    assertEquals( "demo-plugin-1.2.0.hpk", hpk.getFileName().toString() );
    try ( PluginPackage p = PluginPackage.open( hpk ) ) {
      assertEquals( "1.2.0", p.manifest().version().toString(), "the version given replaces the manifest's" );
      assertTrue( p.hasPart( "pdi" ) );
      assertTrue( p.signature().isEmpty() );
      assertEquals( List.of( "helix-plugin.json", "pdi/demo-plugin.jar", "pdi/lib/alib.jar", "pdi/lib/zlib.jar",
        "sbom.json" ), new ArrayList<>( p.checksums().keySet() ) );
      Path target = dir.resolve( "plugins/demo-plugin" );
      p.unpack( "pdi", target );
      assertEquals( "a library", Files.readString( target.resolve( "lib/zlib.jar" ) ) );
    }
  }

  @Test
  void sameInputGivesTheSameBytes() throws Exception {
    byte[] first = Files.readAllBytes( writer().writeTo( dir.resolve( "one" ) ) );
    // different file times and a different build folder must not change the package
    Files.setLastModifiedTime( pdi.resolve( "lib/alib.jar" ), FileTime.from( Instant.parse( "2031-05-06T07:08:09Z" ) ) );
    Path copy = dir.resolve( "elsewhere/demo-plugin" );
    Files.createDirectories( copy.resolve( "lib" ) );
    for ( String f : List.of( "demo-plugin.jar", "lib/alib.jar", "lib/zlib.jar" ) ) {
      Files.copy( pdi.resolve( f ), copy.resolve( f ) );
    }
    byte[] second = Files.readAllBytes( writer().pdi( copy ).writeTo( dir.resolve( "two" ) ) );
    assertArrayEquals( first, second );
  }

  @Test
  void timeZoneDoesNotChangeTheBytes() throws Exception {
    java.util.TimeZone before = java.util.TimeZone.getDefault();
    try {
      java.util.TimeZone.setDefault( java.util.TimeZone.getTimeZone( "Pacific/Kiritimati" ) );
      byte[] east = Files.readAllBytes( writer().writeTo( dir.resolve( "east" ) ) );
      java.util.TimeZone.setDefault( java.util.TimeZone.getTimeZone( "America/Los_Angeles" ) );
      byte[] west = Files.readAllBytes( writer().writeTo( dir.resolve( "west" ) ) );
      assertArrayEquals( east, west );
    } finally {
      java.util.TimeZone.setDefault( before );
    }
  }

  @Test
  void entriesAreSortedAndCarryOneFixedTime() throws Exception {
    Path hpk = writer().writeTo( dir.resolve( "dist" ) );
    try ( ZipFile z = new ZipFile( hpk.toFile() ) ) {
      List<String> names = new ArrayList<>();
      for ( ZipEntry e : Collections.list( z.entries() ) ) {
        names.add( e.getName() );
        assertEquals( PackageWriter.ENTRY_TIME, e.getTimeLocal() );
        assertEquals( null, e.getExtra() );
      }
      List<String> sorted = new ArrayList<>( names );
      Collections.sort( sorted );
      assertEquals( sorted, names );
      assertTrue( names.contains( "SHA256SUMS" ) );
      String sums = new String( z.getInputStream( z.getEntry( "SHA256SUMS" ) ).readAllBytes(), StandardCharsets.UTF_8 );
      assertTrue( sums.endsWith( "  sbom.json\n" ) );
      assertFalse( sums.contains( "SHA256SUMS" ) );
    }
  }

  @Test
  void refusesABadManifest() {
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> PackageWriter.manifest(
      PDI_MANIFEST.replace( "\"pdi\",", "\"nonsense\"," ).getBytes( StandardCharsets.UTF_8 ) ).pdi( pdi ).sbom( sbom )
      .writeTo( dir.resolve( "dist" ) ) );
    assertEquals( Reason.BAD_MANIFEST, e.refusals().get( 0 ).reason() );
    assertFalse( Files.exists( dir.resolve( "dist" ) ) );
  }

  @Test
  void refusesAVersionThatIsNotSemantic() {
    assertThrows( PackageRefusedException.class, () -> writer().version( "1.2" ).writeTo( dir.resolve( "dist" ) ) );
  }

  @Test
  void refusesTheWrongPartsForTheKind() {
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> writer().server( pdi ).writeTo( dir.resolve( "dist" ) ) );
    assertTrue( e.getMessage().contains( "server/" ), e.getMessage() );
    assertThrows( PackageRefusedException.class, () -> writer().pdi( null ).writeTo( dir.resolve( "dist" ) ) );
  }

  @Test
  void refusesLinksAndAMissingSbom() throws Exception {
    assertThrows( PackageRefusedException.class, () -> writer().sbom( dir.resolve( "nope.json" ) )
      .writeTo( dir.resolve( "dist" ) ) );
    try {
      Files.createSymbolicLink( pdi.resolve( "lib/link.jar" ), pdi.resolve( "lib/alib.jar" ) );
    } catch ( UnsupportedOperationException | java.io.IOException noLinks ) {
      return; // file system without links
    }
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> writer().writeTo( dir.resolve( "dist" ) ) );
    assertEquals( Reason.UNSAFE_PATH, e.refusals().get( 0 ).reason() );
  }

  @Test
  void commandLineWritesThePackage() throws Exception {
    Path manifest = dir.resolve( "helix-plugin.json" );
    Files.writeString( manifest, PDI_MANIFEST );
    Path out = PackageWriter.run( new String[] { "--manifest", manifest.toString(), "--version", "2.0.0-rc.1",
      "--pdi", pdi.toString(), "--server", "", "--sbom", sbom.toString(), "--out", dir.resolve( "dist" ).toString() } );
    assertEquals( "demo-plugin-2.0.0-rc.1.hpk", out.getFileName().toString() );
    assertThrows( IllegalArgumentException.class, () -> PackageWriter.run( new String[] { "--manifest" } ) );
    assertThrows( IllegalArgumentException.class, () -> PackageWriter.run( new String[] { "--pdi", "x" } ) );
  }
}
