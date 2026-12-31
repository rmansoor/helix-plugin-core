/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.nio.file.Path;
import java.sql.SQLException;

/**
 * A JDBC connector that keeps its connections' files in a folder on the server (CWBA-1371), such as DuckDB and SQLite.
 * Its driver class implements this, and its {@code connector.json} lists the {@code data-folder} capability, so that
 * Administration can show the folder in use and choose another one ({@link DataFolders}).
 */
public interface DataFolder {

  /** Where the folder in use comes from, in the order a connector looks: the first one set wins. */
  enum Source { PROPERTY, ENVIRONMENT, ADMINISTRATION, DEFAULT }

  /**
   * The folder in use, where it comes from, and the names of the system property and environment variable that win
   * over a folder chosen in Administration.
   */
  record InUse( Path folder, Source source, String property, String environment ) { }

  /**
   * The folder a new connection uses now; made when it is the default and isn't there.
   *
   * @throws SQLException when the folder that applies can't be used (the message says which and why)
   */
  InUse dataFolder() throws SQLException;
}
