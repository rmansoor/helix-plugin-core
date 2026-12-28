/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class BuiltInTypesTest {

  @Test
  void theTableIsPinned() {
    assertEquals( 15, BuiltInTypes.CONNECTOR_OF_TYPE.size() );
    assertEquals( Optional.of( "postgresql" ), BuiltInTypes.connectorOf( "POSTGRESQL" ) );
    assertEquals( Optional.of( "sqlserver" ), BuiltInTypes.connectorOf( "MSSQLNATIVE" ) );
    assertEquals( Optional.of( "sqlserver" ), BuiltInTypes.connectorOf( "MSSQL" ) );
    assertEquals( Optional.of( "vertica" ), BuiltInTypes.connectorOf( "VERTICA" ) );
    assertEquals( Optional.of( "vertica" ), BuiltInTypes.connectorOf( "VERTICA5" ) );
    assertEquals( Optional.of( "snowflake" ), BuiltInTypes.connectorOf( "SNOWFLAKEHV" ) );
    assertEquals( Optional.of( "bigquery-jdbc" ), BuiltInTypes.connectorOf( "GOOGLEBIGQUERY" ) );
  }

  @Test
  void ownTypesAndOthersHaveNoConnector() {
    for ( String t : new String[] { "HYPERSONIC", "H2", "ORACLE", "DB2", "MONETDB", "ATHENA", "NOT_A_TYPE", "" } ) {
      assertEquals( Optional.empty(), BuiltInTypes.connectorOf( t ), t );
    }
    assertEquals( Optional.empty(), BuiltInTypes.connectorOf( null ) );
    assertTrue( BuiltInTypes.PLATFORM_TYPES.containsAll( java.util.List.of( "HYPERSONIC", "H2" ) ) );
    // a platform type is never also replaced
    BuiltInTypes.PLATFORM_TYPES.forEach( t -> assertFalse( BuiltInTypes.CONNECTOR_OF_TYPE.containsKey( t ), t ) );
  }

  @Test
  void aConnectorIdIsAValidPluginId() {
    for ( String id : BuiltInTypes.CONNECTOR_OF_TYPE.values() ) {
      assertTrue( id.matches( "^[a-z][a-z0-9-]{1,63}$" ), id );
    }
  }
}
