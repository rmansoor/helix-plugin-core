/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

/** How much a run logs (CWBA-883), from least to most. */
public enum LogLevel {
  NOTHING, ERROR, MINIMAL, BASIC, DETAILED, DEBUG, ROWLEVEL
}
