/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class HelixPluginCoreTest {

  @Test
  void statesAVersion() {
    assertFalse( HelixPluginCore.version().isBlank() );
  }
}
