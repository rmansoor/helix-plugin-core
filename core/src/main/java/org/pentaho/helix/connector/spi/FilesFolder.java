/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;

/**
 * A JDBC connector whose connections read and write files in a folder on the server (CWBA-1370), such as DuckDB's
 * files folder. Its driver class implements this, and its {@code connector.json} lists the {@code files} capability;
 * the server then lets people who may change a connection upload, replace, list and delete files in that folder.
 *
 * <p>Only the connector knows where a connection's folder is and how it is guarded, so it answers; the server does the
 * file work, inside the folder only.
 */
public interface FilesFolder {

  /**
   * The files folder of a connection with these settings (the connection's properties, by name), on this server,
   * checked by the connector's own rules (inside the connector's folder, no link leading outside) and made when it
   * isn't there; empty when the settings name no files folder.
   *
   * @throws SQLException when the settings name a folder the connector refuses
   */
  Optional<Path> filesFolder( Map<String, String> settings ) throws SQLException;
}
