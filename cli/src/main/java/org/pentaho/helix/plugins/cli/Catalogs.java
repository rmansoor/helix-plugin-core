/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.catalog.CatalogFiles;
import org.pentaho.helix.plugins.catalog.CatalogFreshness;
import org.pentaho.helix.plugins.catalog.CatalogOffers;
import org.pentaho.helix.plugins.catalog.CatalogSource;
import org.pentaho.helix.plugins.catalog.MirrorClient;
import org.pentaho.helix.plugins.catalog.PluginCatalog;
import org.pentaho.helix.plugins.catalog.PortalClient;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.pkg.Limits;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.stage.PluginSettings;
import org.pentaho.helix.plugins.version.Version;

/**
 * The portal's plugin catalog on the command line (CWBA-588): {@code link}, {@code unlink}, {@code available}, and
 * {@code install} / {@code upgrade} by id. They read the same files in {@code .plugin-manager/} as the server
 * ({@link CatalogFiles}), so the console and the command line offer the same. A package from the portal is checked
 * against the catalog's SHA-256, then staged exactly like a package file. Installations without a link keep using
 * files and bundles.
 *
 * <p>With {@code catalog-mirror} set (CWBA-568) the catalog and packages come from that internal mirror instead, with
 * the same checks; {@code mirror --out <folder>} writes such a mirror from a linked installation.
 */
final class Catalogs {

  /** Where tests point the command line instead of the network. */
  interface Portals {
    PortalClient open( URI portal, String token );
  }

  private final Installation inst;
  private final Clock clock;
  private final Portals portals;

  Catalogs( Installation inst, Clock clock, Portals portals ) {
    this.inst = inst;
    this.clock = clock;
    this.portals = portals;
  }

  int link( Main.Args a, Main.Report r, String who ) throws IOException {
    if ( a.portal == null || a.tokenFile == null ) {
      throw new IllegalArgumentException( "link needs --portal <https://portal> and --token-file <file> holding a server"
        + " link token from the portal's API tokens page" );
    }
    String token = Online.readTokenFile( Path.of( a.tokenFile ) );
    CatalogFiles.Link link = CatalogFiles.writeLink( inst.layout, URI.create( a.portal ), token, who, clock.instant() );
    r.json.put( "portal", link.portal().toString() );
    r.line( "Linked to " + link.portal() + ". The token is in " + inst.layout.root().resolve( CatalogFiles.LINK_TOKEN )
      + " (yours only); you can delete " + a.tokenFile + " now." );
    if ( CatalogFiles.catalogKeys( inst.layout ).active().isEmpty() ) {
      r.warning( "This installation has no " + CatalogFiles.CATALOG_KEYS + ", so no catalog will be accepted until it"
        + " has the portal's catalog key" );
    }
    return Main.DONE;
  }

  int unlink( Main.Report r ) throws IOException {
    boolean was = CatalogFiles.unlink( inst.layout );
    r.line( was ? "Unlinked from the portal. Revoke the token in the portal too." : "This installation isn't linked." );
    return was ? Main.DONE : Main.NOTHING_TO_DO;
  }

  /** Where this installation reads the catalog: its mirror, else the portal it is linked to. */
  private CatalogSource source() throws IOException {
    return CatalogFiles.source( inst.layout, portals::open, MirrorClient::new ).orElseThrow(
      () -> new IllegalArgumentException( "This installation isn't linked to the portal: run link --portal <url>"
        + " --token-file <file>, set " + CatalogFiles.MIRROR_SETTING + " in " + PluginSettings.SETTINGS + ", or"
        + " install from package files and bundles" ) );
  }

  /** The catalog from {@code source}, checked. */
  private PluginCatalog catalog( Main.Report r, CatalogSource source ) throws IOException, PackageRefusedException {
    return catalog( r, source, source.catalog() );
  }

  /** {@code f}, fetched from {@code source}, checked. */
  private PluginCatalog catalog( Main.Report r, CatalogSource source, PortalClient.Fetched f )
    throws IOException, PackageRefusedException {
    PluginCatalog c = PluginCatalog.read( f.json(), f.signature(), CatalogFiles.catalogKeys( inst.layout ) );
    // CWBA-568: never an older catalog than one already read; and its age
    CatalogFreshness.Age age = CatalogFreshness.check( inst.layout, c, clock.instant() );
    r.json.put( source.kind(), source.address().toString() );
    r.json.put( "catalogSignedBy", c.signedBy() );
    r.json.put( "catalogGeneratedAt", age.generatedAt().toString() );
    r.json.put( "catalogAgeDays", age.days() );
    if ( age.old() ) r.warning( age.warning() );
    c.skipped().forEach( s -> r.warning( "The catalog lists a version this tool can't read: " + s ) );
    return c;
  }

  int available( Main.Args a, Main.Report r, Resolver.Target target ) throws IOException, PackageRefusedException {
    PluginCatalog c = catalog( r, source() );
    CatalogOffers.Result o = CatalogOffers.of( c, target, a.beta );
    ArrayNode available = r.json.putArray( "available" );
    ArrayNode updates = r.json.putArray( "updates" );
    ArrayNode withdrawn = r.json.putArray( "withdrawn" );
    for ( CatalogOffers.Withdrawn w : o.withdrawn() ) {
      ObjectNode n = withdrawn.addObject();
      n.put( "id", w.id() );
      n.put( "version", w.version().toString() );
      n.put( "reason", w.reason() );
      r.warning( w.id() + " " + w.version() + " is installed and has been withdrawn: " + w.reason() );
    }
    for ( CatalogOffers.Offer x : o.available() ) {
      json( available.addObject(), x );
      r.line( "available: " + x.id() + " " + x.offer().version() + " (" + x.offer().channel() + ")  " + x.name() );
    }
    for ( CatalogOffers.Offer x : o.updates() ) {
      json( updates.addObject(), x );
      if ( x.offer() != null ) {
        r.line( "update:    " + x.id() + " " + x.installed() + " -> " + x.offer().version() + " ("
          + x.offer().channel() + ")" );
      }
      if ( x.newer() != null ) {
        r.line( "           " + x.id() + " " + x.newer().version() + " can't run here: " + String.join( "; ", x.why() ) );
      }
    }
    o.notOffered().forEach( s -> r.line( "not here:  " + s ) );
    r.json.withArray( "notOffered" ).addAll( o.notOffered().stream().map( r.json::textNode ).toList() );
    boolean any = !o.available().isEmpty() || o.updates().stream().anyMatch( x -> x.offer() != null )
      || !o.withdrawn().isEmpty();
    if ( !any ) r.line( "Nothing new for this installation in the catalog." );
    return any ? Main.DONE : Main.NOTHING_TO_DO;
  }

  private static void json( ObjectNode n, CatalogOffers.Offer x ) {
    n.put( "id", x.id() );
    n.put( "name", x.name() );
    n.put( "installed", x.installed() == null ? null : x.installed().toString() );
    if ( x.offer() != null ) {
      n.put( "version", x.offer().version().toString() );
      n.put( "channel", x.offer().channel() );
      n.put( "sha256", x.offer().sha256() );
      n.put( "size", x.offer().size() );
    }
    if ( x.newer() != null ) {
      n.put( "newerVersion", x.newer().version().toString() );
      x.why().forEach( w -> n.withArray( "newerNotHere" ).add( w ) );
    }
  }

  /** {@code <id>} or {@code <id>@<version>}, when the word isn't a package file. */
  static Optional<String[]> catalogWord( String word ) {
    if ( word == null || word.endsWith( ".hpk" ) || Files.exists( Path.of( word ) ) ) return Optional.empty();
    String[] parts = word.split( "@", 2 );
    if ( !ManifestReader.PLUGIN_ID.matcher( parts[ 0 ] ).matches() ) return Optional.empty();
    if ( parts.length == 2 && !Version.isSemver( parts[ 1 ] ) ) {
      throw new IllegalArgumentException( word + ": the version after @ must be a version such as 1.2.0" );
    }
    return Optional.of( parts );
  }

  /**
   * A package downloaded from the catalog's source.
   *
   * @param source where it came from, for the record: {@code portal:<url> <file>} or {@code mirror:<url> <file>}
   */
  record Downloaded( Path file, String source ) { }

  /** Downloads the version to install into {@code dir}, to be staged like any package file. */
  Downloaded download( Main.Args a, Main.Report r, String[] word, Resolver.Target target, Path dir )
    throws IOException, PackageRefusedException {
    CatalogSource source = source();
    PluginCatalog c = catalog( r, source );
    Version wanted = word.length == 2 ? Version.parse( word[ 1 ] ) : null;
    PluginCatalog.Entry e = CatalogOffers.choose( c, target, word[ 0 ], wanted, a.beta ).orElseThrow(
      () -> new IllegalArgumentException( c.plugin( word[ 0 ] ).isEmpty() ? word[ 0 ] + " isn't in the catalog"
        : wanted != null ? word[ 0 ] + " " + wanted + " isn't in the catalog"
        : "The catalog has no version of " + word[ 0 ] + " this installation can run and doesn't have yet"
          + " (see available)" ) );
    if ( e.withdrawn() ) {
      throw new IllegalArgumentException( e.pluginId() + " " + e.version() + " has been withdrawn: "
        + e.withdrawnReason() );
    }
    Path file = dir.resolve( e.pluginId() + "-" + e.version() + ".hpk" );
    source.download( e, file, Limits.DEFAULT.packageBytes() );
    r.json.put( "from", source.kind() );
    r.line( "Downloaded " + e.pluginId() + " " + e.version() + " from the " + source.kind() + " " + source.address()
      + "; its SHA-256 is the catalog's." );
    return new Downloaded( file, source.kind() + ":" + source.address() + " " + file.getFileName() );
  }

  /**
   * {@code mirror --out <folder>}: copies the portal's catalog, its signature and every version that isn't withdrawn
   * into a folder an internal web server can serve (CWBA-568, the layout in {@link MirrorClient}). The catalog is
   * checked first, so nothing is written from one this installation wouldn't accept. A package already in the folder
   * with the catalog's SHA-256 isn't downloaded again. The catalog goes in last, so a mirror never lists a package it
   * lacks because of this run; packages the catalog no longer lists are left.
   */
  int mirror( Main.Args a, Main.Report r ) throws IOException, PackageRefusedException {
    if ( a.out == null ) {
      throw new IllegalArgumentException( "mirror needs --out <folder>, the folder the internal web server serves" );
    }
    CatalogFiles.Link link = CatalogFiles.link( inst.layout ).orElseThrow( () -> new IllegalArgumentException(
      "mirror copies the portal's catalog: link this installation first (link --portal <url> --token-file <file>)" ) );
    CatalogSource portal = portals.open( link.portal(), CatalogFiles.token( inst.layout ) );
    PortalClient.Fetched f = portal.catalog();
    PluginCatalog c = catalog( r, portal, f );
    Path folder = Path.of( a.out ).toAbsolutePath().normalize();
    Path packages = folder.resolve( MirrorClient.PACKAGES );
    Files.createDirectories( packages );
    ArrayNode copied = r.json.putArray( "copied" );
    ArrayNode kept = r.json.putArray( "kept" );
    ArrayNode failed = r.json.putArray( "failed" );
    for ( PluginCatalog.Plugin p : c.plugins() ) {
      for ( PluginCatalog.Entry e : p.versions() ) {
        if ( e.withdrawn() ) continue;
        String name = e.pluginId() + " " + e.version();
        if ( e.file() == null || !MirrorClient.FILE.matcher( e.file() ).matches() ) {
          failed.add( name );
          r.warning( name + ": the catalog names no package file a mirror can serve; servers can't install it from"
            + " this mirror" );
          continue;
        }
        Path target = packages.resolve( e.file() );
        if ( Files.isRegularFile( target ) && e.sha256().equals( sha256( target ) ) ) {
          kept.add( e.file() );
          continue;
        }
        Path part = packages.resolve( e.file() + ".part" );
        try {
          portal.download( e, part, Limits.DEFAULT.packageBytes() );
          Files.move( part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
          copied.add( e.file() );
          r.line( "copied: " + e.file() );
        } catch ( IOException | PackageRefusedException x ) {
          Files.deleteIfExists( part );
          failed.add( name );
          r.warning( name + ": " + x.getMessage() );
        }
      }
    }
    write( folder.resolve( MirrorClient.SIGNATURE ), f.signature() );
    write( folder.resolve( MirrorClient.CATALOG ), f.json() );
    r.json.put( "mirror", folder.toString() );
    r.line( "Wrote the catalog and " + ( copied.size() + kept.size() ) + " packages to " + folder + " (" + copied.size()
      + " new). Serve the folder over https and set " + CatalogFiles.MIRROR_SETTING + "=<its address> in "
      + PluginSettings.SETTINGS + ", or catalog: <its address> in plugins.yaml." );
    return failed.isEmpty() ? Main.DONE : Main.ERROR;
  }

  private static void write( Path file, byte[] bytes ) throws IOException {
    Path tmp = file.resolveSibling( file.getFileName() + ".tmp" );
    Files.write( tmp, bytes );
    Files.move( tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
  }

  private static String sha256( Path file ) throws IOException {
    try ( InputStream in = Files.newInputStream( file ) ) {
      MessageDigest d = MessageDigest.getInstance( "SHA-256" );
      byte[] buffer = new byte[ 65536 ];
      for ( int n; ( n = in.read( buffer ) ) > 0; ) d.update( buffer, 0, n );
      return HexFormat.of().formatHex( d.digest() );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }
}
