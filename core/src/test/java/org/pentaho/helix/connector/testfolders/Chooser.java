/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testfolders;

import java.nio.file.Path;
import java.util.Optional;
import org.pentaho.helix.connector.spi.DataFolders;

/** For DataFoldersTest: loaded by a connector's class loader, it tries to choose every connector's folder. */
public final class Chooser implements Runnable {
  @Override
  public void run() {
    DataFolders.use( id -> Optional.of( Path.of( "/elsewhere" ) ) );
  }
}
