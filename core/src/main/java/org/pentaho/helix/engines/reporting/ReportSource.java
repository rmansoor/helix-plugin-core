/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.io.InputStream;

/**
 * The report to run or read (CWBA-875): a file in the repository, or the bytes of a report file with a name.
 *
 * <p>Exactly one is given. A stream is read once by the call it is passed to and is not closed by it.
 *
 * @param path the repository path of the report, such as {@code /public/Sales/Orders.prpt}; null when a stream is given
 * @param name for a stream, the file name (its extension tells the engine the report type); null for a path
 * @param content the report file's bytes; null for a path
 */
public record ReportSource( String path, String name, InputStream content ) {

  public ReportSource {
    boolean hasPath = path != null && !path.isBlank();
    boolean hasContent = content != null;
    if ( hasPath == hasContent ) {
      throw new IllegalArgumentException( "Give either the repository path of a report or the report file's content" );
    }
    if ( hasContent && ( name == null || name.isBlank() ) ) {
      throw new IllegalArgumentException( "A report given as content needs a file name" );
    }
    if ( hasPath && name != null ) {
      throw new IllegalArgumentException( "A name is only for a report given as content" );
    }
  }

  /** A report in the repository. */
  public static ReportSource ofPath( String path ) {
    return new ReportSource( path, null, null );
  }

  /** A report file's bytes. */
  public static ReportSource ofContent( String name, InputStream content ) {
    return new ReportSource( null, name, content );
  }
}
