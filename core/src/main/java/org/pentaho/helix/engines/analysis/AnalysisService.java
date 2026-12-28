/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;

/**
 * What the rest of Helix may ask of the Analysis engine (CWBA-891). The Analysis runtime plugin provides the
 * implementation; data-access, the importer and exporter, the analysis web-service servlet that stays in the server,
 * and the Studio plugins call it and never touch an engine class. Only JDK types and the types of this package cross
 * the boundary.
 *
 * <p>Every call runs as the current user on the calling thread: the implementation applies that user's session and
 * role mapping, so catalogs, cubes and cells the user may not see are left out. An implementation is safe for
 * concurrent use.
 *
 * <p>A call that fails throws {@link AnalysisException}; callers that find no service at all throw
 * {@link AnalysisUnavailableException}.
 */
public interface AnalysisService {

  /** The engine's version, such as {@code 11.1.0.0-SNAPSHOT}. */
  String engineVersion();

  /** The catalogs, with their cubes, that the current user may see. */
  List<CatalogInfo> catalogs() throws AnalysisException;

  /**
   * The dimensions, hierarchies, levels and measures of a cube.
   *
   * @throws AnalysisException status 404 for an unknown catalog or cube (or one the user may not see)
   */
  CubeInfo describe( String catalog, String cube ) throws AnalysisException;

  /**
   * Runs an MDX query and returns axes and cells as plain values, cut at the request's limit.
   *
   * @throws AnalysisException status 400 for an MDX error, 404 for an unknown catalog, 403 when the user may not query it
   */
  CellGrid execute( MdxRequest request ) throws AnalysisException;

  /**
   * Handles one request of the analysis web service for the thin servlet that stays in the server: the request body
   * comes in, the response body goes out. The streams are not closed.
   *
   * @param request the request body
   * @param response where the response body goes
   * @param headers the request's headers that matter to the engine (such as the content type), by name
   */
  void webService( InputStream request, OutputStream response, Map<String, String> headers ) throws AnalysisException;

  /**
   * Empties the engine's caches.
   *
   * @param catalogOrNull the catalog to flush, or null for all of them
   */
  void flushCache( String catalogOrNull ) throws AnalysisException;

  /**
   * Adds a schema to a catalog, or replaces it. Used by the importer and the data source wizard. The stream is read to
   * its end and not closed.
   *
   * @param catalog the catalog's name
   * @param schemaXml the schema file
   * @param dataSource the name of the data source its cubes read from; null for the one the schema names
   * @param overwrite whether an existing catalog of that name may be replaced
   * @throws AnalysisException status 409 when the catalog exists and {@code overwrite} is false, 400 for a schema the
   *   engine cannot read
   */
  void putSchema( String catalog, InputStream schemaXml, String dataSource, boolean overwrite ) throws AnalysisException;

  /** Removes a catalog. @throws AnalysisException status 404 when it does not exist */
  void removeSchema( String catalog ) throws AnalysisException;
}
