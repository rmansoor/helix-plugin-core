/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.connector.spi.FilesFolder;

/** CWBA-1370: the shim asks a driver that is a FilesFolder where a connection's files folder is. */
class DriverShimFilesFolderTest {

  private ClassLoader seenLoader;

  private abstract static class Base implements Driver {
    public Connection connect( String url, Properties info ) {
      return null;
    }

    public boolean acceptsURL( String url ) {
      return true;
    }

    public DriverPropertyInfo[] getPropertyInfo( String url, Properties info ) {
      return new DriverPropertyInfo[ 0 ];
    }

    public int getMajorVersion() {
      return 1;
    }

    public int getMinorVersion() {
      return 0;
    }

    public boolean jdbcCompliant() {
      return false;
    }

    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
      throw new SQLFeatureNotSupportedException();
    }
  }

  private final class WithFiles extends Base implements FilesFolder {
    public Optional<Path> filesFolder( Map<String, String> settings ) throws SQLException {
      seenLoader = Thread.currentThread().getContextClassLoader();
      if ( "../out".equals( settings.get( "files" ) ) ) {
        throw new SQLException( "refused" );
      }
      String f = settings.get( "files" );
      return f == null ? Optional.empty() : Optional.of( Path.of( "/data", f ) );
    }
  }

  @Test
  void aFilesFolderDriverAnswersInTheConnectorsLoader() throws Exception {
    ClassLoader connectors = new ClassLoader( getClass().getClassLoader() ) { };
    DriverShim shim = new DriverShim( "x", List.of( "jdbc:x:" ), connectors, WithFiles::new );
    assertEquals( Optional.of( Path.of( "/data/sales/files" ) ), shim.filesFolder( Map.of( "files", "sales/files" ) ) );
    assertSame( connectors, seenLoader );
    assertEquals( Optional.empty(), shim.filesFolder( Map.of() ) );
    assertThrows( SQLException.class, () -> shim.filesFolder( Map.of( "files", "../out" ) ) );
  }

  private static final class WithDataFolder extends Base implements org.pentaho.helix.connector.spi.DataFolder {
    public InUse dataFolder() {
      return new InUse( Path.of( "/data/duck" ), Source.ADMINISTRATION, "x.root", "X_ROOT" );
    }
  }

  @Test
  void aDataFolderDriverSaysWhichFolderIsInUse() throws Exception {
    DriverShim shim = new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(), WithDataFolder::new );
    assertEquals( Optional.of( new org.pentaho.helix.connector.spi.DataFolder.InUse( Path.of( "/data/duck" ),
      org.pentaho.helix.connector.spi.DataFolder.Source.ADMINISTRATION, "x.root", "X_ROOT" ) ), shim.dataFolder() );
    assertEquals( Optional.empty(), new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(),
      () -> new Base() { } ).dataFolder() );
  }

  @Test
  void anyOtherDriverHasNoFilesFolder() throws Exception {
    DriverShim shim = new DriverShim( "x", List.of( "jdbc:x:" ), getClass().getClassLoader(), () -> new Base() { } );
    assertEquals( Optional.empty(), shim.filesFolder( Map.of( "files", "sales/files" ) ) );
  }
}
