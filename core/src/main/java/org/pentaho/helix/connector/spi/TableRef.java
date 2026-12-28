/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.Objects;

/** A table in a namespace (CWBA-626). */
public record TableRef( Namespace namespace, String name ) {

  public TableRef {
    Objects.requireNonNull( namespace, "namespace" );
    Objects.requireNonNull( name, "name" );
  }

  public static TableRef of( String name ) {
    return new TableRef( Namespace.DEFAULT, name );
  }

  @Override
  public String toString() {
    return namespace.path().isEmpty() ? name : namespace + "." + name;
  }
}
