/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pentaho.helix.plugins.stage.StageFixture.pdi;
import static org.pentaho.helix.plugins.stage.StageFixture.stage;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.pkg.TestPackages;

class KettleStartupTest {

  @TempDir
  Path dir;

  /** The way Kettle calls it: by name, by reflection, with plain types. */
  static String[] call( Path plugins, Path dotKettle ) throws Exception {
    Method m = Class.forName( "org.pentaho.helix.plugins.stage.KettleStartup" ).getMethod( "applyPdi", String.class,
      String.class );
    return (String[]) m.invoke( null, plugins.toString(), dotKettle == null ? null : dotKettle.toString() );
  }

  @Test
  void nothingStagedIsSilentAndTouchesNothing() throws Exception {
    Path plugins = dir.resolve( "plugins" );
    Files.createDirectories( plugins );
    assertEquals( 0, call( plugins, null ).length );
    assertFalse( Files.exists( plugins.resolve( Layout.ROOT ) ) );
    assertEquals( 0, call( dir.resolve( "missing" ), null ).length );
  }

  @Test
  void appliesAndReportsEachChange() throws Exception {
    Path plugins = dir.resolve( "plugins" );
    Files.createDirectories( plugins );
    Layout layout = Layout.pdi( plugins );
    stage( layout, dir, pdi( "cdc", "cdc-plugin", "1.0.0" ), "cdc", "1.0.0", Action.INSTALL );
    String[] lines = call( plugins, dir.resolve( ".kettle" ) );
    assertEquals( 1, lines.length );
    assertTrue( lines[ 0 ].startsWith( KettleStartup.INFO + "Plugin Manager: applied install cdc 1.0.0" ), lines[ 0 ] );
    assertEquals( "jar 1.0.0", Files.readString( plugins.resolve( "cdc-plugin/cdc-plugin.jar" ) ) );
    assertEquals( 0, call( plugins, null ).length, "applied once" );
  }

  @Test
  void aFailureIsAnErrorLineNotAnException() throws Exception {
    Path plugins = dir.resolve( "plugins" );
    Files.createDirectories( plugins );
    stage( Layout.pdi( plugins ), dir, pdi( "cdc", "cdc-plugin", "1.0.0" ), "cdc", "1.0.0", Action.INSTALL );
    Files.createDirectories( plugins.resolve( "cdc-plugin" ) ); // in the way
    String[] lines = call( plugins, null );
    assertEquals( 1, lines.length );
    assertTrue( lines[ 0 ].startsWith( KettleStartup.ERROR ), lines[ 0 ] );
    // a broken journal: reported, not thrown
    Files.writeString( Layout.pdi( plugins ).journal(), "{ broken" );
    lines = call( plugins, null );
    assertTrue( lines[ 0 ].startsWith( KettleStartup.ERROR ), lines[ 0 ] );
  }

  // --- plugins.yaml on PDI and Carte machines (CWDI-362); keys are made at run time, none is stored ---

  static KeyPair key() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance( "EC" );
    g.initialize( new ECGenParameterSpec( "secp256r1" ) );
    return g.generateKeyPair();
  }

  static void sign( TestPackages p, KeyPair k ) throws Exception {
    Signature s = Signature.getInstance( "SHA256withECDSA" );
    s.initSign( k.getPrivate() );
    s.update( p.sumsText().getBytes( StandardCharsets.UTF_8 ) );
    p.files.put( "SHA256SUMS.sig", Base64.getEncoder().encode( s.sign() ) );
  }

  static void trust( Path plugins, KeyPair k ) throws Exception {
    Files.createDirectories( plugins.resolve( Layout.ROOT ) );
    Files.writeString( plugins.resolve( Layout.ROOT ).resolve( PluginSettings.TRUSTED_KEYS ), "{\"version\":1,"
      + "\"keys\":[{\"id\":\"k1\",\"status\":\"active\",\"publicKey\":\""
      + Base64.getEncoder().encodeToString( k.getPublic().getEncoded() ) + "\"}]}" );
  }

  /** data-integration with plugins/ and lib/kettle-core (10.1); returns the plugins folder. */
  Path dataIntegration() throws Exception {
    Path di = dir.resolve( "data-integration" );
    Files.createDirectories( di.resolve( "lib" ) );
    Files.writeString( di.resolve( "lib/kettle-core-10.1.0.0-1.jar" ), "" );
    Files.createDirectories( di.resolve( "plugins" ) );
    Files.createDirectories( dir.resolve( "pkgs" ) );
    return di.resolve( "plugins" );
  }

  void write( TestPackages p, String id, String version ) throws Exception {
    p.write( dir.resolve( "pkgs" ), id + "-" + version + ".hpk" );
  }

  static String[] start( Path plugins, Map<String, String> env ) {
    return KettleStartup.applyPdi( plugins.toString(), null, env, StageFixture.CLOCK );
  }

  @Test
  void pluginsYamlAtStartInstallsOnlyPackagesThatPassTheChecksOfAnInstall() throws Exception {
    Path plugins = dataIntegration();
    KeyPair k = key();
    trust( plugins, k );
    TestPackages good = pdi( "good", "good-steps", "1.0.0" );
    sign( good, k );
    write( good, "good", "1.0.0" );
    write( pdi( "nosig", "nosig", "1.0.0" ), "nosig", "1.0.0" );
    TestPackages other = pdi( "other", "other", "1.0.0" );
    sign( other, key() ); // a key this installation doesn't trust
    write( other, "other", "1.0.0" );
    TestPackages changed = pdi( "changed", "changed", "1.0.0" );
    sign( changed, k );
    changed.sums = changed.sumsText();
    changed.text( "pdi/changed.jar", "something else" ); // changed after signing
    write( changed, "changed", "1.0.0" );
    TestPackages renamed = pdi( "good", "good-steps", "2.0.0" );
    sign( renamed, k );
    renamed.write( dir.resolve( "pkgs" ), "alias-1.0.0.hpk" ); // a signed package under another plugin's name
    Files.writeString( plugins.getParent().resolve( KettleStartup.WANTED_FILE ), "packages: ../pkgs\nplugins:\n"
      + "  good: ^1.0.0\n  nosig: ^1.0.0\n  other: ^1.0.0\n  changed: ^1.0.0\n  alias: ^1.0.0\n" );

    String[] lines = start( plugins, Map.of() );
    String all = String.join( "\n", lines );
    assertEquals( "jar 1.0.0", Files.readString( plugins.resolve( "good-steps/good-steps.jar" ) ), all );
    for ( String id : new String[] { "nosig", "other", "changed" } ) {
      assertFalse( Files.exists( plugins.resolve( id ) ), id + " must not be installed\n" + all );
      assertTrue( Arrays.stream( lines ).anyMatch( l -> l.startsWith( KettleStartup.ERROR + "Plugin Manager: plugins.yaml: "
        + id + ": refused: " ) ), id + "\n" + all );
    }
    assertTrue( Arrays.stream( lines ).anyMatch( l -> l.startsWith( KettleStartup.ERROR + "Plugin Manager: plugins.yaml: "
      + "alias: refused: " ) ), all );
    assertTrue( Arrays.stream( lines ).anyMatch( l -> l.startsWith( KettleStartup.INFO + "Plugin Manager: plugins.yaml: "
      + "install good 1.0.0 staged (signed by k1)" ) ), all );
    assertTrue( Arrays.stream( lines ).anyMatch( l -> l.startsWith( KettleStartup.INFO + "Plugin Manager: applied install "
      + "good 1.0.0" ) ), all );

    // the next start: good is in place; the refused ones are still refused, nothing else changes
    lines = start( plugins, Map.of() );
    assertFalse( String.join( "\n", lines ).contains( "staged" ), String.join( "\n", lines ) );
    assertEquals( 4, lines.length, String.join( "\n", lines ) );
  }

  @Test
  void pluginsYamlKeepsExactlyTheListedPlugins() throws Exception {
    Path plugins = dataIntegration();
    KeyPair k = key();
    trust( plugins, k );
    for ( String id : new String[] { "alpha", "beta" } ) {
      TestPackages p = pdi( id, id, "1.0.0" );
      sign( p, k );
      write( p, id, "1.0.0" );
    }
    TestPackages a2 = pdi( "alpha", "alpha", "1.1.0" );
    sign( a2, k );
    write( a2, "alpha", "1.1.0" );
    Files.createDirectories( plugins.resolve( "kettle-own-step" ) ); // not the Plugin Manager's: never touched
    Path yaml = plugins.getParent().resolve( KettleStartup.WANTED_FILE );
    Files.writeString( yaml, "packages: ../pkgs\nplugins:\n  alpha: 1.0.0\n  beta: ^1.0.0\n" );
    String first = String.join( "\n", start( plugins, Map.of() ) );
    assertEquals( "jar 1.0.0", Files.readString( plugins.resolve( "alpha/alpha.jar" ) ), first );
    assertTrue( Files.exists( plugins.resolve( "beta/beta.jar" ) ) );

    Files.writeString( yaml, "packages: ../pkgs\nremove-others: true\nplugins:\n  alpha: ^1.1.0\n" );
    String all = String.join( "\n", start( plugins, Map.of() ) );
    assertEquals( "jar 1.1.0", Files.readString( plugins.resolve( "alpha/alpha.jar" ) ), all );
    assertFalse( Files.exists( plugins.resolve( "beta" ) ), all );
    assertTrue( Files.isDirectory( plugins.resolve( "kettle-own-step" ) ), all );
  }

  @Test
  void pluginsYamlIsOnlyForTheInstallationsOwnPluginsFolder() throws Exception {
    Path plugins = dataIntegration();
    Files.writeString( plugins.getParent().resolve( KettleStartup.WANTED_FILE ), "plugins:\n  x: '*'\n" );
    Path userPlugins = dir.resolve( ".kettle/plugins" );
    Files.createDirectories( userPlugins );
    assertEquals( 0, start( userPlugins, Map.of() ).length );
    assertFalse( Files.exists( userPlugins.resolve( Layout.ROOT ) ) );

    // HELIX_PLUGINS_FILE naming something that isn't a file: an error line, nothing applied
    String[] lines = start( plugins, Map.of( KettleStartup.WANTED_ENV, dir.resolve( "nope.yaml" ).toString() ) );
    assertEquals( 1, lines.length );
    assertTrue( lines[ 0 ].startsWith( KettleStartup.ERROR + "Plugin Manager: HELIX_PLUGINS_FILE names " ), lines[ 0 ] );

    // a file it can't read: an error line, Kettle starts as before
    Files.writeString( plugins.getParent().resolve( KettleStartup.WANTED_FILE ), "plugin:\n  x: '*'\n" );
    lines = start( plugins, Map.of() );
    assertEquals( 1, lines.length );
    assertTrue( lines[ 0 ].startsWith( KettleStartup.ERROR ), lines[ 0 ] );
  }
}
