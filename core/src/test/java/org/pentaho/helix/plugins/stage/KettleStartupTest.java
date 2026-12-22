package org.pentaho.helix.plugins.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pentaho.helix.plugins.stage.StageFixture.pdi;
import static org.pentaho.helix.plugins.stage.StageFixture.stage;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
}
