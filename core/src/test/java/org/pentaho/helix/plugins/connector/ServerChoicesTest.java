/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Property;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.PropertyType;

class ServerChoicesTest {

  @Test
  void onlyTheNamesAreGivenNeverTheValues() {
    assertEquals( List.of( "aws", "minio", "r2" ), ServerChoices.names(
      " aws, minio=http://localhost:9000 ,r2=https://acct.r2.cloudflarestorage.com", "aws" ) );
  }

  @Test
  void eachNameOnceInOrder() {
    assertEquals( List.of( "b", "a" ), ServerChoices.names( "b=1,a=2,b=3", null ) );
  }

  @Test
  void entriesThatAreNotNamesAreLeftOut() {
    assertEquals( List.of( "ok", "ok_2-x" ), ServerChoices.names( "ok,,=x,http://h=1,a b=2,ok_2-x=3,"
      + "x".repeat( 41 ) + "=4", null ) );
  }

  @Test
  void anEmptySettingGivesTheDefault() {
    assertEquals( List.of( "aws" ), ServerChoices.names( null, "aws" ) );
    assertEquals( List.of( "aws" ), ServerChoices.names( "  ", "aws" ) );
    assertEquals( List.of(), ServerChoices.names( null, null ) );
    assertEquals( List.of(), ServerChoices.names( null, "not a name" ) );
  }

  @Test
  void atMostAHundred() {
    StringBuilder b = new StringBuilder();
    for ( int i = 0; i < 150; i++ ) {
      b.append( "n" ).append( i ).append( ',' );
    }
    assertEquals( 100, ServerChoices.names( b.toString(), null ).size() );
  }

  @Test
  void aPropertysChoicesComeFromItsOwnSettingOnly() {
    Property p = new Property( "endpoint", "Endpoint", PropertyType.SERVER_CHOICE, false, "aws", false, List.of(),
      null, null, null, "helix.duckdb.s3Endpoints" );
    Map<String, String> settings = Map.of( "helix.duckdb.s3Endpoints", "aws,minio=http://localhost:9000",
      "helix.other", "secret=1" );
    assertEquals( List.of( "aws", "minio" ), ServerChoices.of( p, settings::get ) );
    Property text = new Property( "x", "X", PropertyType.STRING, false, null, false, List.of(), null, null, null );
    assertEquals( List.of(), ServerChoices.of( text, settings::get ) );
  }
}
