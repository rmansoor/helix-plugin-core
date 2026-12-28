/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Repository data of removed plugins that is still to be deleted (CWBA-573). A plugin's manifest can name data in the
 * server's repository ({@code data[].root = repository}, below {@code etc/}). "Remove data too" can't delete it while
 * the apply step runs, because the repository isn't up yet. So the apply step writes it down here
 * ({@code .plugin-manager/repository-cleanup.json}), and the server deletes it once its repository is up, then calls
 * {@link #done}.
 *
 * <p>An entry whose plugin is installed again before the server got to it is dropped, not deleted: the install wins.
 */
public final class RepositoryCleanup {

  /** One repository path to delete. */
  public record Entry( String plugin, String path, String stagedAt ) {
    /** The path as the repository names it: {@code /etc/...}. */
    public String repositoryPath() {
      return "/" + path;
    }
  }

  /** Below etc/, relative, no empty, "." or ".." segments, no backslashes. */
  private static final Pattern PATH = Pattern.compile( "^etc(/(?!\\.\\.?(/|$))[^/\\\\]+)+$" );

  private RepositoryCleanup() {
  }

  /** True when {@code path} is one this class accepts. */
  public static boolean valid( String path ) {
    return path != null && PATH.matcher( path ).matches();
  }

  /** Adds an entry; the caller holds the lock (the apply step). Adding the same plugin and path twice keeps one. */
  static void add( Layout layout, String plugin, String path, Clock clock ) throws IOException {
    if ( !valid( path ) ) {
      throw new IOException( "repository data path " + path + " is not below etc/" );
    }
    ArrayNode all = read( layout );
    for ( JsonNode e : all ) {
      if ( plugin.equals( e.path( "plugin" ).asText() ) && path.equals( e.path( "path" ).asText() ) ) {
        return;
      }
    }
    ObjectNode e = all.addObject();
    e.put( "plugin", plugin );
    e.put( "path", path );
    e.put( "stagedAt", Instant.now( clock ).toString() );
    write( layout, all );
  }

  /**
   * What is still to delete, in the order it was asked for. Entries of plugins that are installed again are dropped
   * here.
   */
  public static List<Entry> pending( Layout layout, Duration lockWait ) throws IOException {
    if ( !Files.exists( layout.repositoryCleanup() ) ) {
      return List.of();
    }
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      ArrayNode all = read( layout );
      ArrayNode keep = Fs.JSON.createArrayNode();
      List<Entry> out = new ArrayList<>();
      for ( JsonNode e : all ) {
        String plugin = e.path( "plugin" ).asText();
        String path = e.path( "path" ).asText();
        if ( Files.exists( layout.installedManifest( plugin ) ) || !valid( path ) ) {
          continue;
        }
        keep.add( e );
        out.add( new Entry( plugin, path, e.path( "stagedAt" ).asText( null ) ) );
      }
      if ( keep.isEmpty() ) {
        Files.deleteIfExists( layout.repositoryCleanup() );
      } else if ( keep.size() != all.size() ) {
        write( layout, keep );
      }
      return out;
    }
  }

  /** Marks an entry deleted (or found already gone). */
  public static void done( Layout layout, Entry entry, Duration lockWait ) throws IOException {
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      ArrayNode all = read( layout );
      ArrayNode keep = Fs.JSON.createArrayNode();
      for ( JsonNode e : all ) {
        if ( !( entry.plugin().equals( e.path( "plugin" ).asText() ) && entry.path().equals( e.path( "path" ).asText() ) ) ) {
          keep.add( e );
        }
      }
      if ( keep.isEmpty() ) {
        Files.deleteIfExists( layout.repositoryCleanup() );
      } else {
        write( layout, keep );
      }
    }
  }

  private static ArrayNode read( Layout layout ) throws IOException {
    if ( !Files.exists( layout.repositoryCleanup() ) ) {
      return Fs.JSON.createArrayNode();
    }
    JsonNode n = Fs.JSON.readTree( layout.repositoryCleanup().toFile() ).path( "entries" );
    return n.isArray() ? (ArrayNode) n.deepCopy() : Fs.JSON.createArrayNode();
  }

  private static void write( Layout layout, ArrayNode entries ) throws IOException {
    ObjectNode root = Fs.JSON.createObjectNode();
    root.put( "version", 1 );
    root.set( "entries", entries );
    Fs.writeJson( layout.repositoryCleanup(), root );
  }
}
