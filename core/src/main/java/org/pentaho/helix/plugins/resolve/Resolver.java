/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.resolve;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.version.Version;

/**
 * Checks whether a plugin can be installed where it is going: Helix version, Kettle line, Java, server libraries,
 * the plugins it needs, plugins that need the version it replaces, and clashes with what installed plugins provide.
 *
 * <p>Development builds count as their release: a server at Helix 1.0.0-SNAPSHOT meets {@code >=1.0.0}, and a library
 * at 11.1.0.0-SNAPSHOT meets {@code >=11.1.0.0}, and so does a needed plugin: studio-common 0.2.1-SNAPSHOT meets
 * {@code ^0.2.0}. The patched libraries keep one SNAPSHOT version, so a requirement that
 * must tell a patched build from a stock one lists the accepted SHA-256 values.</p>
 */
public final class Resolver {

  /**
   * Where a plugin is being installed.
   *
   * @param helix       the Helix version, or null outside a Helix server (a PDI installation)
   * @param kettleLine  the Kettle line, such as 11.1, or null when there is no Kettle
   * @param java        the Java feature version that will run the plugin
   * @param libraries   the server's patched libraries, empty outside a server
   * @param installed   the plugins installed there now
   */
  public record Target( Version helix, String kettleLine, int java, List<ServerFacts.Library> libraries,
                        List<Manifest> installed ) {

    /** A Helix server, from its provides.json. */
    public static Target server( ServerFacts facts, List<Manifest> installed ) {
      return new Target( facts.helix(), facts.kettleLine(), Runtime.version().feature(), facts.libraries(), installed );
    }

    /** A PDI installation of a Kettle line. */
    public static Target pdi( String kettleLine, List<Manifest> installed ) {
      return new Target( null, kettleLine, Runtime.version().feature(), List.of(), installed );
    }
  }

  /**
   * The outcome: refusals (nothing may be installed while there is one) and warnings (shown, not blocking).
   */
  public record Result( List<Refusal> refusals, List<String> warnings ) {
    public boolean ok() {
      return refusals.isEmpty();
    }
  }

  private Resolver() {
  }

  public static Result check( Manifest plugin, Target target ) {
    List<Refusal> no = new ArrayList<>();
    List<String> warn = new ArrayList<>();
    String who = plugin.name() + " " + plugin.version();
    Manifest.Requires req = plugin.requires();

    if ( plugin.kind().hasServerPart() || ( plugin.kind() == Manifest.Kind.LIBRARY && target.helix() != null ) ) {
      if ( target.helix() == null ) {
        no.add( new Refusal( Reason.HELIX_VERSION, who + " is a Helix server plugin; it can't be installed here" ) );
      } else if ( req.helix() != null && !req.helix().acceptsBuild( target.helix() ) ) {
        no.add( new Refusal( Reason.HELIX_VERSION, who + " needs Helix " + req.helix() + "; this server is Helix "
          + target.helix() ) );
      }
    }
    if ( plugin.kind().hasPdiPart() ) {
      if ( target.kettleLine() == null ) {
        no.add( new Refusal( Reason.KETTLE_LINE, who + " has PDI parts, and there is no Kettle here" ) );
      } else if ( !req.kettle().contains( target.kettleLine() ) ) {
        no.add( new Refusal( Reason.KETTLE_LINE, who + " is built for Kettle " + String.join( ", ", req.kettle() )
          + "; this is Kettle " + target.kettleLine() ) );
      }
    }
    if ( req.java() != null && target.java() < req.java() ) {
      no.add( new Refusal( Reason.JAVA_VERSION, who + " needs Java " + req.java() + " or later; this is Java "
        + target.java() ) );
    }
    for ( Manifest.LibraryRequirement lib : target.helix() == null ? List.<Manifest.LibraryRequirement>of()
      : req.libraries() ) {
      libraryProblem( who, lib, target.libraries() ).ifPresent( m -> no.add( new Refusal( Reason.LIBRARY, m ) ) );
    }

    List<Manifest> others = target.installed().stream().filter( m -> !m.id().equals( plugin.id() ) ).toList();
    for ( Manifest.PluginRequirement need : req.plugins() ) {
      Optional<Manifest> have = others.stream().filter( m -> m.id().equals( need.id() ) ).findFirst();
      if ( have.isEmpty() ) {
        no.add( new Refusal( Reason.MISSING_PLUGIN, who + " needs the plugin " + need.id()
          + ( need.version() == null ? "" : " " + need.version() ) + ", which is not installed" ) );
      } else if ( need.version() != null && !need.version().acceptsBuild( have.get().version() ) ) {
        no.add( new Refusal( Reason.MISSING_PLUGIN, who + " needs " + need.id() + " " + need.version()
          + "; " + have.get().version() + " is installed" ) );
      } else {
        for ( String taken : need.permissions() ) {
          if ( have.get().permission( taken ).isEmpty() ) {
            no.add( new Refusal( Reason.MISSING_PLUGIN, who + " uses the permission " + taken + " of " + need.id()
              + ", which " + need.id() + " " + have.get().version() + " doesn't declare" ) );
          }
        }
      }
    }
    // an upgrade must not break plugins that need this one
    for ( Manifest other : others ) {
      for ( Manifest.PluginRequirement need : other.requires().plugins() ) {
        if ( need.id().equals( plugin.id() ) && need.version() != null && !need.version().acceptsBuild( plugin.version() ) ) {
          no.add( new Refusal( Reason.MISSING_PLUGIN, other.name() + " " + other.version() + " needs " + plugin.id()
            + " " + need.version() + "; installing " + plugin.version() + " would break it" ) );
        }
        if ( need.id().equals( plugin.id() ) ) {
          for ( String taken : need.permissions() ) {
            if ( plugin.permission( taken ).isEmpty() ) {
              no.add( new Refusal( Reason.MISSING_PLUGIN, other.name() + " " + other.version() + " uses the permission "
                + taken + " of " + plugin.id() + ", which " + plugin.version() + " doesn't declare" ) );
            }
          }
        }
      }
    }

    Manifest.Provides mine = plugin.provides();
    for ( Manifest other : others ) {
      Manifest.Provides theirs = other.provides();
      clash( no, who, other, "content type", mine.contentTypes(), theirs.contentTypes() );
      clash( no, who, other, "menu item", mine.menus(), theirs.menus() );
      clash( no, who, other, "Administration tab", mine.adminTabs(), theirs.adminTabs() );
      clash( no, who, other, "step", mine.steps(), theirs.steps() );
      clash( no, who, other, "job entry", mine.jobEntries(), theirs.jobEntries() );
      clash( no, who, other, "connector", mine.connectors(), theirs.connectors() );
      for ( String a : mine.restPaths() ) {
        for ( String b : theirs.restPaths() ) {
          if ( underOrSame( a, b ) || underOrSame( b, a ) ) {
            no.add( new Refusal( Reason.CLASH, who + " answers under " + a + ", which " + other.name()
              + " already answers under (" + b + ")" ) );
          }
        }
      }
      if ( plugin.pdiFolderName().isPresent() && plugin.pdiFolderName().equals( other.pdiFolderName() ) ) {
        no.add( new Refusal( Reason.CLASH, who + " installs into the Kettle plugin folder "
          + plugin.pdiFolderName().get() + ", which " + other.name() + " already uses" ) );
      }
    }

    // bundled copies of a library that disagree: a warning, as each plugin has its own class loader
    for ( Manifest.Bundle b : mine.bundles() ) {
      List<String> versions = others.stream().flatMap( m -> m.provides().bundles().stream()
        .filter( x -> x.id().equals( b.id() ) && !x.version().equals( b.version() ) )
        .map( x -> m.name() + " has " + x.version() ) ).toList();
      if ( !versions.isEmpty() ) {
        warn.add( who + " carries " + b.id() + " " + b.version() + ", other plugins carry another version ("
          + String.join( ", ", versions ) + ")" );
      }
    }
    return new Result( List.copyOf( no ), List.copyOf( warn ) );
  }

  private static Optional<String> libraryProblem( String who, Manifest.LibraryRequirement lib,
                                                  List<ServerFacts.Library> server ) {
    List<ServerFacts.Library> copies = server.stream().filter( l -> l.name().equals( lib.name() ) ).toList();
    if ( copies.isEmpty() ) {
      return Optional.of( who + " needs the server library " + lib.name() + ", which this server doesn't have" );
    }
    // the server's own copy (WEB-INF/lib) decides; copies inside Kettle plugin folders serve those plugins
    ServerFacts.Library main = copies.stream().filter( l -> l.path().contains( "/WEB-INF/lib/" ) ).findFirst()
      .orElse( copies.get( 0 ) );
    if ( lib.version() != null && !lib.version().acceptsBuild( main.version() ) ) {
      return Optional.of( who + " needs " + lib.name() + " " + lib.version() + "; this server has "
        + main.version() );
    }
    if ( !lib.sha256().isEmpty() && !lib.sha256().contains( main.sha256() ) ) {
      return Optional.of( who + " needs a build of " + lib.name() + " with fixes this server's copy doesn't have ("
        + main.path() + ", sha256 " + main.sha256().substring( 0, 12 ) + ")" );
    }
    return Optional.empty();
  }

  private static void clash( List<Refusal> no, String who, Manifest other, String what, List<String> mine,
                             List<String> theirs ) {
    for ( String x : mine ) {
      if ( theirs.contains( x ) ) {
        no.add( new Refusal( Reason.CLASH, who + " adds the " + what + " " + x + ", which " + other.name() + " "
          + other.version() + " already adds" ) );
      }
    }
  }

  private static boolean underOrSame( String a, String b ) {
    String x = a.endsWith( "/" ) ? a : a + "/";
    String y = b.endsWith( "/" ) ? b : b + "/";
    return x.startsWith( y );
  }
}
