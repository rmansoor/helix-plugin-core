/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** CWBA-791: no log level makes the HTTP client loggers write request headers. */
class HttpHeaderLogsTest {

  @Test
  void headersAreNotWrittenEvenWhenALoggerIsTurnedDownAfterwards() {
    HttpHeaderLogs.hold();
    HttpHeaderLogs.hold(); // twice is the same as once
    assertTrue( HttpHeaderLogs.held() );

    for ( String name : HttpHeaderLogs.NAMES ) {
      Logger l = Logger.getLogger( name );
      List<LogRecord> written = new ArrayList<>();
      Handler h = new Handler() {
        @Override public void publish( LogRecord r ) {
          written.add( r );
        }
        @Override public void flush() { }
        @Override public void close() { }
      };
      h.setLevel( Level.ALL );
      l.addHandler( h );
      Level before = l.getLevel();
      try {
        l.setLevel( Level.ALL ); // an administrator, or a logging configuration read again
        l.fine( "Authorization: Bearer secret-token" );
        l.config( "Authorization: Bearer secret-token" );
        l.info( "connected" );
        assertEquals( List.of( "connected" ), written.stream().map( LogRecord::getMessage ).toList(), name );
      } finally {
        l.setLevel( before );
        l.removeHandler( h );
      }
    }
  }

  @Test
  void loadingConnectorsHoldsThem() throws Exception {
    org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.loadPlugins( List.of(),
      org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry.Options.defaults() );
    assertTrue( HttpHeaderLogs.held() );
  }
}
