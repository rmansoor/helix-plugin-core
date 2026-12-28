/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * RFC 4180 records, read one at a time from a {@link Reader} (quoted fields may hold commas, quotes as "" and line
 * breaks). Never holds more than one record.
 */
final class CsvReader {

  /** The longest field it accepts, so a file without line breaks can't fill the memory. */
  static final int MAX_FIELD = 1 << 20;

  private final Reader in;
  private boolean done;

  CsvReader( Reader in ) {
    this.in = in.markSupported() ? in : new java.io.BufferedReader( in );
  }

  /** The next record's fields, or {@code null} at the end. */
  List<String> next() {
    if ( done ) {
      return null;
    }
    try {
      List<String> fields = new ArrayList<>();
      StringBuilder f = new StringBuilder();
      boolean quoted = false;
      boolean any = false;
      while ( true ) {
        int c = in.read();
        if ( c < 0 ) {
          done = true;
          if ( !any && f.length() == 0 && fields.isEmpty() ) {
            return null;
          }
          fields.add( f.toString() );
          return fields;
        }
        any = true;
        if ( quoted ) {
          if ( c == '"' ) {
            in.mark( 1 );
            int d = in.read();
            if ( d == '"' ) {
              f.append( '"' );
            } else {
              quoted = false;
              if ( d < 0 ) {
                done = true;
                fields.add( f.toString() );
                return fields;
              }
              in.reset();
            }
          } else {
            f.append( (char) c );
          }
        } else if ( c == '"' && f.length() == 0 ) {
          quoted = true;
        } else if ( c == ',' ) {
          fields.add( f.toString() );
          f.setLength( 0 );
        } else if ( c == '\n' ) {
          int last = f.length() - 1;
          if ( last >= 0 && f.charAt( last ) == '\r' ) {
            f.setLength( last );
          }
          fields.add( f.toString() );
          return fields;
        } else {
          f.append( (char) c );
        }
        if ( f.length() > MAX_FIELD ) {
          throw new IOException( "a field is longer than " + MAX_FIELD + " characters" );
        }
      }
    } catch ( IOException e ) {
      throw new UncheckedIOException( e );
    }
  }
}
