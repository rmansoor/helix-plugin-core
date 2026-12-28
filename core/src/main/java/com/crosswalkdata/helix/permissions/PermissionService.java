/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.permissions;

import org.pentaho.helix.plugins.manifest.Manifest;

/**
 * Checks the current user's permissions, for a plugin's own code (CWBA-1113). The server enforces the guards in a
 * plugin's manifest by itself (menus, New items, file types, schedule types, admin tabs and REST paths are hidden or
 * refused); a plugin uses this for what a path can't express, such as one button inside its page.
 *
 * <p>The server registers the implementation; a plugin finds it with {@code PentahoSystem.get(
 * PermissionService.class )}. A {@code null} answer means a server older than plugin-declared permissions: treat every
 * permission as not held.
 *
 * <p>Every call is for the user of the calling thread. A permission that no installed, turned-on plugin declares is
 * never held, also by administrators: there is no bypass.
 */
public interface PermissionService {

  /** Whether the current user holds the permission. */
  boolean isAllowed( String permissionId );

  /**
   * Refuses unless the current user holds the permission.
   *
   * @throws PermissionDeniedException (HTTP status 403) when not
   */
  default void require( String permissionId ) {
    if ( !isAllowed( permissionId ) ) {
      throw new PermissionDeniedException( permissionId );
    }
  }

  /**
   * Whether the current user may do the action on an item, by its guards: every permission it needs (its own and
   * view's). An item nothing guards for the action is open.
   */
  default boolean isAllowed( Manifest.Guarded item, Manifest.Action action ) {
    return item.required( action ).stream().allMatch( this::isAllowed );
  }
}
