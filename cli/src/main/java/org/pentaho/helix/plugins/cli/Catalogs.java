package org.pentaho.helix.plugins.cli;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.catalog.CatalogFiles;
import org.pentaho.helix.plugins.catalog.CatalogOffers;
import org.pentaho.helix.plugins.catalog.PluginCatalog;
import org.pentaho.helix.plugins.catalog.PortalClient;
import org.pentaho.helix.plugins.manifest.ManifestReader;
import org.pentaho.helix.plugins.pkg.Limits;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.version.Version;

/**
 * The portal's plugin catalog on the command line (CWBA-588): {@code link}, {@code unlink}, {@code available}, and
 * {@code install} / {@code upgrade} by id. They read the same files in {@code .plugin-manager/} as the server
 * ({@link CatalogFiles}), so the console and the command line offer the same. A package from the portal is checked
 * against the catalog's SHA-256, then staged exactly like a package file. Installations without a link keep using
 * files and bundles.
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

  /** The catalog, checked; with the link it came from. */
  private PluginCatalog catalog( Main.Report r ) throws IOException, PackageRefusedException {
    CatalogFiles.Link link = CatalogFiles.link( inst.layout ).orElseThrow( () -> new IllegalArgumentException(
      "This installation isn't linked to the portal: run link --portal <url> --token-file <file>, or install from"
        + " package files and bundles" ) );
    PortalClient.Fetched f = portals.open( link.portal(), CatalogFiles.token( inst.layout ) ).catalog();
    PluginCatalog c = PluginCatalog.read( f.json(), f.signature(), CatalogFiles.catalogKeys( inst.layout ) );
    r.json.put( "portal", link.portal().toString() );
    r.json.put( "catalogSignedBy", c.signedBy() );
    c.skipped().forEach( s -> r.warning( "The catalog lists a version this tool can't read: " + s ) );
    return c;
  }

  int available( Main.Args a, Main.Report r, Resolver.Target target ) throws IOException, PackageRefusedException {
    PluginCatalog c = catalog( r );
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

  /** Downloads the version to install into {@code dir} and returns the file, to be staged like any package file. */
  Path download( Main.Args a, Main.Report r, String[] word, Resolver.Target target, Path dir )
    throws IOException, PackageRefusedException {
    PluginCatalog c = catalog( r );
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
    portals.open( CatalogFiles.link( inst.layout ).orElseThrow().portal(), CatalogFiles.token( inst.layout ) )
      .download( e, file, Limits.DEFAULT.packageBytes() );
    r.json.put( "from", "portal" );
    r.line( "Downloaded " + e.pluginId() + " " + e.version() + " from the portal; its SHA-256 is the catalog's." );
    return file;
  }
}
