/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * What {@link java.sql.DriverManager} sees of a connector's JDBC driver (CWBA-618). DriverManager only hands a caller
 * the drivers whose class the caller's class loader can see; this class lives with the server, so it is visible to every
 * caller, while the real driver stays in the connector's own loader.
 *
 * <p>It accepts only URLs that start with one of the connector's prefixes, loads the real driver on first use, runs
 * every call with the connector's loader as the thread's context class loader (drivers look up their own resources
 * through it), and refuses every call once the connector is unloaded.
 */
public final class DriverShim implements Driver {

  private final String connectorId;
  private final String handshakeProperty;
  private final int handshakeMillis;
  private final List<String> urlPrefixes;
  private volatile ClassLoader loader;
  private volatile Supplier<Driver> load;
  private volatile Driver driver;
  private volatile boolean closed;

  DriverShim( String connectorId, List<String> urlPrefixes, ClassLoader loader, Supplier<Driver> load ) {
    this( connectorId, urlPrefixes, loader, load, null, 0 );
  }

  /**
   * {@code handshakeProperty}: the driver's read-timeout property in milliseconds (such as MySQL's
   * {@code socketTimeout}). A driver with no sign-in timeout of its own would wait for ever on a host that takes the
   * connection and never answers; the shim sets that property to {@code handshakeMillis} for the sign-in, then puts the
   * read timeout back with {@link Connection#setNetworkTimeout} (to the value given, or none), so queries aren't cut.
   */
  DriverShim( String connectorId, List<String> urlPrefixes, ClassLoader loader, Supplier<Driver> load,
              String handshakeProperty, int handshakeMillis ) {
    this.handshakeProperty = handshakeProperty;
    this.handshakeMillis = handshakeMillis;
    this.connectorId = connectorId;
    this.urlPrefixes = List.copyOf( urlPrefixes );
    this.loader = loader;
    this.load = load;
  }

  public String connectorId() {
    return connectorId;
  }

  /** Whether the URL starts with one of the connector's prefixes. Doesn't load the driver. */
  public boolean handles( String url ) {
    return url != null && urlPrefixes.stream().anyMatch( url::startsWith );
  }

  Driver real() throws SQLException {
    if ( closed ) {
      throw new SQLException( "The connector " + connectorId + " is not installed any more", "08001" );
    }
    Driver d = driver;
    if ( d == null ) {
      synchronized ( this ) {
        d = driver;
        if ( d == null ) {
          Supplier<Driver> l = load;
          if ( l == null ) {
            throw new SQLException( "The connector " + connectorId + " is not installed any more", "08001" );
          }
          try {
            d = withLoader( l::get );
          } catch ( RuntimeException e ) {
            throw new SQLException( "The driver of connector " + connectorId + " can't be loaded: "
              + e.getMessage(), "08001", e );
          }
          driver = d;
        }
      }
    }
    return d;
  }

  boolean loaded() {
    return driver != null;
  }

  /** Refuses every later call and lets go of the driver and its loader. */
  void close() {
    close( false );
  }

  /**
   * Refuses every later call and lets go of the driver and its loader; with {@code closeDriver}, first closes the
   * driver when it is {@link AutoCloseable} (a driver that keeps threads or an HTTP client pool, such as Trino's, stops
   * them there; otherwise they would keep the connector's class loader in memory). Not for a native driver: its loader
   * and drivers are kept for the next load.
   */
  void close( boolean closeDriver ) {
    Driver d = driver;
    if ( closeDriver && d instanceof AutoCloseable c ) {
      try {
        withLoader( () -> {
          c.close();
          return null;
        } );
      } catch ( Exception | LinkageError ignored ) {
        // it may keep the loader in memory until the server stops
      }
    }
    closed = true;
    driver = null;
    load = null;
    loader = null;
  }

  /**
   * CWBA-1370: the files folder of a connection with these settings, from a driver that is a
   * {@link org.pentaho.helix.connector.spi.FilesFolder}; empty when the driver isn't one or the settings name none.
   */
  public Optional<Path> filesFolder( Map<String, String> settings ) throws SQLException {
    Driver d = real();
    if ( !( d instanceof org.pentaho.helix.connector.spi.FilesFolder f ) ) {
      return Optional.empty();
    }
    Optional<Path> folder = withLoader( () -> f.filesFolder( Map.copyOf( settings ) ) );
    return folder == null ? Optional.empty() : folder;
  }

  /**
   * CWBA-1371: the data folder in use, from a driver that is a {@link org.pentaho.helix.connector.spi.DataFolder};
   * empty when the driver isn't one.
   */
  public Optional<org.pentaho.helix.connector.spi.DataFolder.InUse> dataFolder() throws SQLException {
    Driver d = real();
    if ( !( d instanceof org.pentaho.helix.connector.spi.DataFolder f ) ) {
      return Optional.empty();
    }
    return Optional.ofNullable( withLoader( f::dataFolder ) );
  }

  @Override
  public Connection connect( String url, Properties info ) throws SQLException {
    if ( !handles( url ) ) {
      return null; // the JDBC contract: not our URL
    }
    Driver d = real();
    if ( handshakeProperty == null || handshakeMillis <= 0 ) {
      return withLoader( () -> d.connect( url, info ) );
    }
    Properties p = new Properties();
    if ( info != null ) {
      p.putAll( info );
    }
    String given = p.getProperty( handshakeProperty );
    int after = 0;
    try {
      after = given == null || given.isBlank() ? 0 : Math.max( 0, Integer.parseInt( given.trim() ) );
    } catch ( NumberFormatException e ) {
      after = 0;
    }
    p.setProperty( handshakeProperty, Integer.toString( after > 0 ? Math.min( after, handshakeMillis )
      : handshakeMillis ) );
    int readTimeout = after;
    return withLoader( () -> {
      Connection c = d.connect( url, p );
      if ( c != null ) {
        try {
          c.setNetworkTimeout( Runnable::run, readTimeout );
        } catch ( SQLException | UnsupportedOperationException e ) {
          // the driver can't change it: the sign-in timeout stays as the read timeout, which only ever cuts a query short
        }
      }
      return c;
    } );
  }

  @Override
  public boolean acceptsURL( String url ) throws SQLException {
    if ( !handles( url ) || closed ) {
      return false;
    }
    Driver d = real();
    return withLoader( () -> d.acceptsURL( url ) );
  }

  @Override
  public DriverPropertyInfo[] getPropertyInfo( String url, Properties info ) throws SQLException {
    Driver d = real();
    return withLoader( () -> d.getPropertyInfo( url, info ) );
  }

  @Override
  public int getMajorVersion() {
    Driver d = driver;
    return d == null ? 0 : d.getMajorVersion();
  }

  @Override
  public int getMinorVersion() {
    Driver d = driver;
    return d == null ? 0 : d.getMinorVersion();
  }

  @Override
  public boolean jdbcCompliant() {
    Driver d = driver;
    return d != null && d.jdbcCompliant();
  }

  @Override
  public Logger getParentLogger() throws SQLFeatureNotSupportedException {
    Driver d = driver;
    if ( d == null ) {
      throw new SQLFeatureNotSupportedException();
    }
    return d.getParentLogger();
  }

  @Override
  public String toString() {
    return "DriverShim[" + connectorId + "]";
  }

  interface Call<T, E extends Exception> {
    T run() throws E;
  }

  private <T, E extends Exception> T withLoader( Call<T, E> call ) throws E {
    Thread t = Thread.currentThread();
    ClassLoader before = t.getContextClassLoader();
    ClassLoader l = loader;
    if ( l != null ) {
      t.setContextClassLoader( l );
    }
    try {
      return call.run();
    } finally {
      t.setContextClassLoader( before );
    }
  }
}
