/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * The class loader of one connector (CWBA-618): its own jars first, then only the JDK and the packages the host shares
 * on purpose (the connector SPI). The web application's classes, and the libraries in WEB-INF/lib or tomcat/lib, are not
 * visible to the driver, so a driver's copy of Netty, Jackson or Guava can't clash with the server's, and the server's
 * can't leak into the driver.
 *
 * <p>Classes in the shared packages and in {@code java.*} always come from the parent, so the connector and the server
 * agree on them. Everything else comes from the connector's jars first and the JDK second.
 */
public final class ConnectorClassLoader extends URLClassLoader {

  static {
    ClassLoader.registerAsParallelCapable();
  }

  private final String connectorId;
  private final List<String> sharedPrefixes;
  private final ClassLoader host;

  /**
   * @param connectorId    for messages and the loader's name
   * @param jars           the connector's jars
   * @param host           the loader the shared packages come from (the server's)
   * @param sharedPrefixes package prefixes the connector shares with the server, each ending with a dot
   */
  public ConnectorClassLoader( String connectorId, URL[] jars, ClassLoader host, List<String> sharedPrefixes ) {
    super( "connector-" + connectorId, jars, new SharedOnly( host, sharedPrefixes ) );
    this.connectorId = connectorId;
    this.sharedPrefixes = List.copyOf( sharedPrefixes );
    this.host = host;
  }

  public String connectorId() {
    return connectorId;
  }

  @Override
  protected Class<?> loadClass( String name, boolean resolve ) throws ClassNotFoundException {
    synchronized ( getClassLoadingLock( name ) ) {
      Class<?> c = findLoadedClass( name );
      if ( c == null ) {
        if ( name.equals( DriverCleanup.class.getName() ) ) {
          c = defineFromHost( name );
        } else if ( name.startsWith( "java." ) || shared( name ) ) {
          c = getParent().loadClass( name );
        } else {
          try {
            c = findClass( name );
          } catch ( ClassNotFoundException notInJars ) {
            c = getParent().loadClass( name );
          }
        }
      }
      if ( resolve ) {
        resolveClass( c );
      }
      return c;
    }
  }

  @Override
  public URL getResource( String name ) {
    URL own = findResource( name );
    return own != null ? own : getParent().getResource( name );
  }

  @Override
  public Enumeration<URL> getResources( String name ) throws IOException {
    List<URL> all = new ArrayList<>( Collections.list( findResources( name ) ) );
    all.addAll( Collections.list( getParent().getResources( name ) ) );
    return Collections.enumeration( all );
  }

  private boolean shared( String className ) {
    return sharedPrefixes.stream().anyMatch( className::startsWith );
  }

  /**
   * Defines {@link DriverCleanup} inside this loader, from the bytes of the server's copy. Code in this loader is the
   * only code {@link java.sql.DriverManager} lets deregister the drivers that loaded here.
   */
  private Class<?> defineFromHost( String name ) throws ClassNotFoundException {
    String resource = name.replace( '.', '/' ) + ".class";
    try ( InputStream in = DriverCleanup.class.getClassLoader().getResourceAsStream( resource ) ) {
      if ( in == null ) {
        throw new ClassNotFoundException( name );
      }
      byte[] bytes = in.readAllBytes();
      return defineClass( name, bytes, 0, bytes.length );
    } catch ( IOException e ) {
      throw new ClassNotFoundException( name, e );
    }
  }

  @Override
  public String toString() {
    return "ConnectorClassLoader[" + connectorId + "]";
  }

  /** The parent: the JDK (the platform class loader), plus the shared packages from the host. */
  static final class SharedOnly extends ClassLoader {
    static {
      ClassLoader.registerAsParallelCapable();
    }

    private final ClassLoader host;
    private final List<String> prefixes;
    private final List<String> resourcePrefixes;

    SharedOnly( ClassLoader host, List<String> prefixes ) {
      super( "connector-shared", ClassLoader.getPlatformClassLoader() );
      for ( String p : prefixes ) {
        if ( !p.endsWith( "." ) || p.length() < 3 ) {
          throw new IllegalArgumentException( "a shared package prefix ends with a dot: " + p );
        }
      }
      this.host = host;
      this.prefixes = List.copyOf( prefixes );
      this.resourcePrefixes = prefixes.stream().map( p -> p.replace( '.', '/' ) ).toList();
    }

    @Override
    protected Class<?> loadClass( String name, boolean resolve ) throws ClassNotFoundException {
      if ( prefixes.stream().anyMatch( name::startsWith ) ) {
        return host.loadClass( name );
      }
      return super.loadClass( name, resolve );
    }

    @Override
    public URL getResource( String name ) {
      if ( resourcePrefixes.stream().anyMatch( name::startsWith ) ) {
        return host.getResource( name );
      }
      return super.getResource( name );
    }

    @Override
    public Enumeration<URL> getResources( String name ) throws IOException {
      if ( resourcePrefixes.stream().anyMatch( name::startsWith ) ) {
        return host.getResources( name );
      }
      return super.getResources( name );
    }
  }
}
