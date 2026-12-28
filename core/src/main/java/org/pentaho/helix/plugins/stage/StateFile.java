/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/**
 * {@code state.json}: {@code plugins} (what the manager installed, one object per id) and {@code history} (one event
 * per change, only ever appended). Written whole to a new file and renamed over the old one, so a reader never sees
 * half a file. Callers hold the {@link PluginLock}.
 *
 * <pre>
 * { "version": 1,
 *   "plugins": { "&lt;id&gt;": { "version": "1.2.0", "folder": "...", "sha256": "...", ... } },
 *   "history": [ { "at": "...", "by": "...", "action": "...", "id": "...", ... } ] }
 * </pre>
 */
public final class StateFile {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final Path file;

  public StateFile( Path file ) {
    this.file = file;
  }

  /** The whole file; an empty state when there is none yet. */
  public ObjectNode read() throws IOException {
    if ( !Files.isRegularFile( file ) ) {
      ObjectNode root = JSON.createObjectNode();
      root.put( "version", 1 );
      return root;
    }
    JsonNode node = JSON.readTree( file.toFile() );
    if ( !( node instanceof ObjectNode o ) ) {
      throw new IOException( file + " is not a JSON object" );
    }
    return o;
  }

  /** Adds one event to the history. Null values are left out. */
  public void append( Map<String, String> event ) throws IOException {
    ObjectNode root = read();
    put( root.withArray( "history" ).addObject(), event );
    write( root );
  }

  /** Sets a plugin's entry, or removes it when {@code entry} is null. */
  public void plugin( String id, Map<String, String> entry ) throws IOException {
    ObjectNode root = read();
    ObjectNode plugins = root.with( "plugins" );
    if ( entry == null ) {
      plugins.remove( id );
    } else {
      put( plugins.putObject( id ), entry );
    }
    write( root );
  }

  /** Both at once: one write, so a crash never leaves one without the other. */
  void record( String id, Map<String, String> entry, Map<String, String> event, String applyId ) throws IOException {
    ObjectNode root = read();
    ArrayNode history = root.withArray( "history" );
    for ( JsonNode e : history ) {
      if ( applyId != null && applyId.equals( e.path( "applyId" ).asText( null ) ) ) {
        return; // already recorded before a crash; the apply is being finished
      }
    }
    ObjectNode plugins = root.with( "plugins" );
    if ( entry == null ) {
      plugins.remove( id );
    } else {
      put( plugins.putObject( id ), entry );
    }
    put( history.addObject(), event );
    write( root );
  }

  private static void put( ObjectNode node, Map<String, String> values ) {
    values.forEach( ( k, v ) -> {
      if ( v != null ) {
        node.put( k, v );
      }
    } );
  }

  private void write( ObjectNode root ) throws IOException {
    Files.createDirectories( file.getParent() );
    Path tmp = Files.createTempFile( file.getParent(), ".state-", ".json" );
    try {
      JSON.writerWithDefaultPrettyPrinter().writeValue( tmp.toFile(), root );
      Files.move( tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }
}
