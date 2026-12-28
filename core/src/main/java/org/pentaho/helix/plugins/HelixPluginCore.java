/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins;

/** Facts about this library itself. The package format and checks follow in CWBA-551 and CWBA-552. */
public final class HelixPluginCore {

  private HelixPluginCore() {
  }

  /** The library's version, from the jar manifest; "development" when run from classes. */
  public static String version() {
    String v = HelixPluginCore.class.getPackage().getImplementationVersion();
    return v == null ? "development" : v;
  }
}
