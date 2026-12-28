/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import java.io.InputStream;

/**
 * What the rest of Helix may ask of the Pipelines engine (CWBA-883). The Pipelines runtime plugin provides the
 * implementation; the scheduler, data-access, the REST resources and the Studio plugins call it and never touch an
 * engine class. Only JDK types and the types of this package cross the boundary.
 *
 * <p>Every call runs as the current user on the calling thread: the implementation applies that user's session and
 * permissions, and a run sees only what that user may. An implementation is safe for concurrent use. A run started by
 * {@link #submit} goes on after the call returns; {@link #status}, {@link #log} and {@link #stop} work on any thread.
 *
 * <p>A call that fails throws {@link PipelineException}; callers that find no service at all throw
 * {@link PipelineUnavailableException}.
 */
public interface PipelineService {

  /** The engine's version, such as {@code 11.1.0.0-SNAPSHOT}. */
  String engineVersion();

  /**
   * Reads a pipeline file's kind, name, description, named parameters and step plugin ids without running it. The
   * stream is read to its end and not closed.
   *
   * @throws PipelineException status 400 when the file is not a readable pipeline
   */
  PipelineInfo describe( InputStream pipelineFile ) throws PipelineException;

  /**
   * Starts a run on this server and returns at once.
   *
   * @throws PipelineException status 400 for a refused request (unknown parameter, unreadable pipeline), 403 when the
   *   user may not run it, 404 when it does not exist, 500 for any other failure
   */
  RunHandle submit( RunRequest request ) throws PipelineException;

  /** Where a run is. @throws PipelineException status 404 for an unknown run or one the user may not see */
  RunStatus status( String runId ) throws PipelineException;

  /** Asks a running run to stop. @throws PipelineException status 404 for an unknown run, 409 for one that has ended */
  void stop( String runId ) throws PipelineException;

  /**
   * A part of a run's log.
   *
   * @param runId the run
   * @param fromLine the first line wanted, counted from 0
   * @param maxLines the most lines to return, 1 or more
   * @throws PipelineException status 404 for an unknown run
   */
  LogPage log( String runId, long fromLine, int maxLines ) throws PipelineException;

  /**
   * Runs a transformation and returns the rows of its output step, up to the request's limit, then stops it.
   *
   * @throws PipelineException status 400 when the transformation has no or several output steps and none is named
   */
  RowPage dataset( DatasetRequest request ) throws PipelineException;
}
