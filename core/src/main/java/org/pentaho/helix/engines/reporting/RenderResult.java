/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.util.List;

/**
 * What a run produced (CWBA-875). The output itself went to the stream given to the call.
 *
 * @param pageCount the pages the whole report has, or -1 when the format has no pages or the engine did not count them
 * @param contentType the media type of the output
 * @param suggestedFileName a file name for a download, built from the report's name and the format's extension
 * @param warnings things the engine reported that did not stop the run; never null
 */
public record RenderResult( int pageCount, String contentType, String suggestedFileName, List<String> warnings ) {

  public RenderResult {
    if ( pageCount < -1 ) {
      throw new IllegalArgumentException( "pageCount is -1 (unknown) or a page count, not " + pageCount );
    }
    if ( contentType == null || contentType.isBlank() ) {
      throw new IllegalArgumentException( "A result has a content type" );
    }
    warnings = warnings == null ? List.of() : List.copyOf( warnings );
  }
}
