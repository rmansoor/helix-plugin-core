/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.permissions;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.pentaho.helix.plugins.manifest.Manifest.Action;
import org.pentaho.helix.plugins.manifest.Manifest.Guarded;
import org.pentaho.helix.plugins.manifest.Manifest.ItemKind;

/** CWBA-1113: what a plugin's own code can check. */
class PermissionServiceTest {

  /** A user holding these permissions. */
  static PermissionService holding( String... ids ) {
    Set<String> held = Set.of( ids );
    return held::contains;
  }

  static final Guarded TYPE = new Guarded( ItemKind.CONTENT_TYPE, "ptest",
    Map.of( Action.VIEW, "ptest.use", Action.EDIT, "ptest.design" ), Map.of() );

  @Test
  void requireRefusesWithTheNeededPermissionAnd403() {
    PermissionDeniedException e = assertThrows( PermissionDeniedException.class,
      () -> holding( "ptest.use" ).require( "ptest.design" ) );
    assertEquals( "ptest.design", e.getPermissionId() );
    assertEquals( 403, PermissionDeniedException.STATUS );
    assertDoesNotThrow( () -> holding( "ptest.use" ).require( "ptest.use" ) );
  }

  @Test
  void anItemNeedsEveryPermissionItsActionNeeds() {
    assertTrue( holding( "ptest.use" ).isAllowed( TYPE, Action.VIEW ) );
    assertTrue( holding( "ptest.use" ).isAllowed( TYPE, Action.RUN ), "run inherits view's permission" );
    assertFalse( holding( "ptest.use" ).isAllowed( TYPE, Action.EDIT ) );
    assertFalse( holding( "ptest.design" ).isAllowed( TYPE, Action.EDIT ), "edit also needs view" );
    assertTrue( holding( "ptest.use", "ptest.design" ).isAllowed( TYPE, Action.EDIT ) );
  }

  @Test
  void anOpenItemNeedsNothing() {
    Guarded open = new Guarded( ItemKind.NEW_ITEM, "n", Map.of( Action.EDIT, "ptest.design" ), Map.of() );
    assertTrue( holding().isAllowed( new Guarded( ItemKind.MENU, "m", Map.of(), Map.of() ), Action.VIEW ) );
    assertFalse( holding().isAllowed( open, Action.EDIT ) );
  }
}
