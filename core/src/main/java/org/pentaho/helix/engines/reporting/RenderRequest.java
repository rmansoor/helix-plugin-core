/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * What to run and how to write it (CWBA-875).
 *
 * @param source the report
 * @param format the output format
 * @param parameters the report's parameter values by name; values are JDK types (strings, numbers, dates, arrays and
 *   lists of them); never null (empty when the report takes none)
 * @param locale the locale of the output; null for the server's default
 * @param page for the paged formats, the one page to write, counted from 1; null for all pages
 * @param maxPages the most pages to write; null for no limit
 * @param maxRows the most rows a data query may return; null for no limit (the scheduler already limits rows this way)
 */
public record RenderRequest( ReportSource source, ReportFormat format, Map<String, Object> parameters, Locale locale,
                             Integer page, Integer maxPages, Integer maxRows ) {

  public RenderRequest {
    if ( source == null ) {
      throw new IllegalArgumentException( "A request needs a report" );
    }
    if ( format == null ) {
      throw new IllegalArgumentException( "A request needs an output format" );
    }
    parameters = parameters == null ? Map.of() : Collections.unmodifiableMap( new LinkedHashMap<>( parameters ) );
    requirePositive( "page", page );
    requirePositive( "maxPages", maxPages );
    requirePositive( "maxRows", maxRows );
  }

  private static void requirePositive( String what, Integer value ) {
    if ( value != null && value < 1 ) {
      throw new IllegalArgumentException( what + " must be 1 or more, not " + value );
    }
  }

  /** A request for the whole report in {@code format}, with no parameters and the default locale. */
  public static RenderRequest of( ReportSource source, ReportFormat format ) {
    return new RenderRequest( source, format, Map.of(), null, null, null, null );
  }

  /** The same request with these parameter values. */
  public RenderRequest withParameters( Map<String, Object> values ) {
    return new RenderRequest( source, format, values, locale, page, maxPages, maxRows );
  }
}
