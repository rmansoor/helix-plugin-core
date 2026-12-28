/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.util.Locale;

/** A change staged for the next start. */
public enum Action {
  /** Put a plugin in place that isn't installed. */
  INSTALL,
  /** Replace an installed plugin, keeping the version it replaces. */
  UPGRADE,
  /** Put the kept previous version back; the version it replaces becomes the kept one. */
  ROLLBACK,
  /** Take a plugin out. Its folder is kept as the previous version, so it can be rolled back. */
  REMOVE;

  /** The name in {@code pending/<id>.json} and the history: {@code install}, {@code upgrade}, ... */
  public String json() {
    return name().toLowerCase( Locale.ROOT );
  }

  public static Action fromJson( String text ) {
    for ( Action a : values() ) {
      if ( a.json().equals( text ) ) {
        return a;
      }
    }
    throw new IllegalArgumentException( "unknown action " + text );
  }
}
