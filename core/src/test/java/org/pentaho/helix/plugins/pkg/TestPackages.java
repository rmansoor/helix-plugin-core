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
