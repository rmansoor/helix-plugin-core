/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the rest of Helix may ask of the Reporting engine (CWBA-875). The Reporting runtime plugin provides the
 * implementation; the scheduler, data-access, the importer and the Studio plugins call it and never touch an engine
 * class. Only JDK types and the types of this package cross the boundary.
 *
 * <p>Every call runs as the current user on the calling thread: the implementation applies that user's session and
 * permissions, and reads and writes only what that user may. An implementation is safe for concurrent use.
 *
 * <p>A call that fails throws {@link ReportingException}; callers that find no service at all throw
 * {@link ReportingUnavailableException}.
 */
public interface ReportingService {

  /** The engine's version, such as {@code 11.1.0.0-SNAPSHOT}. */
  String engineVersion();

  /** The output formats this engine writes. */
  Set<ReportFormat> formats();

  /**
   * Runs a report and writes the output to {@code out}. The stream is flushed but not closed.
   *
   * @throws ReportingException status 400 for a refused request (unknown parameter, bad value, unsupported format),
   *   403 when the user may not read the report, 404 when it does not exist, 500 for any other failure
   */
  RenderResult render( RenderRequest request, OutputStream out ) throws ReportingException;

  /**
   * The parameters of a report with their choices, defaults and errors for the values given, to build a prompt.
   *
   * @param source the report
   * @param values the values chosen so far, by parameter name; may be empty
   * @param locale the locale for labels and choices; null for the server's default
   */
  ParameterSet parameters( ReportSource source, Map<String, Object> values, Locale locale ) throws ReportingException;

  /**
   * Reads a report file's title, description, author, locale and parameter names without running it. The stream is
   * read to its end and not closed.
   */
  ReportInfo describe( InputStream reportFile ) throws ReportingException;
}
