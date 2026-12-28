/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** A second JVM for {@link CrashTest}: it is killed for real, or races the test for the lock. */
public final class StageChild {

  private StageChild() {
  }

  public static void main( String[] args ) throws Exception {
    Layout layout = Layout.server( Path.of( args[ 1 ] ) );
    switch ( args[ 0 ] ) {
      // applies, and after <step> steps says so and waits to be killed
      case "hang-after" -> {
        int step = Integer.parseInt( args[ 2 ] );
        Path marker = Path.of( args[ 3 ] );
        new Applier( layout, StageFixture.CLOCK ).afterStep( ( id, done, journaled ) -> {
          if ( done == step && !journaled ) {
            try {
              Files.writeString( marker, "at " + done );
              Thread.sleep( Long.MAX_VALUE );
            } catch ( Exception e ) {
              throw new IllegalStateException( e );
            }
          }
        } ).applyAll();
      }
      // takes the lock, says so, and holds it until killed
      case "hold-lock" -> {
        try ( PluginLock lock = PluginLock.acquire( layout, Duration.ofSeconds( 30 ) ) ) {
          Files.writeString( Path.of( args[ 2 ] ), "holding" );
          Thread.sleep( Long.MAX_VALUE );
        }
      }
      // waits for the go file, then applies
      case "apply-on" -> {
        Path go = Path.of( args[ 2 ] );
        while ( !Files.exists( go ) ) {
          Thread.sleep( 5 );
        }
        new Applier( layout, StageFixture.CLOCK ).applyAll();
      }
      default -> throw new IllegalArgumentException( args[ 0 ] );
    }
    System.exit( 0 );
  }
}
