/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.pentaho.helix.plugins.pkg.PackageWriter;

/** Builds the .hpk files the kit's own tests install, the way a connector's build does. */
final class TestPackages {

  private TestPackages() {
  }

  /**
   * A connector plugin {@code connector-<id>} with {@code connectorJson} and {@code jars} in its lib/, and an SBOM
   * listing {@code sbomComponents} (a JSON array's contents).
   */
  static Path build( Path work, String id, String connectorJson, String sbomComponents, Path... jars )
    throws Exception {
    String pluginId = "connector-" + id;
    Path server = Files.createDirectories( work.resolve( pluginId + "-src/server" ) );
    Path lib = Files.createDirectories( server.resolve( "connectors/" + id + "/lib" ) );
    Files.writeString( server.resolve( "connectors/" + id + "/connector.json" ), connectorJson );
    Files.writeString( server.resolve( "plugin.xml" ), "<plugin name=\"" + pluginId + "\"/>" );
    for ( Path jar : jars ) {
      Files.copy( jar, lib.resolve( jar.getFileName() ) );
    }
    Path sbom = work.resolve( pluginId + "-src/sbom.json" );
    Files.writeString( sbom, "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[" + sbomComponents
      + "]}" );
    String manifest = "{\"manifestVersion\":1,\"id\":\"" + pluginId + "\",\"name\":\"Kit test " + id + "\","
      + "\"version\":\"0.1.0\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0-0 <2.0.0\"},\"provides\":{\"connectors\":[\"" + id + "\"]}}";
    return PackageWriter.manifest( manifest.getBytes( StandardCharsets.UTF_8 ) ).version( "0.1.0" ).server( server )
      .sbom( sbom ).writeTo( Files.createDirectories( work.resolve( "out" ) ) );
  }

  /** Where a class was loaded from: its jar, or its classes folder. */
  static Path codeSource( Class<?> c ) throws Exception {
    return Path.of( c.getProtectionDomain().getCodeSource().getLocation().toURI() );
  }
}
