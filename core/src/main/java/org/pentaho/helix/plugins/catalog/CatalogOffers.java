/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.version.Version;

/**
 * What the catalog offers one installation (CWBA-588): plugins it can install, updates for installed ones, and the
 * installed versions the catalog marks withdrawn. Only versions this installation can run are offered: each is checked
 * with {@link Resolver} against the Helix version, Kettle line, Java, server libraries and the plugins installed.
 * What the catalog doesn't carry (clashes of menus, content types, steps) is checked when the package is staged.
 */
public final class CatalogOffers {

  /**
   * @param installed     the installed version, or null
   * @param offer         the newest version this installation can run, newer than the installed one
   * @param newer         a newer version it can't run, with {@code why}, or null
   */
  public record Offer( String id, String name, Version installed, PluginCatalog.Entry offer, PluginCatalog.Entry newer,
                       List<String> why ) { }

  public record Withdrawn( String id, Version version, String reason ) { }

  /**
   * @param notOffered plugins not installed whose every version this installation can't run, with the newest's reason
   */
  public record Result( List<Offer> available, List<Offer> updates, List<Withdrawn> withdrawn,
                        List<String> notOffered ) { }

  private CatalogOffers() {
  }

  /** @param beta also offer pre-releases (the beta channel) */
  public static Result of( PluginCatalog catalog, Resolver.Target target, boolean beta ) {
    Map<String, Manifest> installed = target.installed().stream()
      .collect( Collectors.toMap( Manifest::id, Function.identity(), ( a, b ) -> a ) );
    List<Offer> available = new ArrayList<>();
    List<Offer> updates = new ArrayList<>();
    List<Withdrawn> withdrawn = new ArrayList<>();
    List<String> notOffered = new ArrayList<>();
    for ( PluginCatalog.Plugin p : catalog.plugins() ) {
      Manifest current = installed.get( p.id() );
      if ( current != null ) {
        catalog.entry( p.id(), current.version() ).filter( PluginCatalog.Entry::withdrawn ).ifPresent( e ->
          withdrawn.add( new Withdrawn( p.id(), current.version(), e.withdrawnReason() ) ) );
      }
      List<PluginCatalog.Entry> candidates = p.versions().stream()
        .filter( e -> !e.withdrawn() && e.download() != null && ( beta || !e.beta() ) )
        .filter( e -> current == null || e.version().compareTo( current.version() ) > 0 )
        .sorted( Comparator.comparing( PluginCatalog.Entry::version ).reversed() ).toList();
      PluginCatalog.Entry offer = null;
      PluginCatalog.Entry newer = null;
      List<String> why = List.of();
      for ( PluginCatalog.Entry e : candidates ) {
        Resolver.Result r = Resolver.check( e.manifest(), target );
        if ( r.ok() ) {
          offer = e;
          break;
        }
        if ( newer == null ) {
          newer = e;
          why = r.refusals().stream().map( Refusal::message ).toList();
        }
      }
      if ( offer != null ) {
        ( current == null ? available : updates ).add( new Offer( p.id(), p.name(),
          current == null ? null : current.version(), offer, newer, why ) );
      } else if ( current == null && newer != null ) {
        notOffered.add( p.id() + ": " + String.join( "; ", why ) );
      } else if ( current != null && newer != null ) {
        updates.add( new Offer( p.id(), p.name(), current.version(), null, newer, why ) );
      }
    }
    return new Result( List.copyOf( available ), List.copyOf( updates ), List.copyOf( withdrawn ),
      List.copyOf( notOffered ) );
  }

  /** The version to install for {@code id}: the one asked for, else the newest this installation can run. */
  public static Optional<PluginCatalog.Entry> choose( PluginCatalog catalog, Resolver.Target target, String id,
                                                      Version version, boolean beta ) {
    if ( version != null ) {
      return catalog.entry( id, version );
    }
    Result r = of( catalog, target, beta );
    return java.util.stream.Stream.concat( r.available().stream(), r.updates().stream() )
      .filter( o -> o.id().equals( id ) && o.offer() != null ).map( Offer::offer ).findFirst();
  }
}
