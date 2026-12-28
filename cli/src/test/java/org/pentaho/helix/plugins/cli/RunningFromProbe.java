/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import java.nio.file.Path;

/** Prints what {@code Main.runningFrom} finds for a folder, for {@link RunningFromTest}: "none" or the process. */
public final class RunningFromProbe {
  private RunningFromProbe() {
  }

  public static void main( String[] args ) {
    System.out.println( Main.runningFrom( Path.of( args[ 0 ] ) ).orElse( "none" ) );
  }
}
