/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** File helpers for staging and applying. */
final class Fs {

  static final ObjectMapper JSON = new ObjectMapper();

  private Fs() {
  }

  static boolean exists( Path p ) {
    return Files.exists( p, LinkOption.NOFOLLOW_LINKS );
  }

  /** Deletes a file or a folder with everything in it; nothing when it isn't there. Links are deleted, not followed. */
  static void deleteTree( Path p ) throws IOException {
    if ( !exists( p ) ) {
      return;
    }
    if ( !Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) ) {
      Files.delete( p );
      return;
    }
    List<Path> all;
    try ( Stream<Path> w = Files.walk( p ) ) {
      all = w.sorted( Comparator.reverseOrder() ).toList();
    }
    for ( Path q : all ) {
      Files.deleteIfExists( q );
    }
  }

  /** Copies a file or a folder tree to {@code to}, which must not exist. Links are not followed. */
  static void copyTree( Path from, Path to ) throws IOException {
    if ( !Files.isDirectory( from, LinkOption.NOFOLLOW_LINKS ) ) {
      Files.createDirectories( to.getParent() );
      Files.copy( from, to, LinkOption.NOFOLLOW_LINKS );
      return;
    }
    List<Path> all;
    try ( Stream<Path> w = Files.walk( from ) ) {
      all = w.toList();
    }
    for ( Path q : all ) {
      Path target = to.resolve( from.relativize( q ).toString() );
      if ( Files.isDirectory( q, LinkOption.NOFOLLOW_LINKS ) ) {
        Files.createDirectories( target );
      } else {
        Files.createDirectories( target.getParent() );
        Files.copy( q, target, LinkOption.NOFOLLOW_LINKS );
      }
    }
  }

  /** Writes JSON to a new file next to {@code file}, then renames it over {@code file}. */
  static void writeJson( Path file, JsonNode node ) throws IOException {
    Files.createDirectories( file.getParent() );
    Path tmp = Files.createTempFile( file.getParent(), "." + file.getFileName(), ".tmp" );
    try {
      JSON.writerWithDefaultPrettyPrinter().writeValue( tmp.toFile(), node );
      Files.move( tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  static void move( Path from, Path to ) throws IOException {
    Files.createDirectories( to.getParent() );
    Files.move( from, to, StandardCopyOption.ATOMIC_MOVE );
  }
}
