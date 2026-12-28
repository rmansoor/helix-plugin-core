/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The built-in database types (a Kettle or platform {@code databaseType}) that a connector replaced in Helix 1.1, and
 * the connector that did (CWBA-999, CWBA-998). One copy, read by the platform's connections upgrade and by
 * helix-connectors-kettle's types inside the server, so the two can't disagree.
 *
 * <p>The table is explicit, not derived from a descriptor's {@code kettleType}: several connectors share a Kettle type
 * (POSTGRESQL is postgresql's, not alloydb's or cockroachdb's; MSSQLNATIVE is sqlserver's, not synapse's).
 */
public final class BuiltInTypes {

  /** Built-in type short name to the id of the connector that replaces it. */
  public static final Map<String, String> CONNECTOR_OF_TYPE = Map.ofEntries(
    Map.entry( "POSTGRESQL", "postgresql" ),
    Map.entry( "GREENPLUM", "greenplum" ),
    Map.entry( "REDSHIFT", "redshift" ),
    Map.entry( "MSSQLNATIVE", "sqlserver" ),
    Map.entry( "MSSQL", "sqlserver" ),
    Map.entry( "AZURESQLDB", "azuresql" ),
    Map.entry( "MYSQL", "mysql" ),
    Map.entry( "MARIADB", "mariadb" ),
    Map.entry( "SNOWFLAKEHV", "snowflake" ),
    Map.entry( "GOOGLEBIGQUERY", "bigquery-jdbc" ),
    Map.entry( "DATABRICKS", "databricks" ),
    Map.entry( "SQLITE", "sqlite" ),
    Map.entry( "EXASOL4", "exasol" ),
    Map.entry( "VERTICA", "vertica" ),
    Map.entry( "VERTICA5", "vertica" ) );

  /** The platform's own databases and the sample data: never moved to a connector. */
  public static final Set<String> PLATFORM_TYPES = Set.of( "HYPERSONIC", "H2" );

  private BuiltInTypes() {
  }

  /** The connector that replaces {@code type}, if any; empty for the platform's own types and unknown ones. */
  public static Optional<String> connectorOf( String type ) {
    return type == null ? Optional.empty() : Optional.ofNullable( CONNECTOR_OF_TYPE.get( type ) );
  }
}
