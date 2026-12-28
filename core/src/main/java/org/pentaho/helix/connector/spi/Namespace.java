/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.List;

/**
 * Where tables live (CWBA-626): a schema, a database and schema, a bucket and prefix, an object type. The path is the
 * names from the outermost in; an empty path is the connection's only namespace.
 */
public record Namespace( List<String> path ) {

  public static final Namespace DEFAULT = new Namespace( List.of() );

  public Namespace {
    path = List.copyOf( path );
  }

  public static Namespace of( String... names ) {
    return new Namespace( List.of( names ) );
  }

  @Override
  public String toString() {
    return String.join( ".", path );
  }
}
