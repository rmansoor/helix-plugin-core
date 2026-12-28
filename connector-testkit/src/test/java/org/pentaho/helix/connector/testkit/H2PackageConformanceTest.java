/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The package checks on their own (CWBA-1108), on H2's driver packaged as a connector plugin, with no database running:
 * the case of a connector whose database test can't run in the build.
 */
class H2PackageConformanceTest extends PackageConformance {

  private Path hpk;

  @Override
  protected String connectorId() {
    return "h2pkg";
  }

  @Override
  protected Path pluginPackage() throws Exception {
    if ( hpk == null ) {
      hpk = h2Package( Files.createTempDirectory( "h2pkg" ), "h2pkg" );
    }
    return hpk;
  }

  /** H2's driver as a JDBC connector plugin {@code connector-<id>}, as {@link H2ConformanceTest} builds it. */
  static Path h2Package( Path work, String id ) throws Exception {
    Path h2 = TestPackages.codeSource( org.h2.Driver.class );
    String version = org.h2.engine.Constants.VERSION;
    return TestPackages.build( work, id, """
      { "descriptorVersion": 1, "id": "%s", "name": "H2 (package test)", "category": "database", "kind": "jdbc",
        "jdbc": { "driverClass": "org.h2.Driver", "urlTemplate": "jdbc:h2:tcp://{host}:{port}/mem:{database}",
                  "urlPrefixes": ["jdbc:h2:tcp:"], "validationQuery": "SELECT 1" },
        "properties": [
          { "name": "host", "label": "Host", "type": "string", "required": true },
          { "name": "port", "label": "Port", "type": "int", "required": true },
          { "name": "database", "label": "Database", "type": "string", "required": true }
        ],
        "capabilities": ["read", "browse", "test"] }
      """.formatted( id ), "{\"type\":\"library\",\"name\":\"h2\",\"version\":\"" + version + "\"}", h2 );
  }
}
