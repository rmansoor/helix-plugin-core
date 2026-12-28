/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

/** What a pipeline file holds (CWBA-883). */
public enum PipelineKind {
  /** A transformation ({@code .ktr}): moves and changes rows. */
  TRANSFORMATION( "ktr" ),
  /** A job ({@code .kjb}): runs steps in order, including transformations. */
  JOB( "kjb" );

  private final String fileExtension;

  PipelineKind( String fileExtension ) {
    this.fileExtension = fileExtension;
  }

  /** The file name extension, without the dot. */
  public String fileExtension() {
    return fileExtension;
  }

  /** The kind a file name stands for, judged by its extension (case does not matter); null when it is neither. */
  public static PipelineKind ofFileName( String fileName ) {
    if ( fileName != null ) {
      String lower = fileName.toLowerCase( java.util.Locale.ROOT );
      for ( PipelineKind kind : values() ) {
        if ( lower.endsWith( "." + kind.fileExtension ) ) {
          return kind;
        }
      }
    }
    return null;
  }
}
