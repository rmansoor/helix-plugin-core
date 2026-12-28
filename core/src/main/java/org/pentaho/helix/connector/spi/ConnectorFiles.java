/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Files a connector may read and write, given by the host (CWBA-652): those of the one VFS connection the connection
 * names (a {@code vfs-connection} property), as the acting user (the schedule's owner for a scheduled run). The host
 * binds both before the connector sees this; a connector can't name another VFS connection or another user. Reads need
 * the VFS connection's READ access and writes its WRITE access; the host checks them on every call.
 *
 * <p><b>Paths</b> are relative to the VFS connection's root and use {@code /}. The host refuses an absolute path, a
 * {@code .} or {@code ..} segment, a backslash, a control character and an empty segment, with reason {@code CONFIG}.
 * A missing file or folder is {@code NOT_FOUND}; a refused access is {@code AUTH}; a storage error is
 * {@code UNREACHABLE} or {@code OTHER}. Messages name the path, never a credential.
 *
 * <p>Implementations are thread-safe. A stream from {@link #read} must be closed by the connector.
 */
public interface ConnectorFiles {

  /**
   * One file or folder.
   *
   * @param path     relative to the VFS connection's root
   * @param size     bytes, or -1 for a folder or when the store doesn't say
   * @param modified null when the store doesn't say
   */
  record Entry( String path, boolean folder, long size, Instant modified ) { }

  /**
   * One page of a listing.
   *
   * @param nextPage the token of the next page, or null after the last one
   */
  record Listing( List<Entry> entries, String nextPage ) {
    public Listing {
      entries = List.copyOf( entries );
    }
  }

  /**
   * The entries directly in {@code folder} ({@code ""} for the root) whose name matches {@code glob} (null for all; the
   * glob syntax of {@link java.nio.file.FileSystem#getPathMatcher} without the {@code glob:} prefix, on names only), at
   * most {@code limit} of them (1 to 10,000), from {@code pageToken} (null for the first page).
   */
  Listing list( String folder, String glob, int limit, String pageToken );

  /** The file or folder at {@code path}, or empty when there is none. */
  Optional<Entry> stat( String path );

  /** The content of the file at {@code path}. */
  InputStream read( String path );

  /**
   * Writes {@code content} ({@code length} bytes, or -1 when unknown) to {@code path}. With {@code overwrite} false, an
   * existing file is refused with {@code CONFIG}. Folders are made as needed.
   */
  Entry write( String path, InputStream content, long length, boolean overwrite );

  /** Deletes the file at {@code path}; a folder is refused. A missing file is {@code NOT_FOUND}. */
  void delete( String path );

  /** What the files are, for messages: such as {@code the VFS connection "Sales bucket"}. Never a credential. */
  String describe();

  /** Longest path a host accepts. */
  int MAX_PATH = 1024;

  /**
   * {@code path} as hosts take it, or {@code CONFIG} when it breaks the rules above. {@code ""} (the root) is allowed
   * only with {@code rootAllowed}. Trailing slashes are dropped. Hosts call this before every call to the store, so
   * connectors and hosts check paths the same way.
   */
  static String checkedPath( String path, boolean rootAllowed ) {
    if ( path == null ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "A file path is missing" );
    }
    String p = path;
    while ( p.endsWith( "/" ) ) {
      p = p.substring( 0, p.length() - 1 );
    }
    if ( p.isEmpty() ) {
      if ( rootAllowed ) {
        return "";
      }
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "A file path is missing" );
    }
    if ( p.length() > MAX_PATH || p.startsWith( "/" ) || p.contains( "\\" ) || p.contains( "//" ) ) {
      throw new ConnectorException( ConnectorException.Reason.CONFIG, "The path \"" + shown( p ) + "\" must be relative,"
        + " with / between names, and no longer than " + MAX_PATH + " characters" );
    }
    for ( int i = 0; i < p.length(); i++ ) {
      char ch = p.charAt( i );
      if ( Character.isISOControl( ch ) || Character.getType( ch ) == Character.FORMAT
        || ch == '\u2028' || ch == '\u2029' ) {
        throw new ConnectorException( ConnectorException.Reason.CONFIG, "The path \"" + shown( p ) + "\" has a control "
          + "or format character" );
      }
    }
    for ( String seg : p.split( "/", -1 ) ) {
      if ( seg.equals( "." ) || seg.equals( ".." ) || seg.isBlank() || seg.contains( ":" ) && seg.length() == 2 ) {
        throw new ConnectorException( ConnectorException.Reason.CONFIG, "The path \"" + shown( p ) + "\" has a ., .., "
          + "empty or drive segment" );
      }
    }
    return p;
  }

  private static String shown( String p ) {
    StringBuilder b = new StringBuilder();
    p.codePoints().limit( 200 ).forEach( cp -> b.appendCodePoint( Character.isISOControl( cp )
      || Character.getType( cp ) == Character.FORMAT ? '?' : cp ) );
    return b.toString();
  }
}
