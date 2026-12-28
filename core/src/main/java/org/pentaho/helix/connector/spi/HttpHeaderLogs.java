/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.List;
import java.util.logging.Filter;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Holds the java.util.logging loggers that write whole HTTP requests, headers included, at INFO (CWBA-791). Turned
 * down to FINE or below, the JDK's {@code HttpURLConnection} logger and Google's {@code HttpTransport} logger write
 * every request header, so a bearer token or a signed key ends up in the log. Anything that sends credentials over
 * these clients calls {@link #hold()}: the host when it loads connectors, the platform when it starts its cloud storage,
 * and a connector when it loads its driver.
 *
 * <p>Each logger is set to INFO and gets a filter that drops records below INFO, so a level set later (a logging
 * configuration that is read again, an administrator turning a logger up) still writes no headers. The loggers are
 * kept here, so the JVM doesn't collect them and forget their level. Loggers are global to the JVM: holding them once
 * holds them for every plugin and connector in it.
 */
public final class HttpHeaderLogs {

  /** The loggers that write HTTP headers at FINE or below. */
  public static final List<String> NAMES = List.of(
    "sun.net.www.protocol.http.HttpURLConnection",
    "com.google.api.client.http.HttpTransport",
    "org.apache.http.headers",
    "org.apache.http.wire",
    // gRPC over shaded Netty (Google's Spanner and BigQuery Storage clients) writes the metadata, the token among it
    "io.grpc.netty.shaded.io.grpc.netty.NettyClientHandler",
    "io.grpc.netty.shaded.io.netty.handler.codec.http2" );

  /** Drops records below INFO; keeps any filter the logger already had. */
  private static final class AtLeastInfo implements Filter {
    private final Filter before;

    AtLeastInfo( Filter before ) {
      this.before = before;
    }

    @Override
    public boolean isLoggable( java.util.logging.LogRecord r ) {
      return r.getLevel().intValue() >= Level.INFO.intValue() && ( before == null || before.isLoggable( r ) );
    }
  }

  private static final List<Logger> HELD = NAMES.stream().map( Logger::getLogger ).toList();

  private HttpHeaderLogs() {
  }

  /** Sets each logger to INFO and filters out what is below it. Safe to call any number of times, from any thread. */
  public static synchronized void hold() {
    for ( Logger l : HELD ) {
      if ( l.getLevel() == null || l.getLevel().intValue() < Level.INFO.intValue() ) {
        l.setLevel( Level.INFO );
      }
      if ( !( l.getFilter() instanceof AtLeastInfo ) ) {
        l.setFilter( new AtLeastInfo( l.getFilter() ) );
      }
    }
  }

  /** Whether every logger is held: at INFO or above, with the filter. */
  public static boolean held() {
    return HELD.stream().allMatch( l -> l.getLevel() != null && l.getLevel().intValue() >= Level.INFO.intValue()
      && l.getFilter() instanceof AtLeastInfo );
  }
}
