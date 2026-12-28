/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

/**
 * Size limits for reading and unpacking a package, so a package can't fill a disk or the memory. The defaults are
 * well above today's largest plugin (studio-pipelines, about 120 MB unpacked).
 *
 * @param packageBytes  largest .hpk file
 * @param fileBytes     largest single file inside it, unpacked
 * @param unpackedBytes all files together, unpacked
 * @param entries       number of entries (files and folders)
 */
public record Limits( long packageBytes, long fileBytes, long unpackedBytes, int entries ) {

  public static final Limits DEFAULT = new Limits( 512L << 20, 256L << 20, 1L << 30, 20_000 );
}
