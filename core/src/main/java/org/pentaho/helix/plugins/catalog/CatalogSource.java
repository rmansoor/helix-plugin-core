/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import org.pentaho.helix.plugins.PackageRefusedException;

/**
 * Where an installation reads the plugin catalog and its packages: the license portal ({@link PortalClient}, with the
 * server link token) or an internal mirror of it ({@link MirrorClient}, CWBA-568). Either way the catalog's signature is
 * checked with {@link PluginCatalog#read} against the installation's catalog keys, and every package against the
 * catalog's SHA-256, so a mirror is trusted no more than the network between it and the portal.
 */
public interface CatalogSource {

  /** {@code portal} or {@code mirror}. */
  String kind();

  /** The portal or mirror address, for messages and the record of where a package came from. */
  URI address();

  /** The catalog's bytes and their signature, unchecked. */
  PortalClient.Fetched catalog() throws IOException;

  /**
   * Downloads a version's package to {@code target}, refusing it when it is larger than {@code maxBytes} or isn't the
   * package the catalog names (its SHA-256). A partial or refused download never stays behind.
   */
  void download( PluginCatalog.Entry entry, Path target, long maxBytes ) throws IOException, PackageRefusedException;
}
