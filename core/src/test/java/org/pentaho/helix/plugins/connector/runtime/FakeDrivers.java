/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Builds throwaway JDBC driver jars for the registry tests: a driver that registers itself with DriverManager when it
 * loads (as most real drivers do), answers {@code jdbc:fakedb:} URLs, and reports through its connection what its class
 * loader can see. Each jar carries its own build of {@code com.example.shared.Lib}, so two connectors can carry
 * different versions of the same library.
 */
final class FakeDrivers {

  static final String DRIVER = "com.example.fakedb.FakeDriver";

  private static final String LIB = """
    package com.example.shared;
    public final class Lib {
      public static String version() { return "%VERSION%"; }
    }
    """;

  /** A message bundle, as many real drivers have: the JDK's bundle cache keeps it, and so its loader, softly. */
  private static final String MESSAGES = """
    package com.example.fakedb;
    public final class Messages extends java.util.ListResourceBundle {
      protected Object[][] getContents() { return new Object[][] { { "refused", "refused by the fake database" } }; }
    }
    """;

  /** A second driver class in the same jar that registers itself when it initialises, as ClickHouse's legacy one does. */
  static final String LEGACY = "com.example.fakedb.LegacyDriver";

  private static final String LEGACY_SOURCE = """
    package com.example.fakedb;
    import java.sql.*;
    import java.util.Properties;
    public final class LegacyDriver implements Driver {
      static {
        try { DriverManager.registerDriver( new LegacyDriver() ); } catch ( SQLException e ) { throw new ExceptionInInitializerError( e ); }
      }
      public Connection connect( String url, Properties info ) { return null; }
      public boolean acceptsURL( String url ) { return false; }
      public DriverPropertyInfo[] getPropertyInfo( String url, Properties info ) { return new DriverPropertyInfo[ 0 ]; }
      public int getMajorVersion() { return 1; }
      public int getMinorVersion() { return 0; }
      public boolean jdbcCompliant() { return false; }
      public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getLogger( "fakedb" ); }
    }
    """;

  private static final String DRIVER_SOURCE = """
    package com.example.fakedb;
    import java.sql.*;
    import java.util.Properties;
    public final class FakeDriver implements Driver {
      static final java.util.ResourceBundle MESSAGES = java.util.ResourceBundle.getBundle( "com.example.fakedb.Messages" );
      static {
        try { DriverManager.registerDriver( new FakeDriver() ); } catch ( SQLException e ) { throw new ExceptionInInitializerError( e ); }
      }
      static boolean sees( String name ) {
        try { Class.forName( name, false, FakeDriver.class.getClassLoader() ); return true; } catch ( ClassNotFoundException e ) { return false; }
      }
      public Connection connect( String url, Properties info ) throws SQLException {
        if ( !acceptsURL( url ) ) { return null; }
        if ( Thread.currentThread().getContextClassLoader() != FakeDriver.class.getClassLoader() ) {
          throw new SQLException( "the context class loader is not the driver's" );
        }
        if ( "fail".equals( info.getProperty( "mode" ) ) ) {
          throw new SQLException( MESSAGES.getString( "refused" ) );
        }
        final String user = info.getProperty( "user" );
        return (Connection) java.lang.reflect.Proxy.newProxyInstance( FakeDriver.class.getClassLoader(),
          new Class<?>[] { Connection.class }, ( p, m, a ) -> {
            switch ( m.getName() ) {
              case "getCatalog": return com.example.shared.Lib.version();
              case "getSchema": return user;
              case "getClientInfo":
                return a != null && a.length == 1 ? String.valueOf( sees( (String) a[ 0 ] ) ) : null;
              case "isClosed": return false;
              case "close": return null;
              case "toString": return "FakeConnection";
              case "hashCode": return System.identityHashCode( p );
              case "equals": return p == a[ 0 ];
              default: throw new SQLFeatureNotSupportedException( m.getName() );
            }
          } );
      }
      public boolean acceptsURL( String url ) { return url != null && url.startsWith( "jdbc:fakedb:" ); }
      public DriverPropertyInfo[] getPropertyInfo( String url, Properties info ) { return new DriverPropertyInfo[ 0 ]; }
      public int getMajorVersion() { return %MAJOR%; }
      public int getMinorVersion() { return 0; }
      public boolean jdbcCompliant() { return false; }
      public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getLogger( "fakedb" ); }
    }
    """;

  private FakeDrivers() {
  }

  /** Compiles the fake driver with library version {@code version} into {@code jar}. */
  static Path jar( Path work, Path jar, int version ) throws IOException {
    Path src = Files.createTempDirectory( work, "src" );
    Path out = Files.createTempDirectory( work, "classes" );
    Path lib = src.resolve( "com/example/shared/Lib.java" );
    Path drv = src.resolve( "com/example/fakedb/FakeDriver.java" );
    Path msg = src.resolve( "com/example/fakedb/Messages.java" );
    Path legacy = src.resolve( "com/example/fakedb/LegacyDriver.java" );
    Files.createDirectories( lib.getParent() );
    Files.createDirectories( drv.getParent() );
    Files.writeString( lib, LIB.replace( "%VERSION%", String.valueOf( version ) ) );
    Files.writeString( drv, DRIVER_SOURCE.replace( "%MAJOR%", String.valueOf( version ) ) );
    Files.writeString( msg, MESSAGES );
    Files.writeString( legacy, LEGACY_SOURCE );
    JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
    if ( javac == null ) {
      throw new IllegalStateException( "the tests need a JDK (javac)" );
    }
    int rc = javac.run( null, null, null, "-d", out.toString(), "--release", "17", lib.toString(), drv.toString(),
      msg.toString(), legacy.toString() );
    if ( rc != 0 ) {
      throw new IllegalStateException( "javac failed: " + rc );
    }
    Files.createDirectories( jar.getParent() );
    try ( OutputStream o = Files.newOutputStream( jar ); JarOutputStream j = new JarOutputStream( o ) ) {
      List<Path> classes = new ArrayList<>();
      try ( Stream<Path> s = Files.walk( out ) ) {
        s.filter( Files::isRegularFile ).sorted().forEach( classes::add );
      }
      for ( Path c : classes ) {
        j.putNextEntry( new JarEntry( out.relativize( c ).toString().replace( '\\', '/' ) ) );
        j.write( Files.readAllBytes( c ) );
        j.closeEntry();
      }
      j.putNextEntry( new JarEntry( "fakedb.properties" ) );
      j.write( ( "version=" + version ).getBytes( StandardCharsets.UTF_8 ) );
      j.closeEntry();
    }
    return jar;
  }

  /** A descriptor for a fake connector that accepts {@code jdbc:fakedb:<id>:} URLs. */
  static String descriptor( String id, String driverClass ) {
    return """
      {"descriptorVersion":1,"id":"%ID%","name":"%ID%","category":"database","kind":"jdbc",
       "jdbc":{"driverClass":"%CLASS%","urlTemplate":"jdbc:fakedb:%ID%:{db}","urlPrefixes":["jdbc:fakedb:%ID%:"]},
       "properties":[{"name":"db","label":"Database","type":"string"},
                     {"name":"password","label":"Password","type":"string","secret":true}],
       "capabilities":["read","write"]}
      """.replace( "%ID%", id ).replace( "%CLASS%", driverClass );
  }

  /** Installs connector {@code id} with the fake driver of {@code version} under {@code system/<plugin>/connectors/}. */
  static Path install( Path work, Path system, String plugin, String id, int version ) throws IOException {
    Path folder = system.resolve( plugin ).resolve( "connectors" ).resolve( id );
    Files.createDirectories( folder );
    Files.writeString( folder.resolve( "connector.json" ), descriptor( id, DRIVER ) );
    jar( work, folder.resolve( "lib/fakedb-" + version + ".jar" ), version );
    return folder;
  }
}
