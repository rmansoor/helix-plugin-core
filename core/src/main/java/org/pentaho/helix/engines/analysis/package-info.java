/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

/**
 * The Analysis engine's service interface (CWBA-891). Data-access, the importer and exporter, the analysis web-service
 * servlet in the server, and the Studio plugins call the Analysis engine (Mondrian) only through
 * {@link org.pentaho.helix.engines.analysis.AnalysisService}; the Analysis runtime plugin provides the implementation.
 * No class of the engine appears in this package: every parameter, result and exception is a JDK type or a type of this
 * package.
 *
 * <p>The olap4j API stays in the server as the shared API of the OLAP engines and is not behind this interface; code
 * that holds olap4j objects (the Reporting data sources, the Pipelines OLAP steps, Analytics Studio) keeps using it.
 *
 * <p>The runtime plugin registers its implementation as a bean in its {@code plugin.spring.xml}; a caller looks it up
 * with {@code PentahoSystem.get( AnalysisService.class )} and treats {@code null} as "the Analysis runtime plugin is not
 * installed" (see {@link org.pentaho.helix.engines.analysis.AnalysisUnavailableException}).
 */
package org.pentaho.helix.engines.analysis;
