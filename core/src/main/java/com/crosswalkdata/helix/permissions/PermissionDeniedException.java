/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.permissions;

/** The current user doesn't hold a permission a plugin requires. A REST resource answers it with HTTP status 403. */
public class PermissionDeniedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** The HTTP status for this refusal. */
  public static final int STATUS = 403;

  private final String permissionId;

  public PermissionDeniedException( String permissionId ) {
    super( "You need the permission " + permissionId + "." );
    this.permissionId = permissionId;
  }

  /** The permission that is needed. */
  public String getPermissionId() {
    return permissionId;
  }
}
