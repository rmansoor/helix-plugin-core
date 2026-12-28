/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pentaho.helix.plugins.stage.StageFixture.CLOCK;
import static org.pentaho.helix.plugins.stage.StageFixture.stage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.pkg.InstalledFiles;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.pkg.TestPackages;

/** CWBA-799: an installed plugin keeps its files' checksums, and a connector is copied only as it was installed. */
class InstalledFilesTest {

  @TempDir
  Path dir;

  Path system;
  Layout layout;
  Path plugin;
  Path target;

  @BeforeEach
  void install() throws Exception {
    system = dir.resolve( "system" );
    Files.createDirectories( system );
    layout = Layout.server( system );
    stage( layout, dir, TestPackages.connectors( "pg-plugin", "1.0.0", "pg" ), "pg-plugin", "1.0.0", Action.INSTALL );
    new Applier( layout, CLOCK ).applyAll();
    plugin = system.resolve( "pg-plugin" );
    target = dir.resolve( "worker" );
  }

  @Test
  void theInstalledPluginKeepsItsFilesChecksums() throws Exception {
    Map<String, String> sums = InstalledFiles.read( plugin ).orElseThrow();
    assertEquals( java.util.Set.of( "connectors/pg/connector.json", "connectors/pg/lib/pg-driver.jar" ),
      sums.keySet() );
    assertEquals( PluginPackage.sha256( "jar bytes".getBytes( StandardCharsets.UTF_8 ) ),
      sums.get( "connectors/pg/lib/pg-driver.jar" ) );
  }

  @Test
  void aPackageMayNotCarryTheChecksumsFileItself() throws Exception {
    TestPackages p = TestPackages.connectors( "other", "1.0.0", "ot" ).text( "server/" + InstalledFiles.FILE,
      "0000000000000000000000000000000000000000000000000000000000000000  connectors/ot/connector.json\n" );
    PackageRefusedException e = assertThrows( PackageRefusedException.class,
      () -> stage( layout, dir, p, "other", "1.0.0", Action.INSTALL ) );
    assertEquals( Reason.UNSAFE_PATH, e.refusals().get( 0 ).reason() );
    assertFalse( Files.exists( layout.action( "other" ) ) );
  }

  @Test
  void aConnectorIsCopiedWithItsDescriptorAndJarsOnly() throws Exception {
    // stray files next to the connector and in its folder are never read nor copied
    Files.writeString( plugin.resolve( "secrets.key" ), "not for workers" );
    Files.writeString( plugin.resolve( "connectors/pg/notes.txt" ), "not loaded" );
    Files.writeString( plugin.resolve( "connectors/pg/lib/readme.txt" ), "not a jar" );

    InstalledFiles.copyConnector( plugin, "pg", target );

    try ( var w = Files.walk( target ) ) {
      assertEquals( java.util.List.of( "connectors/pg/connector.json", "connectors/pg/lib/pg-driver.jar" ),
        w.filter( Files::isRegularFile ).map( p -> target.relativize( p ).toString().replace( '\\', '/' ) )
          .sorted().toList() );
    }
  }

  @Test
  void anExtraJarRefusesTheConnector() throws Exception {
    Files.writeString( plugin.resolve( "connectors/pg/lib/evil.jar" ), "added later" );
    InstalledFiles.Mismatch m = assertThrows( InstalledFiles.Mismatch.class,
      () -> InstalledFiles.copyConnector( plugin, "pg", target ) );
    assertTrue( m.getMessage().contains( "evil.jar" ), m.getMessage() );
    assertFalse( Files.exists( target.resolve( "connectors/pg" ) ) );
  }

  @Test
  void aChangedOrMissingFileRefusesTheConnectorAndLeavesNothing() throws Exception {
    Files.writeString( plugin.resolve( "connectors/pg/lib/pg-driver.jar" ), "changed" );
    InstalledFiles.Mismatch m = assertThrows( InstalledFiles.Mismatch.class,
      () -> InstalledFiles.copyConnector( plugin, "pg", target ) );
    assertTrue( m.getMessage().contains( "changed since" ), m.getMessage() );
    assertFalse( Files.exists( target.resolve( "connectors/pg" ) ) );

    Files.delete( plugin.resolve( "connectors/pg/lib/pg-driver.jar" ) );
    m = assertThrows( InstalledFiles.Mismatch.class, () -> InstalledFiles.copyConnector( plugin, "pg", target ) );
    assertTrue( m.getMessage().contains( "missing" ), m.getMessage() );
  }

  @Test
  void aPluginWithoutChecksumsLoadsNoConnector() throws Exception {
    Files.delete( plugin.resolve( InstalledFiles.FILE ) );
    InstalledFiles.Mismatch m = assertThrows( InstalledFiles.Mismatch.class,
      () -> InstalledFiles.copyConnector( plugin, "pg", target ) );
    assertTrue( m.getMessage().contains( InstalledFiles.FILE ), m.getMessage() );
  }

  @Test
  void aConnectorTheChecksumsDontNameIsRefused() throws Exception {
    Files.createDirectories( plugin.resolve( "connectors/other/lib" ) );
    Files.writeString( plugin.resolve( "connectors/other/connector.json" ), TestPackages.descriptor( "other" ) );
    assertThrows( InstalledFiles.Mismatch.class, () -> InstalledFiles.copyConnector( plugin, "other", target ) );
    assertThrows( InstalledFiles.Mismatch.class, () -> InstalledFiles.copyConnector( plugin, "../pg", target ) );
  }
}
