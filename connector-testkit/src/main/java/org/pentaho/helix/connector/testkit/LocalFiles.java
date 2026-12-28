/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorFiles;

/**
 * {@link ConnectorFiles} over a local folder, for tests of connectors that read and write files (CWBA-652): the same
 * path rules as a host ({@link ConnectorFiles#checkedPath}), no symbolic links followed out of the folder, and pages of
 * {@code limit} entries in name order. {@code readOnly} refuses writes and deletes with {@code AUTH}, as a VFS connection
 * shared for READ only does.
 */
public final class LocalFiles implements ConnectorFiles {

  private final Path root;
  private final boolean readOnly;

  public LocalFiles( Path root, boolean readOnly ) {
    try {
      this.root = root.toRealPath();
    } catch ( IOException e ) {
      throw new UncheckedIOException( e );
    }
    this.readOnly = readOnly;
  }

  public LocalFiles( Path root ) {
    this( root, false );
  }

  private Path at( String path, boolean rootAllowed ) {
    String p = ConnectorFiles.checkedPath( path, rootAllowed );
    Path f = p.isEmpty() ? root : root.resolve( p ).normalize();
    if ( !f.startsWith( root ) ) {
      throw new ConnectorException( Reason.CONFIG, "The path \"" + p + "\" leaves the test folder" );
    }
    // a link anywhere on the way must stay inside the folder
    for ( Path q = f; q != null && q.startsWith( root ) && !q.equals( root ); q = q.getParent() ) {
      if ( Files.isSymbolicLink( q ) ) {
        try {
          if ( !q.toRealPath().startsWith( root ) ) {
            throw new ConnectorException( Reason.CONFIG, "The path \"" + p + "\" leaves the test folder" );
          }
        } catch ( IOException e ) {
          throw new ConnectorException( Reason.NOT_FOUND, "There is no " + p );
        }
      }
    }
    return f;
  }

  private String relative( Path f ) {
    return root.relativize( f ).toString().replace( '\\', '/' );
  }

  @Override
  public Listing list( String folder, String glob, int limit, String pageToken ) {
    if ( limit < 1 || limit > 10_000 ) {
      throw new ConnectorException( Reason.CONFIG, "A listing takes from 1 to 10000 entries" );
    }
    Path dir = at( folder, true );
    if ( !Files.isDirectory( dir, LinkOption.NOFOLLOW_LINKS ) && !dir.equals( root ) ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no folder " + folder );
    }
    PathMatcher match = glob == null ? null : root.getFileSystem().getPathMatcher( "glob:" + glob );
    List<Path> names = new ArrayList<>();
    try ( DirectoryStream<Path> d = Files.newDirectoryStream( dir ) ) {
      for ( Path f : d ) {
        if ( match == null || match.matches( f.getFileName() ) ) {
          names.add( f );
        }
      }
    } catch ( IOException e ) {
      throw new ConnectorException( Reason.OTHER, "The folder " + folder + " couldn't be listed" );
    }
    names.sort( null );
    int from = pageToken == null ? 0 : Integer.parseInt( pageToken );
    List<Entry> out = new ArrayList<>();
    for ( int i = from; i < Math.min( names.size(), from + limit ); i++ ) {
      out.add( entry( names.get( i ) ) );
    }
    return new Listing( out, from + limit < names.size() ? Integer.toString( from + limit ) : null );
  }

  private Entry entry( Path f ) {
    try {
      BasicFileAttributes a = Files.readAttributes( f, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS );
      return new Entry( relative( f ), a.isDirectory(), a.isDirectory() ? -1 : a.size(), a.lastModifiedTime().toInstant() );
    } catch ( IOException e ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no " + relative( f ) );
    }
  }

  @Override
  public Optional<Entry> stat( String path ) {
    Path f = at( path, true );
    return Files.exists( f, LinkOption.NOFOLLOW_LINKS ) ? Optional.of( entry( f ) ) : Optional.empty();
  }

  @Override
  public InputStream read( String path ) {
    Path f = at( path, false );
    try {
      if ( Files.isDirectory( f ) ) {
        throw new ConnectorException( Reason.CONFIG, path + " is a folder" );
      }
      return Files.newInputStream( f, LinkOption.NOFOLLOW_LINKS );
    } catch ( NoSuchFileException e ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no " + path );
    } catch ( IOException e ) {
      throw new ConnectorException( Reason.OTHER, path + " couldn't be read" );
    }
  }

  @Override
  public Entry write( String path, InputStream content, long length, boolean overwrite ) {
    if ( readOnly ) {
      throw new ConnectorException( Reason.AUTH, "The test folder is read only" );
    }
    Path f = at( path, false );
    try {
      Files.createDirectories( f.getParent() );
      if ( overwrite ) {
        Files.copy( content, f, StandardCopyOption.REPLACE_EXISTING );
      } else {
        Files.copy( content, f );
      }
    } catch ( FileAlreadyExistsException e ) {
      throw new ConnectorException( Reason.CONFIG, path + " is there already" );
    } catch ( IOException e ) {
      throw new ConnectorException( Reason.OTHER, path + " couldn't be written" );
    }
    return entry( f );
  }

  @Override
  public void delete( String path ) {
    if ( readOnly ) {
      throw new ConnectorException( Reason.AUTH, "The test folder is read only" );
    }
    Path f = at( path, false );
    if ( Files.isDirectory( f, LinkOption.NOFOLLOW_LINKS ) ) {
      throw new ConnectorException( Reason.CONFIG, path + " is a folder" );
    }
    try {
      Files.delete( f );
    } catch ( NoSuchFileException e ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no " + path );
    } catch ( IOException e ) {
      throw new ConnectorException( Reason.OTHER, path + " couldn't be deleted" );
    }
  }

  @Override
  public String describe() {
    return "the test folder";
  }
}
