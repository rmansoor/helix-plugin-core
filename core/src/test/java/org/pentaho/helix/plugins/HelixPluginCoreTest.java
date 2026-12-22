package org.pentaho.helix.plugins;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class HelixPluginCoreTest {

  @Test
  void statesAVersion() {
    assertFalse( HelixPluginCore.version().isBlank() );
  }
}
