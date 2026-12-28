/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ConnectorHostTest {

  @AfterEach
  void clear() {
    ConnectorHost.setRegistry( null );
    ConnectorHost.setResolver( null );
  }

  @Test
  void nothingIsSetUntilAHostSetsIt() {
    assertTrue( ConnectorHost.registry().isEmpty() );
    assertTrue( ConnectorHost.resolver().isEmpty() );
    ConnectionResolver r = ( id, name ) -> Optional.empty();
    ConnectorHost.setResolver( r );
    assertEquals( r, ConnectorHost.resolver().orElseThrow() );
    ConnectorHost.setResolver( null );
    assertTrue( ConnectorHost.resolver().isEmpty() );
  }

  @Test
  void listenersHearOfEachChangeAndOneFailingDoesntStopTheOthers() {
    int[] heard = new int[ 1 ];
    Runnable bad = () -> {
      throw new IllegalStateException( "x" );
    };
    Runnable good = () -> heard[ 0 ]++;
    ConnectorHost.addListener( bad );
    ConnectorHost.addListener( good );
    try {
      ConnectorHost.setRegistry( null );
      ConnectorHost.changed();
      assertEquals( 2, heard[ 0 ] );
    } finally {
      ConnectorHost.removeListener( bad );
      ConnectorHost.removeListener( good );
    }
    ConnectorHost.changed();
    assertEquals( 2, heard[ 0 ] );
  }

  @Test
  void aResolvedConnectionNeverPrintsItsValuesAndCantChange() {
    Map<String, String> props = new HashMap<>( Map.of( "user", "ann", "password", "s3cret-value" ) );
    ConnectionResolver.Resolved r = new ConnectionResolver.Resolved( "jdbc:h2:mem:x", props );
    props.put( "password", "changed" );
    assertEquals( "s3cret-value", r.properties().get( "password" ) );
    assertEquals( "Resolved[properties=[password, user]]", r.toString() );
    assertFalse( r.toString().contains( "s3cret" ) );
    assertThrows( UnsupportedOperationException.class, () -> r.properties().put( "x", "y" ) );
    assertThrows( NullPointerException.class, () -> new ConnectionResolver.Resolved( null, Map.of() ) );
  }
}
