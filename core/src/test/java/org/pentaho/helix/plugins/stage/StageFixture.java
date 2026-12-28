/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.pkg.TestPackages;
import org.pentaho.helix.plugins.sign.SignatureVerifier;

/** Packages and folders for the staging tests. */
final class StageFixture {

  static final Clock CLOCK = Clock.fixed( Instant.parse( "2026-12-22T10:00:00Z" ), ZoneOffset.UTC );
  static final SignatureVerifier.Verified UNSIGNED = new SignatureVerifier.Verified( Optional.empty() );

  private StageFixture() {
  }

  /** A server plugin with settings.xml and a plugin-root data folder "uploads". */
  static TestPackages server( String id, String version ) {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\"},\"settings\":[\"settings.xml\"],"
      + "\"data\":[{\"root\":\"plugin\",\"path\":\"uploads\"},{\"root\":\"system\",\"path\":\"" + id + "-secrets\","
      + "\"secret\":true}]}" );
    p.text( "server/plugin.xml", "<plugin name=\"" + id + "\"/>" );
    p.text( "server/version.txt", version );
    p.text( "server/settings.xml", "<settings>default " + version + "</settings>" );
    p.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    return p;
  }

  /** A server plugin that keeps its settings in the server's repository (CWBA-573). */
  static TestPackages withRepositoryData( String id, String version ) {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\"},"
      + "\"data\":[{\"root\":\"repository\",\"path\":\"etc/" + id + "/connections.json\",\"secret\":true}]}" );
    p.text( "server/plugin.xml", "<plugin name=\"" + id + "\"/>" );
    p.text( "server/version.txt", version );
    p.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    return p;
  }

  /** A PDI plugin whose folder name differs from its id. */
  static TestPackages pdi( String id, String folder, String version ) {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"pdi\",\"license\":\"none\","
      + "\"requires\":{\"kettle\":[\"10.1\"]},\"pdi\":{\"folder\":\"" + folder + "\"}}" );
    p.text( "pdi/" + folder + ".jar", "jar " + version );
    p.text( "pdi/version.txt", version );
    p.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    return p;
  }

  static Stager.Staged stage( Layout layout, Path dir, TestPackages p, String id, String version, Action action )
    throws IOException, PackageRefusedException {
    // written once per folder: zip entries carry the time they were written, and the crash tests compare the
    // package checksum recorded in state.json across runs
    Path f = dir.resolve( id + "-" + version + ".hpk" );
    if ( !Files.exists( f ) ) {
      p.write( dir, id + "-" + version + ".hpk" );
    }
    try ( PluginPackage pkg = PluginPackage.open( f ) ) {
      return new Stager( layout, CLOCK ).stage( pkg, UNSIGNED, action, "admin", "file:" + f.getFileName() );
    }
  }

  /** Every file under a folder with its content, for comparing whole trees. */
  static TreeMap<String, String> tree( Path root ) throws IOException {
    TreeMap<String, String> out = new TreeMap<>();
    if ( !Files.exists( root ) ) {
      return out;
    }
    try ( Stream<Path> w = Files.walk( root ) ) {
      for ( Path p : (Iterable<Path>) w::iterator ) {
        String rel = root.relativize( p ).toString().replace( '\\', '/' );
        if ( rel.startsWith( Layout.ROOT + "/state.json" ) || rel.equals( Layout.ROOT + "/lock" )
          || rel.startsWith( Layout.ROOT + "/failed" ) ) {
          continue;
        }
        out.put( rel, Files.isRegularFile( p ) ? Files.readString( p ) : "/" );
      }
    }
    return out;
  }
}
