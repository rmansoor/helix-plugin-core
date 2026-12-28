/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.resolve;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.pentaho.helix.plugins.version.Version;

/**
 * What a Helix server provides, from {@code pentaho-solutions/system/.plugin-manager/provides.json}, which the server
 * build writes (CWBA-554). It is a plain file, so it reads the same with the server stopped or running.
 *
 * @param helix     the Helix version
 * @param platform  the platform (Pentaho) version
 * @param kettle    the Kettle version the server embeds
 * @param libraries every copy of the patched libraries
 */
public record ServerFacts( Version helix, Version platform, Version kettle, List<Library> libraries ) {

  /** Where the file is, below pentaho-solutions/system. */
  public static final String PATH = ".plugin-manager/provides.json";

  public record Library( String name, Version version, String path, String sha256 ) { }

  /** Reads provides.json from a server's {@code pentaho-solutions/system} folder. */
  public static ServerFacts read( Path systemFolder ) throws IOException {
    Path file = systemFolder.resolve( PATH );
    try ( InputStream in = Files.newInputStream( file ) ) {
      return read( in );
    } catch ( IOException | IllegalArgumentException e ) {
      throw new IOException( file + " can't be read: " + e.getMessage(), e );
    }
  }

  public static ServerFacts read( InputStream in ) throws IOException {
    JsonNode root = new ObjectMapper().readTree( in.readNBytes( 1 << 20 ) );
    if ( root == null || root.path( "schema" ).asInt() != 1 || !"helix-server".equals( root.path( "product" ).asText() ) ) {
      throw new IOException( "not a Helix server provides.json (schema 1)" );
    }
    List<Library> libs = new ArrayList<>();
    for ( JsonNode l : root.path( "libraries" ) ) {
      libs.add( new Library( l.path( "name" ).asText(), Version.parse( l.path( "version" ).asText() ),
        l.path( "path" ).asText(), l.path( "sha256" ).asText() ) );
    }
    return new ServerFacts( Version.parse( root.path( "helix" ).asText() ),
      Version.parse( root.path( "platform" ).asText() ), Version.parse( root.path( "kettle" ).asText() ),
      List.copyOf( libs ) );
  }

  /** The Kettle line, such as 11.1. */
  public String kettleLine() {
    return kettle.part( 0 ) + "." + kettle.part( 1 );
  }
}
