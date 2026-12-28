/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import org.pentaho.helix.connector.spi.ConnectionSettings;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.SecretResolver;
import org.pentaho.helix.connector.spi.SourceConnector;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A sample native connector (CWBA-626): each table is a CSV file at {@code <url>/<table>.csv}. Settings: {@code url}
 * (http or https, no user name or password in it), {@code tables} (comma-separated names); secret {@code token} (sent
 * as a bearer token). The header row names the columns; {@code name:type} picks a portable type (string when left out).
 */
public class CsvHttpConnector implements SourceConnector {

  static final Pattern TABLE = Pattern.compile( "[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}" );

  @Override
  public ConnectorSession open( ConnectionSettings settings, SecretResolver secrets, ConnectorContext context ) {
    URI base;
    try {
      base = URI.create( settings.required( "url" ).trim() );
    } catch ( IllegalArgumentException e ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "The base URL isn't a URL" );
    }
    String scheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase( java.util.Locale.ROOT );
    if ( !scheme.equals( "http" ) && !scheme.equals( "https" ) || base.getHost() == null ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "The base URL must be an http or https URL" );
    }
    if ( base.getRawQuery() != null || base.getRawFragment() != null ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "The base URL can't have a query or fragment" );
    }
    if ( base.getRawUserInfo() != null ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG,
        "The base URL can't hold a user name or password; use the token" );
    }
    List<String> tables = new ArrayList<>( new LinkedHashSet<>( List.of( settings.required( "tables" )
      .split( "\\s*,\\s*" ) ) ) );
    tables.removeIf( String::isBlank );
    for ( String t : tables ) {
      if ( !TABLE.matcher( t ).matches() ) {
        throw new ConnectorException( ConnectorException.Reason.CONFIG, "A table name may hold only letters, digits,"
          + " _ . and -" );
      }
    }
    if ( tables.isEmpty() ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "The connection lists no tables" );
    }
    return new CsvHttpSession( base, tables, secrets, context );
  }
}
