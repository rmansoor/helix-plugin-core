/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.version.Version;

/**
 * Stages changes for the next start (docs/staging.md). Nothing under the live plugin folders changes here: a staged
 * install or upgrade is the package's part unpacked to {@code pending/<id>/}, then {@code pending/<id>.json} written
 * last, as the commit marker. {@link Applier} makes the change at the next start.
 *
 * <p>The caller checks the signature ({@link SignatureVerifier#verify}, whose result {@link #stage} asks for) and the
 * requirements ({@code Resolver.check} against its own target) first. This class checks what only the folders can
 * tell: whether the plugin is installed, whether a change is already waiting, that an upgrade is newer than the
 * installed version (going back is only {@link #stageRollback}), and which installed plugins need one that is being
 * removed.
 */
public final class Stager {

  /** A staged change. */
  public record Staged( String id, String name, String version, Action action, String sha256, String signedBy ) { }

  /** A change waiting for the next start, as {@code pending/<id>.json} describes it. */
  public record Change( String id, Action action, String version, String stagedBy, String stagedAt, String source ) { }

  private final Layout layout;
  private final Clock clock;
  private Duration lockWait = Duration.ofSeconds( 30 );

  public Stager( Layout layout, Clock clock ) {
    this.layout = layout;
    this.clock = clock;
  }

  /** How long to wait for another process that holds the {@link PluginLock} (default 30 seconds). */
  public Stager lockWait( Duration wait ) {
    this.lockWait = wait;
    return this;
  }

  /**
   * Stages an install or an upgrade from a package that was read and verified.
   *
   * @param pkg      the package ({@link PluginPackage#open})
   * @param verified what {@link SignatureVerifier#verify} said about it
   * @param action   {@link Action#INSTALL} (the plugin must not be there) or {@link Action#UPGRADE} (it must)
   * @param user     who asked: a user, a service account or an operating-system user
   * @param source   where the package came from, such as {@code upload:cdc-plugin-1.0.0.hpk} or {@code file:/path}
   */
  public Staged stage( PluginPackage pkg, SignatureVerifier.Verified verified, Action action, String user,
                       String source ) throws PackageRefusedException, IOException {
    if ( action != Action.INSTALL && action != Action.UPGRADE ) {
      throw new IllegalArgumentException( "stage() installs or upgrades; use stageRollback or stageRemove" );
    }
    Manifest m = pkg.manifest();
    String id = m.id();
    String who = m.name() + " " + m.version();
    String part = layout.kind().part();
    if ( !pkg.hasPart( part ) ) {
      // a library (studio-common) has no part: the plugins that use it carry their own copy (provides.bundles)
      throw new PackageRefusedException( Reason.BAD_MANIFEST, who + " has nothing to install " + ( m.kind()
        == Manifest.Kind.LIBRARY ? "(a library: the plugins that use it carry their own copy, so install those)"
        : layout.kind() == Layout.Kind.SERVER ? "on a Helix server (no server/ part); it is for PDI"
          : "in PDI (no pdi/ part); it is for a Helix server" ) );
    }
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      noChangeWaiting( id );
      boolean installed = Fs.exists( layout.live( layout.folderName( m ) ) );
      if ( action == Action.INSTALL && installed ) {
        throw new PackageRefusedException( Reason.CLASH, id + " is already installed; upgrade it instead" );
      }
      if ( action == Action.UPGRADE && !installed ) {
        throw new PackageRefusedException( Reason.MISSING_PLUGIN, id + " is not installed; install it instead" );
      }
      if ( action == Action.UPGRADE ) {
        // fail closed: an installed manifest that can't be read gives no version to compare with
        Path installedFile = layout.installedManifest( id );
        Optional<Version> current = manifest( installedFile ).map( Manifest::version );
        if ( current.isEmpty() && Files.exists( installedFile ) ) {
          throw new PackageRefusedException( Reason.BAD_MANIFEST, id + " can't be upgraded: the manifest of the "
            + "installed version (" + layout.relative( installedFile ) + ") can't be read" );
        }
        if ( current.isPresent() ) {
          int c = m.version().compareTo( current.get() );
          if ( c == 0 ) {
            throw new PackageRefusedException( Reason.CLASH, who + " is already installed" );
          }
          // never older, not even the kept previous version: only stageRollback goes back
          if ( c < 0 ) {
            throw new PackageRefusedException( Reason.CLASH, who + " is older than the installed " + current.get()
              + "; to go back to the kept previous version, roll back instead" );
          }
        }
      }

      String signedBy = verified.keyId().orElse( null );
      Files.createDirectories( layout.pending() );
      String tmp = ".stage-" + id + "-" + UUID.randomUUID();
      Path work = layout.pending().resolve( tmp );
      Path actionTmp = layout.pending().resolve( tmp + ".json" );
      try {
        pkg.unpack( part, work );
        // CWBA-799: the installed files' checksums stay with the plugin, for workers that load its connectors
        org.pentaho.helix.plugins.pkg.InstalledFiles.write( work, pkg.checksums(), part );
        ObjectNode a = actionJson( action, id, m.version().toString(), user, source );
        a.put( "sha256", pkg.sha256() );
        if ( signedBy != null ) {
          a.put( "signedBy", signedBy );
        }
        byte[] raw = rawManifest( pkg.file() );
        if ( !PluginPackage.sha256( raw ).equals( pkg.checksums().get( PluginPackage.MANIFEST ) ) ) {
          throw new PackageRefusedException( Reason.BAD_CHECKSUM, pkg.file().getFileName()
            + " changed after it was checked" );
        }
        a.set( "manifest", Fs.JSON.readTree( raw ) );
        Fs.writeJson( actionTmp, a );
        // the folder first, the action file last: the apply step only acts on a plugin whose action file exists
        Fs.move( work, layout.pending( id ) );
        Fs.move( actionTmp, layout.action( id ) );
      } finally {
        Fs.deleteTree( work );
        Files.deleteIfExists( actionTmp );
      }
      history( "stage-" + action.json(), id, m.version().toString(), user, source, pkg.sha256(), signedBy );
      return new Staged( id, m.name(), m.version().toString(), action, pkg.sha256(), signedBy );
    }
  }

  /** Stages putting the kept previous version back. */
  public Staged stageRollback( String id, String user ) throws PackageRefusedException, IOException {
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      noChangeWaiting( id );
      if ( !Fs.exists( layout.previous( id ) ) ) {
        throw new PackageRefusedException( Reason.MISSING_PLUGIN, id + " has no kept previous version to go back to" );
      }
      Optional<Manifest> previous = manifest( layout.previousManifest( id ) );
      String version = previous.map( p -> p.version().toString() ).orElse( null );
      ObjectNode a = actionJson( Action.ROLLBACK, id, version, user, "previous" );
      Fs.writeJson( layout.action( id ), a );
      history( "stage-rollback", id, version, user, "previous", null, null );
      return new Staged( id, previous.map( Manifest::name ).orElse( id ), version, Action.ROLLBACK, null, null );
    }
  }

  /**
   * Stages taking a plugin out. Its folder becomes the kept previous version. Data folders the manifest names are
   * kept unless {@code removeData}.
   */
  public Staged stageRemove( String id, boolean removeData, String user ) throws PackageRefusedException, IOException {
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      noChangeWaiting( id );
      Optional<Manifest> installed = manifest( layout.installedManifest( id ) );
      String folder = installed.map( layout::folderName ).orElse( id );
      if ( !Fs.exists( layout.live( folder ) ) ) {
        throw new PackageRefusedException( Reason.MISSING_PLUGIN, id + " is not installed" );
      }
      List<String> needs = dependents( id );
      if ( !needs.isEmpty() ) {
        throw new PackageRefusedException( Reason.MISSING_PLUGIN, id + " can't be removed: "
          + String.join( ", ", needs ) + ( needs.size() == 1 ? " needs" : " need" ) + " it" );
      }
      String version = installed.map( p -> p.version().toString() ).orElse( null );
      ObjectNode a = actionJson( Action.REMOVE, id, version, user, "remove" );
      a.put( "removeData", removeData );
      Fs.writeJson( layout.action( id ), a );
      history( removeData ? "stage-remove-with-data" : "stage-remove", id, version, user, null, null, null );
      return new Staged( id, installed.map( Manifest::name ).orElse( id ), version, Action.REMOVE, null, null );
    }
  }

  /** Cancels a waiting change. False when none was waiting. */
  public boolean cancel( String id, String user ) throws IOException {
    try ( PluginLock lock = PluginLock.acquire( layout, lockWait ) ) {
      if ( !Fs.exists( layout.action( id ) ) ) {
        return false;
      }
      // the action file first: without it the folder is ignored and cleaned up
      Files.delete( layout.action( id ) );
      Fs.deleteTree( layout.pending( id ) );
      history( "cancel", id, null, user, null, null, null );
      return true;
    }
  }

  /** The changes waiting for the next start, by id. */
  public List<Change> pending() throws IOException {
    List<Change> out = new ArrayList<>();
    if ( !Files.isDirectory( layout.pending() ) ) {
      return out;
    }
    try ( Stream<Path> files = Files.list( layout.pending() ) ) {
      for ( Path f : (Iterable<Path>) files.sorted()::iterator ) {
        String name = f.getFileName().toString();
        if ( name.startsWith( "." ) || !name.endsWith( ".json" ) ) {
          continue;
        }
        JsonNode a = Fs.JSON.readTree( f.toFile() );
        out.add( new Change( a.path( "id" ).asText(), Action.fromJson( a.path( "action" ).asText() ),
          a.path( "pluginVersion" ).asText( null ), a.path( "stagedBy" ).asText( null ),
          a.path( "stagedAt" ).asText( null ), a.path( "source" ).asText( null ) ) );
      }
    }
    return out;
  }

  /** The manifest of the installed version, when the manager installed it. */
  public Optional<Manifest> installed( String id ) {
    return manifest( layout.installedManifest( id ) );
  }

  /** The manifests of every plugin the manager installed. */
  public List<Manifest> installed() throws IOException {
    List<Manifest> out = new ArrayList<>();
    Path dir = layout.installedManifest( "x" ).getParent().getParent();
    if ( Files.isDirectory( dir ) ) {
      try ( Stream<Path> dirs = Files.list( dir ) ) {
        for ( Path d : (Iterable<Path>) dirs.sorted()::iterator ) {
          manifest( d.resolve( PluginPackage.MANIFEST ) ).ifPresent( out::add );
        }
      }
    }
    return out;
  }

  private List<String> dependents( String id ) throws IOException {
    List<String> out = new ArrayList<>();
    for ( Manifest m : installed() ) {
      if ( !m.id().equals( id ) && m.requires().plugins().stream().anyMatch( p -> p.id().equals( id ) ) ) {
        out.add( m.id() );
      }
    }
    return out;
  }

  private void noChangeWaiting( String id ) throws PackageRefusedException {
    if ( Fs.exists( layout.action( id ) ) || Fs.exists( layout.pending( id ) ) ) {
      throw new PackageRefusedException( Reason.CLASH, id + " already has a change waiting for the next start" );
    }
  }

  private ObjectNode actionJson( Action action, String id, String version, String user, String source ) {
    ObjectNode a = Fs.JSON.createObjectNode();
    a.put( "version", 1 );
    a.put( "action", action.json() );
    a.put( "id", id );
    if ( version != null ) {
      a.put( "pluginVersion", version );
    }
    a.put( "source", source );
    a.put( "stagedBy", user );
    a.put( "stagedAt", Instant.now( clock ).toString() );
    return a;
  }

  private void history( String action, String id, String version, String user, String source, String sha256,
                        String signedBy ) throws IOException {
    Map<String, String> e = new LinkedHashMap<>();
    e.put( "at", Instant.now( clock ).toString() );
    e.put( "by", user );
    e.put( "action", action );
    e.put( "id", id );
    e.put( "version", version );
    e.put( "source", source );
    e.put( "sha256", sha256 );
    e.put( "signedBy", signedBy );
    new StateFile( layout.state() ).append( e );
  }

  static Optional<Manifest> manifest( Path file ) {
    if ( !Files.isRegularFile( file ) ) {
      return Optional.empty();
    }
    try ( InputStream in = Files.newInputStream( file ) ) {
      return Optional.of( ManifestReader.read( in ) );
    } catch ( IOException | PackageRefusedException e ) {
      return Optional.empty();
    }
  }

  /** helix-plugin.json as it is in the package (already checked by {@link PluginPackage#open}). */
  private static byte[] rawManifest( Path file ) throws IOException {
    try ( ZipFile zip = new ZipFile( file.toFile() ) ) {
      ZipEntry e = zip.getEntry( PluginPackage.MANIFEST );
      try ( InputStream in = zip.getInputStream( e ) ) {
        return in.readNBytes( ManifestReader.MAX_BYTES );
      }
    }
  }
}
