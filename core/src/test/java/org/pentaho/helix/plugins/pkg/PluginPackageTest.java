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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.Refusal.Reason;

class PluginPackageTest {

  @TempDir
  Path dir;

  Reason refused( TestPackages p, String name ) throws Exception {
    return refused( p, name, Limits.DEFAULT );
  }

  Reason refused( TestPackages p, String name, Limits limits ) throws Exception {
    Path f = p.write( dir, "upload.tmp" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> PluginPackage.open( f, name, limits ) );
    assertFalse( e.refusals().isEmpty() );
    e.refusals().forEach( r -> assertFalse( r.message().isBlank() ) );
    return e.refusals().get( 0 ).reason();
  }

  @Test
  void readsAGoodPackage() throws Exception {
    Path f = TestPackages.server( "demo", "1.2.0" ).write( dir, "demo-1.2.0.hpk" );
    try ( PluginPackage p = PluginPackage.open( f ) ) {
      assertEquals( "demo", p.manifest().id() );
      assertEquals( "1.2.0", p.manifest().version().toString() );
      assertEquals( 64, p.sha256().length() );
      assertTrue( p.hasPart( "server" ) );
      assertFalse( p.hasPart( "pdi" ) );
      assertTrue( p.signature().isEmpty() );
      assertEquals( 4, p.checksums().size() );
    }
  }

  @Test
  void unpacksOnePartIntoANewFolder() throws Exception {
    Path f = TestPackages.server( "demo", "1.2.0" ).write( dir, "demo-1.2.0.hpk" );
    Path target = dir.resolve( "system/demo" );
    try ( PluginPackage p = PluginPackage.open( f ) ) {
      p.unpack( "server", target );
      assertArrayEquals( "jar bytes".getBytes( StandardCharsets.UTF_8 ), Files.readAllBytes( target.resolve( "lib/demo.jar" ) ) );
      assertTrue( Files.exists( target.resolve( "plugin.xml" ) ) );
      assertFalse( Files.exists( target.resolve( "helix-plugin.json" ) ), "only the part is unpacked" );
      assertThrows( java.io.IOException.class, () -> p.unpack( "server", target ), "never over an existing folder" );
    }
    try ( var s = Files.list( dir.resolve( "system" ) ) ) {
      assertEquals( List.of( "demo" ), s.map( x -> x.getFileName().toString() ).toList(), "no work folder left" );
    }
  }

  @Test
  void refusesABadChecksum() throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.2.0" );
    String sums = p.sumsText();
    p.text( "server/lib/demo.jar", "something else" );
    p.sums = sums;
    assertEquals( Reason.BAD_CHECKSUM, refused( p, "demo-1.2.0.hpk" ) );
  }

  @Test
  void refusesFilesMissingFromOrExtraInSha256sums() throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.2.0" );
    String sums = p.sumsText();
    p.text( "server/extra.txt", "not listed" );
    p.sums = sums;
    assertEquals( Reason.BAD_CHECKSUM, refused( p, "demo-1.2.0.hpk" ) );

    TestPackages q = TestPackages.server( "demo", "1.2.0" );
    q.sums = q.sumsText() + "0".repeat( 64 ) + "  server/gone.txt\n";
    assertEquals( Reason.BAD_CHECKSUM, refused( q, "demo-1.2.0.hpk" ) );
  }

  @ParameterizedTest
  @ValueSource( strings = { "server/../../evil.jar", "/etc/passwd", "server/a\\..\\b", "C:/x", "server//x",
    "server/./x" } )
  void refusesUnsafePaths( String path ) throws Exception {
    assertEquals( Reason.UNSAFE_PATH, refused( TestPackages.server( "demo", "1.2.0" ).text( path, "x" ),
      "demo-1.2.0.hpk" ) );
  }

  @Test
  void refusesNamesThatDifferOnlyInCase() throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.2.0" ).text( "server/Plugin.xml", "x" );
    assertEquals( Reason.UNSAFE_PATH, refused( p, "demo-1.2.0.hpk" ) );
  }

  @Test
  void refusesUnknownTopLevelEntries() throws Exception {
    assertEquals( Reason.NOT_A_PACKAGE, refused( TestPackages.server( "demo", "1.2.0" ).text( "install.sh", "x" ),
      "demo-1.2.0.hpk" ) );
  }

  @Test
  void refusesWhatIsTooLarge() throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.2.0" ).text( "server/big.bin", "x".repeat( 5000 ) );
    assertEquals( Reason.TOO_LARGE, refused( p, "demo-1.2.0.hpk", new Limits( 1 << 20, 4096, 1 << 20, 100 ) ) );
    assertEquals( Reason.TOO_LARGE, refused( p, "demo-1.2.0.hpk", new Limits( 1 << 20, 1 << 20, 4096, 100 ) ) );
    assertEquals( Reason.TOO_LARGE, refused( p, "demo-1.2.0.hpk", new Limits( 1 << 20, 1 << 20, 1 << 20, 3 ) ) );
    assertEquals( Reason.TOO_LARGE, refused( p, "demo-1.2.0.hpk", new Limits( 100, 1 << 20, 1 << 20, 100 ) ) );
  }

  @Test
  void refusesAWrongIdOrVersionInTheName() throws Exception {
    assertEquals( Reason.WRONG_ID, refused( TestPackages.server( "demo", "1.2.0" ), "other-1.2.0.hpk" ) );
    assertEquals( Reason.WRONG_ID, refused( TestPackages.server( "demo", "1.2.0" ), "demo-1.3.0.hpk" ) );
  }

  @Test
  void readsTheConnectorsAPackageCarries() throws Exception {
    Path f = TestPackages.connectors( "connector-demo", "0.1.0", "alpha", "beta" ).write( dir, "connector-demo-0.1.0.hpk" );
    try ( PluginPackage p = PluginPackage.open( f ) ) {
      assertEquals( List.of( "alpha", "beta" ), p.connectors().stream().map( c -> c.id() ).toList() );
      assertEquals( "jdbc:beta:", p.connectors().get( 1 ).jdbc().urlPrefixes().get( 0 ) );
    }
    Path plain = TestPackages.server( "demo", "1.2.0" ).write( dir, "demo-1.2.0.hpk" );
    try ( PluginPackage p = PluginPackage.open( plain ) ) {
      assertTrue( p.connectors().isEmpty() );
    }
  }

  @Test
  void refusesConnectorsThatDoNotMatchTheManifest() throws Exception {
    String name = "connector-demo-0.1.0.hpk";
    TestPackages undeclared = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/gamma/connector.json", TestPackages.descriptor( "gamma" ) )
      .text( "server/connectors/gamma/lib/g.jar", "jar" );
    assertEquals( Reason.BAD_MANIFEST, refused( undeclared, name ) );

    TestPackages missing = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" );
    missing.files.remove( "server/connectors/alpha/connector.json" );
    assertEquals( Reason.BAD_MANIFEST, refused( missing, name ) );

    TestPackages wrongId = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/alpha/connector.json", TestPackages.descriptor( "beta" ) );
    assertEquals( Reason.WRONG_ID, refused( wrongId, name ) );

    TestPackages broken = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/alpha/connector.json", "{\"descriptorVersion\":1}" );
    assertEquals( Reason.BAD_MANIFEST, refused( broken, name ) );
  }

  @Test
  void refusesAConnectorFolderWithUnexpectedFiles() throws Exception {
    String name = "connector-demo-0.1.0.hpk";
    TestPackages noJar = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" );
    noJar.files.remove( "server/connectors/alpha/lib/alpha-driver.jar" );
    noJar.text( "server/connectors/alpha/icon.svg", "<svg/>" );
    assertEquals( Reason.NOT_A_PACKAGE, refused( noJar, name ) );

    assertEquals( Reason.NOT_A_PACKAGE, refused( TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/alpha/lib/run.sh", "x" ), name ) );
    assertEquals( Reason.NOT_A_PACKAGE, refused( TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/alpha/lib/nested/x.jar", "x" ), name ) );
    assertEquals( Reason.NOT_A_PACKAGE, refused( TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/alpha/plugin.xml", "x" ), name ) );
    assertEquals( Reason.NOT_A_PACKAGE, refused( TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/readme.txt", "x" ), name ) );

    Path ok = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" )
      .text( "server/connectors/alpha/icon.svg", "<svg/>" )
      .text( "server/connectors/alpha/licenses/LICENSE-driver.txt", "BSD" )
      .write( dir, name );
    try ( PluginPackage p = PluginPackage.open( ok ) ) {
      assertEquals( 1, p.connectors().size() );
    }
  }

  @Test
  void aCustomerSuppliedDriverNeedsNoJarInThePackage() throws Exception {
    TestPackages p = TestPackages.connectors( "connector-demo", "0.1.0", "alpha" );
    p.files.remove( "server/connectors/alpha/lib/alpha-driver.jar" );
    p.text( "server/connectors/alpha/connector.json", TestPackages.descriptor( "alpha" ).replace( "\"properties\"",
      "\"driver\":{\"source\":\"customer\",\"files\":[\"alpha*.jar\"],\"accepted\":{\"versions\":\">=1.0.0\"}},"
        + "\"properties\"" ) );
    p.text( "server/connectors/alpha/icon.svg", "<svg/>" );
    try ( PluginPackage pkg = PluginPackage.open( p.write( dir, "connector-demo-0.1.0.hpk" ) ) ) {
      assertEquals( "alpha*.jar", pkg.connectors().get( 0 ).driver().files().get( 0 ) );
    }
  }

  @Test
  void refusesABadManifest() throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.2.0" ).text( "helix-plugin.json", "{\"manifestVersion\":1}" );
    assertEquals( Reason.BAD_MANIFEST, refused( p, "demo-1.2.0.hpk" ) );
    TestPackages q = TestPackages.server( "demo", "1.2.0" ).text( "helix-plugin.json", "not json" );
    assertEquals( Reason.BAD_MANIFEST, refused( q, "demo-1.2.0.hpk" ) );
  }

  @Test
  void refusesAPartTheKindDoesNotHave() throws Exception {
    TestPackages p = TestPackages.server( "demo", "1.2.0" ).text( "pdi/step.jar", "x" );
    assertEquals( Reason.NOT_A_PACKAGE, refused( p, "demo-1.2.0.hpk" ) );
    TestPackages q = TestPackages.server( "demo", "1.2.0" );
    q.files.remove( "server/plugin.xml" );
    q.files.remove( "server/lib/demo.jar" );
    assertEquals( Reason.NOT_A_PACKAGE, refused( q, "demo-1.2.0.hpk" ) );
  }

  @Test
  void refusesAFileThatIsNotAZip() throws Exception {
    Path f = Files.writeString( dir.resolve( "demo-1.2.0.hpk" ), "hello" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class, () -> PluginPackage.open( f ) );
    assertEquals( Reason.NOT_A_PACKAGE, e.refusals().get( 0 ).reason() );
  }

  @Test
  void exitCodesAreTheCommandLines() {
    assertEquals( 5, Reason.BAD_CHECKSUM.exitCode() );
    assertEquals( 4, Reason.HELIX_VERSION.exitCode() );
    assertEquals( "CLASH: x", new Refusal( Reason.CLASH, "x" ).toString() );
  }
}
