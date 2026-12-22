package org.pentaho.helix.plugins.connector.runtime;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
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
  private final List<String> urlPrefixes;
  private volatile ClassLoader loader;
  private volatile Supplier<Driver> load;
  private volatile Driver driver;
  private volatile boolean closed;

  DriverShim( String connectorId, List<String> urlPrefixes, ClassLoader loader, Supplier<Driver> load ) {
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
    closed = true;
    driver = null;
    load = null;
    loader = null;
  }

  @Override
  public Connection connect( String url, Properties info ) throws SQLException {
    if ( !handles( url ) ) {
      return null; // the JDBC contract: not our URL
    }
    Driver d = real();
    return withLoader( () -> d.connect( url, info ) );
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
