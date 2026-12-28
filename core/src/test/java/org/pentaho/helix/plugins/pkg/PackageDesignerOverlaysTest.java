/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;

/** CWDI-507: a package's declared designer overlays are checked when it is opened, so at install and preview. */
class PackageDesignerOverlaysTest {

  static final String NAME = "masking-0.1.0.hpk";
  static final String AT = "META-INF/helix-designer/steps/DataMasking.json";
  static final String DECLARED = "\"designerOverlays\":[{\"kind\":\"step\",\"id\":\"DataMasking\"}]";
  static final String GOOD = "{\"x-format\":1,\"properties\":{\"rule\":{\"title\":\"Rule\",\"x-widget\":\"select\","
    + "\"x-xml-path\":\"rule\"}}}";

  @TempDir
  Path dir;

  PluginPackage open( String providesExtra, byte[] jar ) throws Exception {
    Path f = TestPackages.pdi( "masking", "0.1.0", "DataMasking", providesExtra, jar ).write( dir, NAME );
    return PluginPackage.open( f, NAME, Limits.DEFAULT );
  }

  PackageRefusedException refused( String providesExtra, byte[] jar ) throws Exception {
    Path f = TestPackages.pdi( "masking", "0.1.0", "DataMasking", providesExtra, jar ).write( dir, NAME );
    return assertThrows( PackageRefusedException.class, () -> PluginPackage.open( f, NAME, Limits.DEFAULT ) );
  }

  @Test
  void aDeclaredOverlayThatIsKnownOpensWithoutWarnings() throws Exception {
    try ( PluginPackage p = open( DECLARED, TestPackages.jar( "x/Step.class", "code", AT, GOOD ) ) ) {
      assertEquals( List.of(), p.overlayWarnings() );
      assertEquals( "DataMasking", p.manifest().provides().designerOverlays().get( 0 ).id() );
    }
  }

  @Test
  void anUnknownWidgetOpensWithAWarningNamingTheJarAndFile() throws Exception {
    try ( PluginPackage p = open( DECLARED, TestPackages.jar( AT, GOOD.replace( "select", "slider" ) ) ) ) {
      assertEquals( 1, p.overlayWarnings().size(), p.overlayWarnings().toString() );
      assertTrue( p.overlayWarnings().get( 0 ).startsWith( "pdi/masking.jar!/" + AT
        + ": properties.rule uses the widget \"slider\"" ), p.overlayWarnings().get( 0 ) );
    }
  }

  @Test
  void aDeclaredOverlayMissingFromTheJarsIsRefused() throws Exception {
    PackageRefusedException e = refused( DECLARED, TestPackages.jar( "x/Step.class", "code" ) );
    assertEquals( Reason.BAD_MANIFEST, e.refusals().get( 0 ).reason() );
    assertTrue( e.getMessage().contains( "names the step DataMasking, but no jar in pdi/ holds " + AT ),
      e.getMessage() );
  }

  @Test
  void aMalformedOverlayIsRefusedNamingTheFile() throws Exception {
    PackageRefusedException e = refused( DECLARED, TestPackages.jar( AT, "{\"x-format\":1,\"properties\":[]}" ) );
    assertEquals( Reason.NOT_A_PACKAGE, e.refusals().get( 0 ).reason() );
    assertTrue( e.getMessage().contains( "pdi/masking.jar!/" + AT + ": properties must be an object" ),
      e.getMessage() );
  }

  @Test
  void anOverlayInANewerFormatIsRefusedAsNeedingANewerHelix() throws Exception {
    PackageRefusedException e = refused( DECLARED, TestPackages.jar( AT, GOOD.replace( "\"x-format\":1",
      "\"x-format\":3" ) ) );
    assertEquals( Reason.HELIX_VERSION, e.refusals().get( 0 ).reason() );
  }

  @Test
  void anOverlayInTwoJarsOrOneNotDeclaredOnlyWarns() throws Exception {
    String other = "META-INF/helix-designer/steps/Other.json";
    Path f = TestPackages.pdi( "masking", "0.1.0", "DataMasking", DECLARED, TestPackages.jar( AT, GOOD, other, "{}" ) )
      .bytes( "pdi/lib/extra.jar", TestPackages.jar( AT, GOOD ) ).write( dir, NAME );
    try ( PluginPackage p = PluginPackage.open( f, NAME, Limits.DEFAULT ) ) {
      List<String> w = p.overlayWarnings();
      assertEquals( 2, w.size(), w.toString() );
      assertTrue( w.get( 0 ).equals( "pdi/masking.jar!/" + other
        + " isn't listed in provides.designerOverlays, so it wasn't checked" ), w.get( 0 ) );
      assertTrue( w.get( 1 ).startsWith( AT + " is in more than one jar" ), w.get( 1 ) );
    }
  }

  @Test
  void withoutDeclaredOverlaysTheJarsAreNotRead() throws Exception {
    // a jar that isn't a zip is the plugin's business until it declares an overlay
    try ( PluginPackage p = open( "", "not a zip".getBytes() ) ) {
      assertEquals( List.of(), p.overlayWarnings() );
    }
    PackageRefusedException e = refused( DECLARED, "not a zip".getBytes() );
    assertTrue( e.getMessage().contains( "no jar in pdi/ holds" ), e.getMessage() );
  }
}
