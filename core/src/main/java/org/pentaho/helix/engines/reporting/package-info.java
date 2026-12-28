/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

/**
 * The Reporting engine's service interface (CWBA-875). Core, the scheduler, data-access and the Studio plugins call the
 * Reporting engine only through {@link org.pentaho.helix.engines.reporting.ReportingService}; the Reporting runtime
 * plugin provides the implementation. No class of the engine appears in this package: every parameter, result and
 * exception is a JDK type or a type of this package, so a caller never needs the engine on its class path.
 *
 * <p>The runtime plugin registers its implementation as a bean in its {@code plugin.spring.xml}; a caller looks it up
 * with {@code PentahoSystem.get( ReportingService.class )} and treats {@code null} as "the Reporting runtime plugin is
 * not installed" (see {@link org.pentaho.helix.engines.reporting.ReportingUnavailableException}). This library has no
 * dependency on the platform, so the lookup is the caller's.
 */
package org.pentaho.helix.engines.reporting;
