/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;

/**
 * The fixed set of types a native connector speaks (CWBA-626), so every consumer (datasets, Kettle, reports) maps them
 * the same way. A value is {@code null} or the Java class named here.
 */
public enum PortableType {
  /** {@link String}. */
  STRING( String.class ),
  /** {@link Long}. */
  INTEGER( Long.class ),
  /** {@link BigDecimal}, with the column's precision and scale. */
  DECIMAL( BigDecimal.class ),
  /** {@link Double}. */
  DOUBLE( Double.class ),
  /** {@link Boolean}. */
  BOOLEAN( Boolean.class ),
  /** {@link LocalDate}. */
  DATE( LocalDate.class ),
  /** {@link LocalDateTime}: a timestamp without a zone. */
  TIMESTAMP( LocalDateTime.class ),
  /** {@link OffsetDateTime}: a timestamp with its offset. */
  TIMESTAMP_TZ( OffsetDateTime.class ),
  /** {@code byte[]}. */
  BINARY( byte[].class ),
  /** {@link String} holding a JSON document. */
  JSON( String.class );

  private final Class<?> javaType;

  PortableType( Class<?> javaType ) {
    this.javaType = javaType;
  }

  /** The class of this type's values. */
  public Class<?> javaType() {
    return javaType;
  }

  /** Whether {@code value} is a value of this type ({@code null} always is). */
  public boolean accepts( Object value ) {
    return value == null || javaType.isInstance( value );
  }

  /** The name used in descriptors and messages: lower case, {@code timestamp-tz}. */
  public String json() {
    return name().toLowerCase( java.util.Locale.ROOT ).replace( '_', '-' );
  }

  /** The type with that {@link #json()} name, or {@code null}. */
  public static PortableType fromJson( String name ) {
    if ( name == null ) {
      return null;
    }
    for ( PortableType t : values() ) {
      if ( t.json().equals( name.trim().toLowerCase( java.util.Locale.ROOT ) ) ) {
        return t;
      }
    }
    return null;
  }
}
