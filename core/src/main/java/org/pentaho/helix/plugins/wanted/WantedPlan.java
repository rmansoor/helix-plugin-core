package org.pentaho.helix.plugins.wanted;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.version.Version;

/**
 * What it takes to get from what is installed to a {@link WantedState} (CWBA-566). Computing a plan changes nothing;
 * staging its steps is up to the caller, which checks each package as for any other install.
 * <ul>
 *   <li>A wanted plugin that isn't installed is installed from the newest package in range.</li>
 *   <li>One installed outside its range is upgraded to the newest package in range. Going back is not done here
 *   (that is roll back), so an installed version above the range is a problem.</li>
 *   <li>With remove-others, Plugin Manager plugins that are not listed are removed (their data is kept). Built-in
 *   plugins are never touched.</li>
 *   <li>Plugins that take part in signing in are installed when missing, but never upgraded or removed this way: that
 *   needs the local administrator check on the Plugins page.</li>
 *   <li>A plugin with a change already waiting is left alone.</li>
 * </ul>
 */
public final class WantedPlan {

  public enum Kind {
    /** Nothing to do. */
    KEEP,
    INSTALL,
    UPGRADE,
    REMOVE,
    /** Wanted but can't be done; reported, and the rest goes ahead. */
    PROBLEM;

    public String json() {
      return name().toLowerCase();
    }
  }

  /** One plugin's step. {@code from}/{@code to} are versions; {@code pkg} the package for install and upgrade. */
  public record Step( Kind kind, String id, String from, String to, Path pkg, String message ) { }

  /** A package found in the packages folder, by its file name ({@code <id>-<version>.hpk}). */
  public record Available( String id, Version version, Path file ) { }

  private static final Pattern NAME = Pattern.compile( "([a-z][a-z0-9-]*?)-(\\d+\\.\\d+[0-9A-Za-z.+-]*)\\.hpk" );

  private final List<Step> steps;

  private WantedPlan( List<Step> steps ) {
    this.steps = List.copyOf( steps );
  }

  public List<Step> steps() {
    return steps;
  }

  /** Install, upgrade and remove steps. */
  public List<Step> changes() {
    return steps.stream().filter( s -> s.kind() == Kind.INSTALL || s.kind() == Kind.UPGRADE
      || s.kind() == Kind.REMOVE ).toList();
  }

  public List<Step> problems() {
    return steps.stream().filter( s -> s.kind() == Kind.PROBLEM ).toList();
  }

  /** The packages in a folder (not its subfolders), by file name; files that aren't named as packages are skipped. */
  public static List<Available> scan( Path folder ) throws IOException {
    List<Available> out = new ArrayList<>();
    if ( !Files.isDirectory( folder ) ) {
      return out;
    }
    try ( Stream<Path> s = Files.list( folder ) ) {
      for ( Path f : s.sorted().toList() ) {
        Matcher m = NAME.matcher( f.getFileName().toString() );
        if ( m.matches() && Files.isRegularFile( f, LinkOption.NOFOLLOW_LINKS ) ) {
          try {
            out.add( new Available( m.group( 1 ), Version.parse( m.group( 2 ) ), f ) );
          } catch ( IllegalArgumentException e ) {
            // not a version: not a package name
          }
        }
      }
    }
    return out;
  }

  /**
   * @param wanted    the file
   * @param installed manifests of the plugins the Plugin Manager installed
   * @param builtIn   folder names of plugins there that the Plugin Manager didn't install
   * @param pending   ids with a change waiting for the next start
   * @param signIn    ids that take part in signing in, besides those whose manifest says so
   * @param available the packages that can be used
   */
  public static WantedPlan compute( WantedState wanted, List<Manifest> installed, Set<String> builtIn,
                                    Set<String> pending, Predicate<String> signIn, List<Available> available ) {
    Map<String, Manifest> byId = new TreeMap<>();
    installed.forEach( m -> byId.put( m.id(), m ) );
    List<Step> steps = new ArrayList<>();
    for ( WantedState.Entry e : new TreeMap<>( wanted.plugins() ).values() ) {
      String id = e.id();
      Manifest current = byId.get( id );
      if ( pending.contains( id ) ) {
        steps.add( new Step( Kind.PROBLEM, id, version( current ), null, null,
          id + " has a change waiting for the next start; it is left until that is applied or cancelled" ) );
        continue;
      }
      if ( current == null && builtIn.contains( id ) ) {
        steps.add( new Step( Kind.KEEP, id, null, null, null, id + " is built in; the Plugin Manager leaves it" ) );
        continue;
      }
      if ( current != null && e.version().contains( current.version() ) ) {
        steps.add( new Step( Kind.KEEP, id, version( current ), null, null, null ) );
        continue;
      }
      Optional<Available> best = available.stream().filter( a -> a.id().equals( id ) && e.version().contains(
        a.version() ) ).max( Comparator.comparing( Available::version ) );
      if ( best.isEmpty() ) {
        if ( current != null && e.keepInstalled() ) {
          steps.add( new Step( Kind.KEEP, id, version( current ), null, null, "no package in " + e.version()
            + "; the installed " + current.version() + " is kept (keep-installed)" ) );
        } else {
          steps.add( new Step( Kind.PROBLEM, id, version( current ), null, null, "no package of " + id + " in "
            + e.version() + wanted.packages().map( p -> " in " + p ).orElse( " (no packages folder given)" ) ) );
        }
        continue;
      }
      Available a = best.get();
      if ( current == null ) {
        steps.add( new Step( Kind.INSTALL, id, null, a.version().toString(), a.file(), null ) );
      } else if ( a.version().compareTo( current.version() ) <= 0 ) {
        steps.add( new Step( Kind.PROBLEM, id, version( current ), a.version().toString(), null, "the installed "
          + current.version() + " is newer than " + e.version() + "; going back is a roll back, which plugins.yaml "
          + "doesn't do" ) );
      } else if ( current.takesPartInSignIn() || signIn.test( id ) ) {
        steps.add( new Step( Kind.PROBLEM, id, version( current ), a.version().toString(), null, id
          + " takes part in signing in, so it is upgraded only from the Plugins page, after the local administrator "
          + "check" ) );
      } else {
        steps.add( new Step( Kind.UPGRADE, id, version( current ), a.version().toString(), a.file(), null ) );
      }
    }
    if ( wanted.removeOthers() ) {
      for ( Manifest m : byId.values() ) {
        String id = m.id();
        if ( wanted.plugins().containsKey( id ) ) {
          continue;
        }
        if ( pending.contains( id ) ) {
          steps.add( new Step( Kind.PROBLEM, id, version( m ), null, null, id + " isn't listed, but has a change "
            + "waiting; it is left" ) );
        } else if ( m.takesPartInSignIn() || signIn.test( id ) ) {
          steps.add( new Step( Kind.PROBLEM, id, version( m ), null, null, id + " isn't listed, but takes part in "
            + "signing in, so it is removed only from the Plugins page" ) );
        } else {
          steps.add( new Step( Kind.REMOVE, id, version( m ), null, null, "not listed, and remove-others is on; "
            + "its data is kept" ) );
        }
      }
    }
    return new WantedPlan( steps );
  }

  private static String version( Manifest m ) {
    return m == null ? null : m.version().toString();
  }
}
