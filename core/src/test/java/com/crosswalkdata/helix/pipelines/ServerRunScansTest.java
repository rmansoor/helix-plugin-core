/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.pipelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** CWDI-513: the scan service's contract, which both sides build against without each other's libraries. */
class ServerRunScansTest {

  private static ServerRunScans.Request request( Map<String, String> parameters, long maxRows ) {
    return new ServerRunScans.Request( "suzy", "main.sales", "main", "/public/hds/sales.ktr", "1.0", "Output",
      parameters, "{\"service\":\"main.sales\"}", maxRows, 1_000_000, 60 );
  }

  @Test
  void aRequestNeedsItsPartsAndKeepsACopyOfTheParameters() {
    Map<String, String> p = new HashMap<>( Map.of( "REGION", "eu" ) );
    ServerRunScans.Request r = request( p, 10 );
    p.put( "OTHER", "x" );
    assertEquals( Map.of( "REGION", "eu" ), r.parameters() );
    assertEquals( Map.of(), request( null, 10 ).parameters() );
    assertThrows( IllegalArgumentException.class, () -> request( Map.of( "bad name", "x" ), 10 ) );
    assertThrows( IllegalArgumentException.class, () -> request( Map.of(), 0 ) );
    assertThrows( IllegalArgumentException.class, () -> new ServerRunScans.Request( " ", "s", null, "/p.ktr", "1.0",
      "Output", Map.of(), "{}", 1, 1, 1 ) );
    assertThrows( IllegalArgumentException.class, () -> new ServerRunScans.Request( "suzy", "s", null, "p.ktr", "1.0",
      "Output", Map.of(), "{}", 1, 1, 1 ) );
  }

  @Test
  void anOutcomeSaysWhetherThePushDownWasApplied() {
    assertTrue( new ServerRunScans.Outcome( 3, 100, "applied" ).pushedDown() );
    assertFalse( new ServerRunScans.Outcome( 3, 100, "version_mismatch" ).pushedDown() );
    assertFalse( new ServerRunScans.Outcome( 3, 100, null ).pushedDown() );
    assertFalse( new ServerRunScans.Outcome( 3, 100, null ).cut(), "a scan is whole unless it says otherwise" );
    assertTrue( new ServerRunScans.Outcome( 3, 100, "applied", true ).cut() );
  }

  @Test
  void anExceptionAlwaysHasAReason() {
    assertEquals( ServerRunScans.ScanException.Reason.NO_WORKER,
      new ServerRunScans.ScanException( ServerRunScans.ScanException.Reason.NO_WORKER, "busy" ).reason() );
    assertThrows( NullPointerException.class, () -> new ServerRunScans.ScanException( null, "x" ) );
  }

  /** Only JDK types and the interface's own types cross the boundary. */
  @Test
  void onlyJdkTypesAndItsOwnCrossTheBoundary() {
    for ( Class<?> c : new Class<?>[] { ServerRunScans.class, ServerRunScans.Scan.class } ) {
      for ( Method m : c.getDeclaredMethods() ) {
        check( m.getGenericReturnType() );
        for ( Type t : m.getGenericParameterTypes() ) {
          check( t );
        }
        for ( Class<?> e : m.getExceptionTypes() ) {
          check( e );
        }
      }
    }
    for ( Class<?> r : new Class<?>[] { ServerRunScans.Request.class, ServerRunScans.Outcome.class } ) {
      for ( RecordComponent rc : r.getRecordComponents() ) {
        check( rc.getGenericType() );
      }
    }
  }

  private static void check( Type t ) {
    String name = t.getTypeName();
    for ( String part : name.split( "[<>,\\s]+" ) ) {
      if ( part.isEmpty() || !part.contains( "." ) ) {
        continue;
      }
      assertTrue( part.startsWith( "java." ) || part.startsWith( ServerRunScans.class.getName() ),
        "a type from outside the JDK and the interface: " + part );
    }
  }
}
