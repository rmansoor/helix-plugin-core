/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

/** What a write did (CWBA-626). */
public record WriteResult( long rowsWritten ) { }
