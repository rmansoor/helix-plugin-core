/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.wanted;

import java.io.Closeable;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.catalog.CatalogFiles;
import org.pentaho.helix.plugins.catalog.CatalogFreshness;
import org.pentaho.helix.plugins.catalog.CatalogSource;
import org.pentaho.helix.plugins.catalog.MirrorClient;
import org.pentaho.helix.plugins.catalog.PluginCatalog;
import org.pentaho.helix.plugins.catalog.PortalClient;
import org.pentaho.helix.plugins.pkg.Limits;
import org.pentaho.helix.plugins.stage.Layout;

/**
 * The packages a {@link WantedState} can use: those in its packages folder, and, when its {@code catalog} names a
 * mirror (CWBA-568), the versions in the mirror's catalog. The catalog is checked with the installation's catalog keys;
 * a mirror that can't be read is a warning, and the plugins only it could supply become problems in the plan. Packages
 * from the mirror are downloaded only for the installs and upgrades a plan picks ({@link #fetch}), into a folder that
 * {@link #close} deletes. A version in both the packages folder and the mirror comes from the folder.
 */
public final class WantedSources implements Closeable {

  private final List<WantedPlan.Available> available = new ArrayList<>();
  private final Map<Path, PluginCatalog.Entry> fromMirror = new HashMap<>();
  private final List<String> warnings = new ArrayList<>();
  private CatalogSource mirror;
  /** Why the mirror's catalog can't be read, or null. */
  private String unreadable;
  private Path dir;

  private WantedSources() {
  }

  public static WantedSources open( WantedState wanted, Layout layout ) throws IOException {
    return open( wanted, layout, MirrorClient::new, Clock.systemUTC() );
  }

  /**
   * @param mirrors opens the mirror; tests replace it
   * @param clock   for the catalog's age
   */
  public static WantedSources open( WantedState wanted, Layout layout, Function<URI, ? extends CatalogSource> mirrors,
                                    Clock clock ) throws IOException {
    WantedSources s = new WantedSources();
    if ( wanted.packages().isPresent() ) {
      s.available.addAll( WantedPlan.scan( wanted.packages().get() ) );
    }
    if ( wanted.mirror().isEmpty() ) {
      return s;
    }
    CatalogSource m = mirrors.apply( wanted.mirror().get() );
    PluginCatalog catalog;
    try {
      PortalClient.Fetched f = m.catalog();
      catalog = PluginCatalog.read( f.json(), f.signature(), CatalogFiles.catalogKeys( layout ) );
      // CWBA-568: never an older catalog than one already read
      CatalogFreshness.Age age = CatalogFreshness.check( layout, catalog, clock.instant() );
      if ( age.old() ) s.warnings.add( age.warning() );
    } catch ( IOException | PackageRefusedException e ) {
      String why = "the mirror " + m.address() + " can't be read: " + e.getMessage();
      s.unreadable = why;
      s.warnings.add( "The plugin catalog at " + why );
      return s;
    }
    catalog.skipped().forEach( x -> s.warnings.add( "The mirror's catalog lists a version this tool can't read: "
      + x ) );
    s.mirror = m;
    s.dir = Files.createTempDirectory( "helix-mirror-" );
    for ( String id : wanted.plugins().keySet() ) {
      catalog.plugin( id ).ifPresent( p -> p.versions().stream().filter( e -> !e.withdrawn() && e.file() != null
        && MirrorClient.FILE.matcher( e.file() ).matches() ).forEach( e -> {
          // named as the plan expects (id-version.hpk): the checks compare the name with what the package holds
          Path placeholder = s.dir.resolve( e.pluginId() + "-" + e.version() + ".hpk" );
          s.available.add( new WantedPlan.Available( e.pluginId(), e.version(), placeholder ) );
          s.fromMirror.put( placeholder, e );
        } ) );
    }
    return s;
  }

  /** The packages the plan can choose from; the packages folder's first. */
  public List<WantedPlan.Available> available() {
    return List.copyOf( available );
  }

  /** Problems reading the mirror, to show; the plan still runs with the packages folder. */
  public List<String> warnings() {
    return List.copyOf( warnings );
  }

  /**
   * Downloads the mirror's packages the plan's installs and upgrades use. One that can't be downloaded, or isn't the
   * package the catalog names, becomes a problem step; the rest go ahead. When the mirror's catalog couldn't be read,
   * the plugins without a package say why.
   */
  public WantedPlan fetch( WantedPlan plan ) throws IOException {
    if ( unreadable != null ) {
      return WantedPlan.of( plan.steps().stream().map( s -> s.kind() == WantedPlan.Kind.PROBLEM && s.pkg() == null
        && s.message() != null && s.message().startsWith( "no package of " )
        ? new WantedPlan.Step( s.kind(), s.id(), s.from(), s.to(), null, s.message() + "; " + unreadable ) : s )
        .toList() );
    }
    if ( mirror == null ) {
      return plan;
    }
    List<WantedPlan.Step> out = new ArrayList<>();
    for ( WantedPlan.Step s : plan.steps() ) {
      PluginCatalog.Entry e = s.pkg() == null ? null : fromMirror.get( s.pkg() );
      if ( e == null || Files.exists( s.pkg() ) ) {
        out.add( s );
        continue;
      }
      try {
        mirror.download( e, s.pkg(), Limits.DEFAULT.packageBytes() );
        out.add( s );
      } catch ( IOException | PackageRefusedException x ) {
        out.add( new WantedPlan.Step( WantedPlan.Kind.PROBLEM, s.id(), s.from(), s.to(), null, "from the mirror "
          + mirror.address() + ": " + x.getMessage() ) );
      }
    }
    return WantedPlan.of( out );
  }

  /** Where a package of the plan came from, for the record: {@code mirror:<address> <file>}, or its path. */
  public String source( Path pkg ) {
    PluginCatalog.Entry e = fromMirror.get( pkg );
    return e == null ? pkg.toString() : "mirror:" + mirror.address() + " " + e.file();
  }

  /** Deletes the downloaded packages. */
  @Override
  public void close() throws IOException {
    if ( dir == null || !Files.isDirectory( dir ) ) {
      return;
    }
    try ( Stream<Path> files = Files.list( dir ) ) {
      for ( Path p : files.toList() ) {
        Files.deleteIfExists( p );
      }
    }
    Files.deleteIfExists( dir );
  }
}
