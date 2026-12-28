/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.pkg;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds .hpk files for tests: files, then SHA256SUMS over them unless a test writes its own. */
public final class TestPackages {

  public final Map<String, byte[]> files = new LinkedHashMap<>();
  public String sums;

  public static TestPackages server( String id, String version ) {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\"}}" );
    p.text( "server/plugin.xml", "<plugin name=\"" + id + "\"/>" );
    p.text( "server/lib/" + id + ".jar", "jar bytes" );
    p.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    return p;
  }

  /** A server plugin that carries JDBC connectors (CWBA-617), each with a descriptor and a jar in its lib/. */
  public static TestPackages connectors( String id, String version, String... connectorIds ) {
    TestPackages p = new TestPackages();
    StringBuilder ids = new StringBuilder();
    for ( String c : connectorIds ) {
      ids.append( ids.length() == 0 ? "" : "," ).append( '"' ).append( c ).append( '"' );
      p.text( "server/connectors/" + c + "/connector.json", descriptor( c ) );
      p.text( "server/connectors/" + c + "/lib/" + c + "-driver.jar", "jar bytes" );
    }
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\"},\"provides\":{\"connectors\":[" + ids + "]}}" );
    p.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    return p;
  }

  /** A small valid JDBC connector descriptor with the given id. */
  public static String descriptor( String connectorId ) {
    return "{\"descriptorVersion\":1,\"id\":\"" + connectorId + "\",\"name\":\"" + connectorId + "\","
      + "\"category\":\"database\",\"kind\":\"jdbc\",\"jdbc\":{\"driverClass\":\"com.example.Driver\","
      + "\"urlTemplate\":\"jdbc:" + connectorId + ":{db}\",\"urlPrefixes\":[\"jdbc:" + connectorId + ":\"]},"
      + "\"properties\":[{\"name\":\"db\",\"label\":\"Database\",\"type\":\"string\"}],"
      + "\"capabilities\":[\"read\"]}";
  }

  /**
   * A PDI plugin (CWDI-507) with one step, {@code provides} extra fields written as given (for example
   * {@code "designerOverlays":[...]}), and its jar {@code pdi/<id>.jar} holding the given files.
   */
  public static TestPackages pdi( String id, String version, String step, String providesExtra, byte[] jar ) {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"pdi\",\"license\":\"none\","
      + "\"requires\":{\"kettle\":[\"11.1\"]},\"provides\":{\"steps\":[\"" + step + "\"]"
      + ( providesExtra.isEmpty() ? "" : "," + providesExtra ) + "}}" );
    p.bytes( "pdi/" + id + ".jar", jar );
    p.text( "sbom.json", "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":[]}" );
    return p;
  }

  /** A jar holding the given files: path, content, path, content, ... */
  public static byte[] jar( String... pathsAndContents ) throws IOException {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    try ( ZipOutputStream z = new ZipOutputStream( out ) ) {
      for ( int i = 0; i < pathsAndContents.length; i += 2 ) {
        z.putNextEntry( new ZipEntry( pathsAndContents[ i ] ) );
        z.write( pathsAndContents[ i + 1 ].getBytes( StandardCharsets.UTF_8 ) );
        z.closeEntry();
      }
    }
    return out.toByteArray();
  }

  public TestPackages bytes( String path, byte[] content ) {
    files.put( path, content );
    return this;
  }

  public TestPackages text( String path, String content ) {
    files.put( path, content.getBytes( StandardCharsets.UTF_8 ) );
    return this;
  }

  public String sumsText() {
    if ( sums != null ) {
      return sums;
    }
    StringBuilder b = new StringBuilder();
    new TreeMap<>( files ).forEach( ( path, bytes ) -> {
      if ( !path.equals( "SHA256SUMS.sig" ) ) {
        b.append( PluginPackage.sha256( bytes ) ).append( "  " ).append( path ).append( '\n' );
      }
    } );
    return b.toString();
  }

  public Path write( Path dir, String name ) throws IOException {
    Path file = dir.resolve( name );
    try ( OutputStream o = Files.newOutputStream( file ); ZipOutputStream z = new ZipOutputStream( o ) ) {
      for ( Map.Entry<String, byte[]> f : files.entrySet() ) {
        z.putNextEntry( new ZipEntry( f.getKey() ) );
        z.write( f.getValue() );
        z.closeEntry();
      }
      z.putNextEntry( new ZipEntry( "SHA256SUMS" ) );
      z.write( sumsText().getBytes( StandardCharsets.UTF_8 ) );
      z.closeEntry();
    }
    return file;
  }
}
