/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.io.InputStream;

/**
 * The pipeline to read or run (CWBA-883): a file in the repository, or the bytes of a pipeline file with a name.
 *
 * <p>Exactly one is given. A stream is read once by the call it is passed to and is not closed by it. The kind
 * (transformation or job) is judged by the file name's extension.
 *
 * @param path the repository path, such as {@code /public/etl/load_orders.ktr}; null when a stream is given
 * @param name for a stream, the file name; null for a path
 * @param content the pipeline file's bytes; null for a path
 */
public record PipelineSource( String path, String name, InputStream content ) {

  public PipelineSource {
    boolean hasPath = path != null && !path.isBlank();
    boolean hasContent = content != null;
    if ( hasPath == hasContent ) {
      throw new IllegalArgumentException( "Give either the repository path of a pipeline or the pipeline file's content" );
    }
    if ( hasContent && ( name == null || name.isBlank() ) ) {
      throw new IllegalArgumentException( "A pipeline given as content needs a file name" );
    }
    if ( hasPath && name != null ) {
      throw new IllegalArgumentException( "A name is only for a pipeline given as content" );
    }
    String fileName = hasPath ? path : name;
    if ( PipelineKind.ofFileName( fileName ) == null ) {
      throw new IllegalArgumentException( "A pipeline file ends in .ktr (transformation) or .kjb (job): " + fileName );
    }
  }

  /** A pipeline in the repository. */
  public static PipelineSource ofPath( String path ) {
    return new PipelineSource( path, null, null );
  }

  /** A pipeline file's bytes. */
  public static PipelineSource ofContent( String name, InputStream content ) {
    return new PipelineSource( null, name, content );
  }

  /** Transformation or job, from the file name. */
  public PipelineKind kind() {
    return PipelineKind.ofFileName( path != null ? path : name );
  }
}
