/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorReader;
import org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.Accepted;
import org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.Refused;
import org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.Verdict;

/**
 * The customer-installed drivers of a server (CWBA-772): adding, replacing, rolling back and removing a connector's
 * driver files in {@code system/connector-drivers/<connector-id>/}, with a record of who installed each file and when.
 * The console (REST) and the Plugin Manager command line both use it; the server applies staged replacements when its
 * connectors load ({@link #startUp}).
 *
 * <p>Layout of a connector's folder:
 * <ul>
 *   <li>{@code *.jar}: the driver in use (checked at every load by {@link CustomerDrivers#find});</li>
 *   <li>{@value #RECORD}: the record, one entry per file;</li>
 *   <li>{@value #STAGED}/: a replacement waiting for the next start;</li>
 *   <li>{@value #PREVIOUS}/: the files the last replacement took out, for one roll back;</li>
 *   <li>{@value #REFUSED}/: jars put in the folder by hand that failed the checks, each with
 *   {@code <file>.reason.txt}, so they are not tried again at every start.</li>
 * </ul>
 * A jar is never loaded or run here; the checks only read it.
 */
public final class DriverStore {

  public static final String RECORD = ".installed.json";
  public static final String STAGED = ".staged";
  public static final String PREVIOUS = ".previous";
  public static final String REFUSED = ".refused";

  /** How the file came: the console, the command line, the folder by hand, or (on a worker) from its server. */
  public enum Source { UPLOAD, CLI, FOLDER, SERVER }

  /** One installed file: what it is, its licence as the descriptor states it, who installed it and when. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public record Entry( String file, String sha256, String version, String driver, String licence, String installedBy,
                       String installedAt, String source ) {
  }

  /** The record file. */
  public record Record( List<Entry> files ) {
    public Record {
      files = files == null ? List.of() : List.copyOf( files );
    }

    public Optional<Entry> entry( String file ) {
      return files.stream().filter( e -> e.file().equals( file ) ).findFirst();
    }
  }

  /** What a change did, for the audit line and the answer. */
  public record Change( String connector, String file, String sha256, String version, String action, String detail ) {
    /** The audit line, without user: {@code connector driver <action>: connector=… file=… …}. */
    public String line() {
      StringBuilder b = new StringBuilder( "connector driver " ).append( action ).append( ": connector=" )
        .append( connector ).append( " file=" ).append( file );
      if ( sha256 != null ) {
        b.append( " sha256=" ).append( sha256 );
      }
      if ( version != null ) {
        b.append( " version=" ).append( version );
      }
      if ( detail != null ) {
        b.append( ' ' ).append( detail );
      }
      return b.toString();
    }
  }

  /** A change that the checks or the folder's state refused; nothing was changed. */
  public static final class RefusedChange extends Exception {
    private final boolean conflict;

    RefusedChange( String message, boolean conflict ) {
      super( message );
      this.conflict = conflict;
    }

    /** True when the folder's state refused it (a file already there, nothing to roll back), not the jar. */
    public boolean conflict() {
      return conflict;
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper()
    .enable( SerializationFeature.INDENT_OUTPUT )
    .disable( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES );

  private final Path root;
  private final Clock clock;

  public DriverStore( Path root, Clock clock ) {
    this.root = root;
    this.clock = clock;
  }

  /** The record of connector {@code id}'s folder; empty when there is none. */
  public Record record( String id ) throws IOException {
    return read( CustomerDrivers.folder( root, id ) );
  }

  private static Record read( Path dir ) throws IOException {
    Path f = dir.resolve( RECORD );
    if ( !Files.isRegularFile( f, LinkOption.NOFOLLOW_LINKS ) ) {
      return new Record( List.of() );
    }
    try ( InputStream in = Files.newInputStream( f ) ) {
      return JSON.readValue( in, Record.class );
    } catch ( IOException e ) {
      return new Record( List.of() ); // a damaged record is rebuilt from the jars at the next start
    }
  }

  private static void write( Path dir, Record r ) throws IOException {
    Path tmp = dir.resolve( RECORD + ".tmp" );
    Files.write( tmp, JSON.writeValueAsBytes( r ) );
    move( tmp, dir.resolve( RECORD ) );
  }

  /** The files staged for connector {@code id}, waiting for the next start. */
  public List<String> staged( String id ) throws IOException {
    return jarNames( CustomerDrivers.folder( root, id ).resolve( STAGED ) );
  }

  /** The files a roll back of connector {@code id} would put back. */
  public List<String> previous( String id ) throws IOException {
    return jarNames( CustomerDrivers.folder( root, id ).resolve( PREVIOUS ) );
  }

  /**
   * Adds {@code jar} as {@code fileName} for connector {@code d}, after the checks. Refused when a file of that name is
   * there (a running connector may be using it: use {@link #replace}).
   */
  public Change add( ConnectorDescriptor d, String fileName, Path jar, String by, Source source )
    throws IOException, RefusedChange {
    Accepted a = accept( d, fileName, jar );
    Path dir = Files.createDirectories( CustomerDrivers.folder( root, d.id() ) );
    Path target = dir.resolve( fileName );
    if ( Files.exists( target, LinkOption.NOFOLLOW_LINKS ) ) {
      throw new RefusedChange( fileName + " is already there: replace it, or remove it first", true );
    }
    copy( jar, dir, target );
    List<Entry> entries = new ArrayList<>( read( dir ).files() );
    entries.removeIf( e -> e.file().equals( fileName ) );
    entries.add( entry( d, a, by, source ) );
    write( dir, new Record( entries ) );
    return new Change( d.id(), fileName, a.sha256(), a.version(), "added", "source=" + name( source ) );
  }

  /**
   * Stages {@code jar} as the replacement of connector {@code d}'s driver: at the next start it takes the place of the
   * driver files it matches, which are kept for one roll back. A staged file replaces an earlier staged one.
   */
  public Change replace( ConnectorDescriptor d, String fileName, Path jar, String by, Source source )
    throws IOException, RefusedChange {
    Accepted a = accept( d, fileName, jar );
    Path dir = Files.createDirectories( CustomerDrivers.folder( root, d.id() ) );
    Path staged = Files.createDirectories( dir.resolve( STAGED ) );
    for ( String old : jarNames( staged ) ) {
      if ( samePattern( d, old, fileName ) ) {
        Files.delete( staged.resolve( old ) );
      }
    }
    copy( jar, staged, staged.resolve( fileName ) );
    List<Entry> entries = new ArrayList<>( read( staged ).files() );
    entries.removeIf( e -> e.file().equals( fileName ) || samePattern( d, e.file(), fileName ) );
    entries.add( entry( d, a, by, source ) );
    write( staged, new Record( entries ) );
    return new Change( d.id(), fileName, a.sha256(), a.version(), "staged", "replaces="
      + String.join( ",", matching( d, dir, fileName ) ) );
  }

  /** Stages the files the last replacement took out, to come back at the next start. */
  public Change rollback( ConnectorDescriptor d, String by ) throws IOException, RefusedChange {
    Path dir = CustomerDrivers.folder( root, d.id() );
    Path prev = dir.resolve( PREVIOUS );
    List<String> files = jarNames( prev );
    if ( files.isEmpty() ) {
      throw new RefusedChange( "there is no earlier driver of " + d.id() + " to go back to", true );
    }
    Path staged = Files.createDirectories( dir.resolve( STAGED ) );
    clear( staged );
    for ( String f : files ) {
      Files.copy( prev.resolve( f ), staged.resolve( f ), StandardCopyOption.REPLACE_EXISTING );
    }
    Record old = read( prev );
    List<Entry> entries = new ArrayList<>();
    for ( String f : files ) {
      Entry e = old.entry( f ).orElse( new Entry( f, CustomerDrivers.sha256( prev.resolve( f ) ), null,
        d.driver().name(), d.driver().licence(), null, null, null ) );
      entries.add( new Entry( e.file(), e.sha256(), e.version(), e.driver(), e.licence(), e.installedBy(),
        e.installedAt(), e.source() ) );
    }
    write( staged, new Record( entries ) );
    return new Change( d.id(), String.join( ",", files ), null, null, "rollback staged", "by=" + by );
  }

  /**
   * Removes {@code fileName} of connector {@code d} (and a staged copy of it, or a refused one with its reason). The connector stops loading at the next
   * start; the connections that use it show "Driver needed" and are kept.
   */
  public Change remove( ConnectorDescriptor d, String fileName ) throws IOException, RefusedChange {
    if ( !CustomerDrivers.expected( d.driver(), fileName ) ) {
      throw new RefusedChange( fileName + " is not one of " + d.id() + "'s driver files", false );
    }
    Path dir = CustomerDrivers.folder( root, d.id() );
    boolean gone = Files.deleteIfExists( dir.resolve( fileName ) );
    Path staged = dir.resolve( STAGED );
    gone |= Files.deleteIfExists( staged.resolve( fileName ) );
    Path aside = dir.resolve( REFUSED );
    if ( Files.deleteIfExists( aside.resolve( fileName ) ) ) {
      Files.deleteIfExists( aside.resolve( fileName + ".reason.txt" ) );
      gone = true;
    }
    if ( !gone ) {
      throw new RefusedChange( fileName + " isn't there", true );
    }
    if ( Files.isDirectory( dir ) ) {
      List<Entry> entries = new ArrayList<>( read( dir ).files() );
      entries.removeIf( e -> e.file().equals( fileName ) );
      write( dir, new Record( entries ) );
    }
    if ( Files.isDirectory( staged ) ) {
      List<Entry> entries = new ArrayList<>( read( staged ).files() );
      entries.removeIf( e -> e.file().equals( fileName ) );
      write( staged, new Record( entries ) );
    }
    return new Change( d.id(), fileName, null, null, "removed", null );
  }

  /**
   * What the server does with connector {@code d}'s folder when its connectors load: applies a staged replacement,
   * moves hand-placed jars that fail the checks to {@value #REFUSED}/, and records hand-placed jars that pass. Jars
   * that are in the record and no longer accepted (a connector upgrade narrowed the accepted builds) are left alone:
   * the connector says why it waits.
   */
  public List<Change> startUp( ConnectorDescriptor d ) throws IOException {
    List<Change> changes = new ArrayList<>();
    Path dir = CustomerDrivers.folder( root, d.id() );
    if ( !Files.isDirectory( dir, LinkOption.NOFOLLOW_LINKS ) ) {
      return changes;
    }
    Path staged = dir.resolve( STAGED );
    List<String> incoming = jarNames( staged );
    List<Entry> entries = new ArrayList<>( read( dir ).files() );
    if ( !incoming.isEmpty() ) {
      Record stagedRecord = read( staged );
      Path prev = Files.createDirectories( dir.resolve( PREVIOUS ) );
      List<String> outgoing = new ArrayList<>();
      for ( String f : jarNames( dir ) ) {
        if ( incoming.stream().anyMatch( in -> samePattern( d, f, in ) ) ) {
          outgoing.add( f );
        }
      }
      if ( !outgoing.isEmpty() ) {
        clear( prev );
        List<Entry> kept = new ArrayList<>();
        for ( String f : outgoing ) {
          move( dir.resolve( f ), prev.resolve( f ) );
          entries.stream().filter( e -> e.file().equals( f ) ).forEach( kept::add );
          entries.removeIf( e -> e.file().equals( f ) );
        }
        write( prev, new Record( kept ) );
      }
      for ( String f : incoming ) {
        move( staged.resolve( f ), dir.resolve( f ) );
        entries.removeIf( e -> e.file().equals( f ) );
        Entry e = stagedRecord.entry( f ).orElse( null );
        if ( e != null ) {
          entries.add( e );
        }
        changes.add( new Change( d.id(), f, e == null ? null : e.sha256(), e == null ? null : e.version(), "replaced",
          "previous=" + String.join( ",", outgoing ) ) );
      }
      clear( staged );
      Files.deleteIfExists( staged );
    }
    Record record = new Record( entries );
    for ( String f : jarNames( dir ) ) {
      if ( record.entry( f ).isPresent() ) {
        continue;
      }
      Verdict v = CustomerDrivers.check( d.driver(), f, dir.resolve( f ) );
      if ( v instanceof Accepted a ) {
        entries.add( entry( d, a, "file system", Source.FOLDER ) );
        changes.add( new Change( d.id(), f, a.sha256(), a.version(), "added", "source=folder" ) );
      } else {
        Path ref = Files.createDirectories( dir.resolve( REFUSED ) );
        move( dir.resolve( f ), ref.resolve( f ) );
        Files.writeString( ref.resolve( f + ".reason.txt" ), ( (Refused) v ).reason() + "\n", StandardCharsets.UTF_8 );
        changes.add( new Change( d.id(), f, null, null, "refused", "reason=\"" + ( (Refused) v ).reason()
          + "\" source=folder" ) );
      }
    }
    write( dir, new Record( entries ) );
    return changes;
  }

  /**
   * The connectors whose driver the customer supplies, in the plugin folders of {@code systemFolder}, as their
   * descriptors say; descriptors that can't be read are skipped (the registry reports them).
   */
  public static List<ConnectorDescriptor> customerConnectors( Path systemFolder ) throws IOException {
    List<ConnectorDescriptor> out = new ArrayList<>();
    if ( !Files.isDirectory( systemFolder ) ) {
      return out;
    }
    try ( DirectoryStream<Path> plugins = Files.newDirectoryStream( systemFolder ) ) {
      for ( Path p : plugins ) {
        Path connectors = p.resolve( ConnectorDescriptor.FOLDER );
        if ( p.getFileName().toString().startsWith( "." )
          || !Files.isDirectory( connectors, LinkOption.NOFOLLOW_LINKS ) ) {
          continue;
        }
        try ( DirectoryStream<Path> ids = Files.newDirectoryStream( connectors ) ) {
          for ( Path c : ids ) {
            Path json = c.resolve( "connector.json" );
            if ( !Files.isRegularFile( json, LinkOption.NOFOLLOW_LINKS ) ) {
              continue;
            }
            try ( InputStream in = Files.newInputStream( json ) ) {
              ConnectorDescriptor d = ConnectorReader.read( in, json.toString() );
              if ( d.driver().source() == ConnectorDescriptor.Driver.Source.CUSTOMER ) {
                out.add( d );
              }
            } catch ( PackageRefusedException ignored ) {
              // the registry reports it
            }
          }
        }
      }
    }
    out.sort( ( a, b ) -> a.id().compareTo( b.id() ) );
    return out;
  }

  // ---- helpers

  private static Accepted accept( ConnectorDescriptor d, String fileName, Path jar ) throws RefusedChange {
    Verdict v = CustomerDrivers.check( d.driver(), fileName, jar );
    if ( v instanceof Refused r ) {
      throw new RefusedChange( r.reason(), false );
    }
    return (Accepted) v;
  }

  private Entry entry( ConnectorDescriptor d, Accepted a, String by, Source source ) {
    return new Entry( a.fileName(), a.sha256(), a.version(), d.driver().name(), d.driver().licence(), by,
      Instant.now( clock ).truncatedTo( ChronoUnit.SECONDS ).toString(), name( source ) );
  }

  private static String name( Source s ) {
    return s.name().toLowerCase( java.util.Locale.ROOT );
  }

  /** Whether two file names fill the same one of the descriptor's expected files. */
  private static boolean samePattern( ConnectorDescriptor d, String a, String b ) {
    for ( String pattern : d.driver().files() ) {
      ConnectorDescriptor.Driver one = new ConnectorDescriptor.Driver( ConnectorDescriptor.Driver.Source.CUSTOMER,
        List.of( pattern ), null, List.of(), null );
      if ( CustomerDrivers.expected( one, a ) && CustomerDrivers.expected( one, b ) ) {
        return true;
      }
    }
    return false;
  }

  private static List<String> matching( ConnectorDescriptor d, Path dir, String fileName ) throws IOException {
    List<String> out = new ArrayList<>();
    for ( String f : jarNames( dir ) ) {
      if ( samePattern( d, f, fileName ) ) {
        out.add( f );
      }
    }
    return out;
  }

  static List<String> jarNames( Path dir ) throws IOException {
    List<String> out = new ArrayList<>();
    if ( Files.isDirectory( dir, LinkOption.NOFOLLOW_LINKS ) ) {
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( dir, "*.jar" ) ) {
        for ( Path p : s ) {
          if ( Files.isRegularFile( p, LinkOption.NOFOLLOW_LINKS ) ) {
            out.add( p.getFileName().toString() );
          }
        }
      }
    }
    Collections.sort( out );
    return out;
  }

  private static void clear( Path dir ) throws IOException {
    if ( !Files.isDirectory( dir, LinkOption.NOFOLLOW_LINKS ) ) {
      return;
    }
    try ( DirectoryStream<Path> s = Files.newDirectoryStream( dir ) ) {
      for ( Path p : s ) {
        if ( Files.isRegularFile( p, LinkOption.NOFOLLOW_LINKS ) || Files.isSymbolicLink( p ) ) {
          Files.delete( p );
        }
      }
    }
  }

  /** Copies {@code from} to {@code target} through a temporary file in {@code dir}, so no half file is ever seen. */
  private static void copy( Path from, Path dir, Path target ) throws IOException {
    Path tmp = Files.createTempFile( dir, ".upload-", ".tmp" );
    try {
      Files.copy( from, tmp, StandardCopyOption.REPLACE_EXISTING );
      move( tmp, target );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  private static void move( Path from, Path to ) throws IOException {
    try {
      Files.move( from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING );
    } catch ( AtomicMoveNotSupportedException e ) {
      Files.move( from, to, StandardCopyOption.REPLACE_EXISTING );
    }
  }

  /** A record entry as JSON fields, for answers (REST, CLI --json). */
  public static Map<String, Object> json( Entry e ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "file", e.file() );
    m.put( "sha256", e.sha256() );
    m.put( "version", e.version() );
    m.put( "driver", e.driver() );
    m.put( "licence", e.licence() );
    m.put( "installedBy", e.installedBy() );
    m.put( "installedAt", e.installedAt() );
    m.put( "source", e.source() );
    return m;
  }
}
