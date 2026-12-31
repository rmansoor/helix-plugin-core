/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.connector.testfolders.Chooser;
import org.pentaho.helix.plugins.connector.runtime.ConnectorClassLoader;

/** CWBA-1371: the server says which data folders administrators chose; connectors only read their own. */
class DataFoldersTest {

  @AfterEach
  void reset() {
    DataFolders.use( null );
  }

  @Test
  void nothingIsChosenUntilTheServerSays() {
    assertEquals( Optional.empty(), DataFolders.chosen( "duckdb" ) );
    Map<String, Path> chosen = Map.of( "duckdb", Path.of( "/data/duck" ) );
    DataFolders.use( id -> Optional.ofNullable( chosen.get( id ) ) );
    assertEquals( Optional.of( Path.of( "/data/duck" ) ), DataFolders.chosen( "duckdb" ) );
    assertEquals( Optional.empty(), DataFolders.chosen( "sqlite" ) );
  }

  @Test
  void aFailingSourceCountsAsNothingChosen() {
    DataFolders.use( id -> {
      throw new IllegalStateException( "store unreadable" );
    } );
    assertEquals( Optional.empty(), DataFolders.chosen( "duckdb" ) );
    DataFolders.use( id -> null );
    assertEquals( Optional.empty(), DataFolders.chosen( "duckdb" ) );
  }

  @Test
  void aConnectorCantChooseFolders() throws Exception {
    URL classes = Chooser.class.getProtectionDomain().getCodeSource().getLocation();
    try ( ConnectorClassLoader loader = new ConnectorClassLoader( "x", new URL[] { classes },
      getClass().getClassLoader(), List.of( "org.pentaho.helix.connector.spi." ) ) ) {
      Class<?> c = loader.loadClass( Chooser.class.getName() );
      assertEquals( loader, c.getClassLoader() );
      Runnable r = (Runnable) c.getConstructor().newInstance();
      assertThrows( SecurityException.class, r::run );
      // and through reflection
      InvocationTargetException e = assertThrows( InvocationTargetException.class,
        () -> c.getMethod( "run" ).invoke( r ) );
      assertInstanceOf( SecurityException.class, e.getCause() );
    }
    assertEquals( Optional.empty(), DataFolders.chosen( "duckdb" ) );
  }
}
