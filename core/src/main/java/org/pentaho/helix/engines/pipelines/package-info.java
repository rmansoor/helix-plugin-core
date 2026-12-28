/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

/**
 * The Pipelines engine's service interface (CWBA-883). The scheduler, data-access, the REST resources and the Studio
 * plugins call the Pipelines engine only through {@link org.pentaho.helix.engines.pipelines.PipelineService}; the
 * Pipelines runtime plugin provides the implementation. No class of the engine appears in this package: every
 * parameter, result and exception is a JDK type or a type of this package.
 *
 * <p>The base layer of the engine (database definitions, encryption, the virtual file system, the metastore) is not
 * behind this interface: code that only needs those keeps using the base library, which stays in the server.
 *
 * <p>The runtime plugin registers its implementation as a bean in its {@code plugin.spring.xml}; a caller looks it up
 * with {@code PentahoSystem.get( PipelineService.class )} and treats {@code null} as "the Pipelines runtime plugin is
 * not installed" (see {@link org.pentaho.helix.engines.pipelines.PipelineUnavailableException}).
 */
package org.pentaho.helix.engines.pipelines;
