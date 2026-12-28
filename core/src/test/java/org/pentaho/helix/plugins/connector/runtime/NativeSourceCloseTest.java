/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.connector.spi.SourceConnector;

/**
 * CWBA-649: a native connector whose implementation is AutoCloseable is closed when it unloads, with its own class
 * loader as the context loader, so a client library's JVM-wide thread or pool (the MongoDB driver's buffer pool
 * pruner) stops and doesn't keep the loader in memory.
 */
class NativeSourceCloseTest {

  private static final String CLOSED = "helix.test.native.closed";
  private static final String SOURCE = """
    package com.example.closing;
    public class Closing implements org.pentaho.helix.connector.spi.SourceConnector, AutoCloseable {
      public org.pentaho.helix.connector.spi.ConnectorSession open(
          org.pentaho.helix.connector.spi.ConnectionSettings s, org.pentaho.helix.connector.spi.SecretResolver r,
          org.pentaho.helix.connector.spi.ConnectorContext c ) {
        throw new UnsupportedOperationException();
      }
      public void close() {
        System.setProperty( "%KEY%", Thread.currentThread().getContextClassLoader() == getClass().getClassLoader()
          ? "own loader" : "another loader" );
      }
    }
    """.replace( "%KEY%", CLOSED );

  @TempDir
  Path tmp;

  @AfterEach
  void clear() {
    System.clearProperty( CLOSED );
  }

  private Path install( boolean nativeCode ) throws Exception {
    Path src = tmp.resolve( "src/com/example/closing/Closing.java" );
    Files.createDirectories( src.getParent() );
    Files.writeString( src, SOURCE );
    Path out = Files.createDirectories( tmp.resolve( "classes" ) );
    JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
    String spi = Path.of( SourceConnector.class.getProtectionDomain().getCodeSource().getLocation().toURI() )
      .toString();
    assertEquals( 0, javac.run( null, null, null, "-d", out.toString(), "--release", "17", "-cp", spi,
      src.toString() ) );
    Path system = tmp.resolve( "system" );
    Path folder = Files.createDirectories( system.resolve( "connector-closing/connectors/closing/lib" ) ).getParent();
    Files.writeString( folder.resolve( "connector.json" ), """
      {"descriptorVersion":1,"id":"closing","name":"closing","category":"api","kind":"native",
       "native":{"factoryClass":"com.example.closing.Closing"},%DRIVER%
       "properties":[],"capabilities":["read"]}
      """.replace( "%DRIVER%", nativeCode ? "\"driver\":{\"source\":\"bundled\",\"nativeCode\":true}," : "" ) );
    try ( OutputStream o = Files.newOutputStream( folder.resolve( "lib/closing.jar" ) );
          JarOutputStream j = new JarOutputStream( o ) ) {
      Path c = out.resolve( "com/example/closing/Closing.class" );
      j.putNextEntry( new JarEntry( "com/example/closing/Closing.class" ) );
      j.write( Files.readAllBytes( c ) );
      j.closeEntry();
    }
    return system;
  }

  @Test
  void anAutoCloseableSourceIsClosedOnUnload() throws Exception {
    Path system = install( false );
    try ( ConnectorRegistry r = ConnectorRegistry.load( system, new ConnectorRegistry.Options(
      getClass().getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertEquals( List.of(), r.problems() );
      r.connector( "closing" ).orElseThrow().source().orElseThrow();
      assertNull( System.getProperty( CLOSED ) );
    }
    assertEquals( "own loader", System.getProperty( CLOSED ) );
  }

  @Test
  void aSourceNeverMadeIsLeftAlone() throws Exception {
    try ( ConnectorRegistry r = ConnectorRegistry.load( install( false ), new ConnectorRegistry.Options(
      getClass().getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertEquals( List.of(), r.problems() );
    }
    assertNull( System.getProperty( CLOSED ), "never made, so nothing to close" );
  }

  @Test
  void aSourceWithNativeCodeKeepsItsState() throws Exception {
    try ( ConnectorRegistry r = ConnectorRegistry.load( install( true ), new ConnectorRegistry.Options(
      getClass().getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) ) ) {
      assertEquals( List.of(), r.problems() );
      r.connector( "closing" ).orElseThrow().source().orElseThrow();
    }
    assertNull( System.getProperty( CLOSED ), "its loader is kept for the next load" );
  }
}
