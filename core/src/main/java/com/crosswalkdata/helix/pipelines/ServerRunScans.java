/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package com.crosswalkdata.helix.pipelines;

import java.io.InputStream;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Data service scans as runs of the Helix server (CWDI-513). A data service reads the rows of one step of a published
 * pipeline, at the version it pins, for one SQL query. On a server whose workers take only the server's own runs (the
 * worker installed with the server is one), that read must be a run of the server: the worker claims the pipeline from
 * the server, sealed for it, like every other run.
 *
 * <p>Studio Pipelines owns those runs and provides this service; Helix Data Services uses it. Studio Pipelines lists
 * each scan in its runs (kind {@code scan}, the user, the service and the pinned version), audits it, and counts it in
 * the same per-user and fair-sharing limits as other runs. A scan is short-lived: it ends with its rows.
 *
 * <p>An optional service. The provider registers it as a bean in its {@code plugin.spring.xml}; a caller finds it with
 * {@code PentahoSystem.get( ServerRunScans.class )}. A {@code null} answer, or a {@link #version()} the caller doesn't
 * know, means "not available here": the caller falls back to whatever it did before, or says so.
 *
 * <p>Only JDK types and this interface's own types cross the boundary, so neither side needs the other's libraries.
 * The rows are an Arrow IPC stream as bytes; the caller reads them with its own Arrow library.
 */
public interface ServerRunScans {

  /** The version of this interface. A provider answers it from {@link #version()}; a caller checks it. */
  int VERSION = 1;

  /** The version of this interface the provider implements: {@link #VERSION} when it was built against this one. */
  int version();

  /**
   * Starts a scan. Returns once the scan is placed with the workers' coordinator, before any row; the first read of
   * {@link Scan#stream()} waits for the rows.
   *
   * @throws ScanException when the scan can't start; its {@link ScanException#reason()} says why
   */
  Scan open( Request request ) throws ScanException;

  /**
   * What to scan.
   *
   * @param user         the person the query is for: the pipeline is read with that person's rights, and the scan
   *                     counts for them in the limits
   * @param service      the data service's qualified name, for the run list and the audit
   * @param project      the service's project, for fair sharing; may be null
   * @param pipelinePath the repository path of the pipeline
   * @param version      the pipeline version the service pins (the repository's version id)
   * @param step         the step whose rows are the service's
   * @param parameters   pipeline parameters (from column filters the service maps to parameters); may be empty
   * @param scanJson     the scan as the workers' coordinator takes it, as JSON: {@code service}, {@code version},
   *                     {@code columns}, {@code pushDown}, {@code limit} and, for a cut result at the row limit,
   *                     {@code cutAtRowLimit}. The provider adds who it is for
   * @param maxRows      the most rows; reaching it fails the scan
   * @param maxBytes     the most bytes of record batches; reaching it fails the scan
   * @param maxSeconds   the most time; reaching it fails the scan
   */
  record Request( String user, String service, String project, String pipelinePath, String version, String step,
                  Map<String, String> parameters, String scanJson, long maxRows, long maxBytes, int maxSeconds ) {

    private static final Pattern NAME = Pattern.compile( "[A-Za-z_][A-Za-z0-9_.-]{0,127}" );

    public Request {
      requireText( user, "user" );
      requireText( service, "service" );
      requireText( pipelinePath, "pipelinePath" );
      requireText( version, "version" );
      requireText( step, "step" );
      requireText( scanJson, "scanJson" );
      if ( !pipelinePath.startsWith( "/" ) ) {
        throw new IllegalArgumentException( "pipelinePath must be a repository path" );
      }
      parameters = parameters == null ? Map.of() : Map.copyOf( parameters );
      for ( String name : parameters.keySet() ) {
        if ( !NAME.matcher( name ).matches() ) {
          throw new IllegalArgumentException( "parameters has an invalid name: '" + name + "'" );
        }
      }
      if ( maxRows < 1 || maxBytes < 1 || maxSeconds < 1 ) {
        throw new IllegalArgumentException( "maxRows, maxBytes and maxSeconds must be at least 1" );
      }
    }

    private static void requireText( String value, String name ) {
      if ( value == null || value.isBlank() ) {
        throw new IllegalArgumentException( name + " is required" );
      }
    }
  }

  /**
   * One scan going on. Read {@link #stream()} to its Arrow end-of-stream marker, then call {@link #finish()}: a scan
   * succeeded only when {@code finish} says so. Close it in every case; closing before the end stops the pipeline on
   * the worker.
   */
  interface Scan extends AutoCloseable {

    /**
     * The rows: an Arrow IPC stream (schema, record batches, end-of-stream marker). The first read waits until the
     * worker starts sending. Read it without reading ahead past the end-of-stream marker (an Arrow stream reader on
     * this stream itself does that; no buffering stream around it): what follows is for {@link #finish()}. The
     * stream is buffered already.
     *
     * @throws ScanException when the scan was refused before any row
     */
    InputStream stream() throws ScanException;

    /**
     * How the scan ended. Call it after the stream's end-of-stream marker.
     *
     * @throws ScanException {@link ScanException.Reason#FAILED} when the scan failed after it started (the pipeline
     *                       failed, the worker was lost), {@link ScanException.Reason#LIMIT} when it reached a limit:
     *                       either way its rows must not be used as all of them. The one exception: a scan whose
     *                       {@code scanJson} asked for {@code "cutAtRowLimit": true} and stopped at its row limit
     *                       ends with an {@link Outcome#cut() Outcome that says it was cut} (CWDI-517)
     */
    Outcome finish() throws ScanException;

    /** Stops the scan from another thread; the worker stops the pipeline. */
    void cancel();

    /** Lets go of the scan; before its end, it is stopped. */
    @Override
    void close();
  }

  /**
   * How a scan ended.
   *
   * @param rows     the rows sent
   * @param bytes    the bytes of record batches sent
   * @param pushDown what the worker did with the push-down: {@code applied}, {@code none}, {@code version_mismatch},
   *                 {@code not_pushable} or {@code failed}; null when the worker didn't say
   * @param cut      the scan stopped at its row limit and its rows are the first ones only: set only when the scan
   *                 asked for a cut result ({@code "cutAtRowLimit": true} in its {@code scanJson}, CWDI-517). A caller
   *                 must then tell its user that the result is cut
   */
  record Outcome( long rows, long bytes, String pushDown, boolean cut ) {

    /** A whole scan. */
    public Outcome( long rows, long bytes, String pushDown ) {
      this( rows, bytes, pushDown, false );
    }

    /** Whether the worker read the source with the push-down. */
    public boolean pushedDown() {
      return "applied".equals( pushDown );
    }
  }

  /** A scan that couldn't start or didn't end well. Its message is for the caller's log and error; it holds no data. */
  final class ScanException extends Exception {

    private static final long serialVersionUID = 1L;

    /** Why. */
    public enum Reason {
      /** The user may not read the pipeline, or runs on workers aren't allowed for them. */
      NOT_ALLOWED,
      /** No such pipeline or version, or no such step in it. */
      NOT_FOUND,
      /** No worker can take it now: none is connected or approved, or all are busy. Worth trying again later. */
      NO_WORKER,
      /** A limit was reached: rows, bytes or time. */
      LIMIT,
      /** The scan failed after it started: the pipeline failed or the worker was lost. */
      FAILED,
      /** Runs on workers are switched off or not set up on this server. */
      UNAVAILABLE
    }

    private final Reason reason;

    public ScanException( Reason reason, String message ) {
      this( reason, message, null );
    }

    public ScanException( Reason reason, String message, Throwable cause ) {
      super( message, cause );
      this.reason = Objects.requireNonNull( reason, "reason" );
    }

    public Reason reason() {
      return reason;
    }
  }
}
