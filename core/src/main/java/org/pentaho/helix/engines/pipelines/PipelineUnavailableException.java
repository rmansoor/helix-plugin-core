/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

/**
 * The Pipelines runtime plugin is not installed or did not start (CWBA-883). A caller that finds no
 * {@link PipelineService} throws this so the user gets one clear message and status 503.
 */
public class PipelineUnavailableException extends PipelineException {

  public static final String MESSAGE = "The Pipelines runtime plugin is not installed";

  public PipelineUnavailableException() {
    super( 503, MESSAGE );
  }
}
