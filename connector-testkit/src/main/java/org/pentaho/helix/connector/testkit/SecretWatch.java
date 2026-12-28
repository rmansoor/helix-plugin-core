/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Everything a connector could leak a secret into while the kit runs: standard out and error (where most logging ends
 * up in a test), java.util.logging, and every exception the kit sees, with its causes and suppressed ones. Out and
 * error still reach the console.
 */
final class SecretWatch implements AutoCloseable {

  private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
  private final List<String> texts = new ArrayList<>();
  private final PrintStream out;
  private final PrintStream err;
  private final Handler handler;
  private final Level rootLevel;

  SecretWatch() {
    out = System.out;
    err = System.err;
    System.setOut( new PrintStream( new Tee( out, captured ), true, StandardCharsets.UTF_8 ) );
    System.setErr( new PrintStream( new Tee( err, captured ), true, StandardCharsets.UTF_8 ) );
    Logger root = Logger.getLogger( "" );
    rootLevel = root.getLevel();
    root.setLevel( Level.ALL );
    handler = new Handler() {
      @Override
      public void publish( LogRecord r ) {
        synchronized ( texts ) {
          texts.add( r.getLoggerName() + " " + r.getMessage() + " " + java.util.Arrays.toString( r.getParameters() ) );
        }
        if ( r.getThrown() != null ) {
          saw( r.getThrown() );
        }
      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }
    };
    handler.setLevel( Level.ALL );
    root.addHandler( handler );
  }

  /** Records an exception's text, its causes' and the ones it suppressed. */
  void saw( Throwable t ) {
    Map<Throwable, Boolean> seen = new IdentityHashMap<>();
    List<Throwable> todo = new ArrayList<>( List.of( t ) );
    while ( !todo.isEmpty() ) {
      Throwable x = todo.remove( todo.size() - 1 );
      if ( x == null || seen.put( x, true ) != null ) {
        continue;
      }
      synchronized ( texts ) {
        texts.add( x.toString() );
        texts.add( String.valueOf( x.getLocalizedMessage() ) );
      }
      todo.add( x.getCause() );
      todo.addAll( List.of( x.getSuppressed() ) );
    }
  }

  /** The secrets (four characters or more) found anywhere, as "where: which", or an empty list. */
  List<String> leaks( Collection<String> secrets ) {
    String all;
    synchronized ( texts ) {
      all = captured.toString( StandardCharsets.UTF_8 ) + "\n" + String.join( "\n", texts );
    }
    List<String> found = new ArrayList<>();
    for ( String s : secrets ) {
      if ( s != null && s.length() >= 4 && all.contains( s ) ) {
        int at = all.indexOf( s );
        String line = all.substring( Math.max( 0, all.lastIndexOf( '\n', at ) + 1 ), at );
        found.add( "a secret value shows after \"" + ( line.length() > 80 ? line.substring( line.length() - 80 ) : line )
          + "\"" );
      }
    }
    return found;
  }

  @Override
  public void close() {
    System.setOut( out );
    System.setErr( err );
    Logger root = Logger.getLogger( "" );
    root.removeHandler( handler );
    root.setLevel( rootLevel );
  }

  private static final class Tee extends OutputStream {
    private final OutputStream a;
    private final ByteArrayOutputStream b;

    Tee( OutputStream a, ByteArrayOutputStream b ) {
      this.a = a;
      this.b = b;
    }

    @Override
    public void write( int c ) {
      synchronized ( b ) {
        b.write( c );
      }
      try {
        a.write( c );
      } catch ( java.io.IOException ignored ) {
        // the console went away; the capture is what matters
      }
    }

    @Override
    public void write( byte[] buf, int off, int len ) {
      synchronized ( b ) {
        b.write( buf, off, len );
      }
      try {
        a.write( buf, off, len );
      } catch ( java.io.IOException ignored ) {
        // as above
      }
    }

    @Override
    public void flush() throws java.io.IOException {
      a.flush();
    }
  }
}
