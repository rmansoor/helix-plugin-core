/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.pentaho.helix.plugins.HelixPluginCore;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.pkg.Limits;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.stage.Action;
import org.pentaho.helix.plugins.stage.Applier;
import org.pentaho.helix.plugins.stage.Layout;
import org.pentaho.helix.plugins.stage.PluginLock;
import org.pentaho.helix.plugins.stage.Stager;
import org.pentaho.helix.plugins.stage.PackageCheck;
import org.pentaho.helix.plugins.wanted.WantedApply;
import org.pentaho.helix.plugins.wanted.WantedPlan;
import org.pentaho.helix.plugins.wanted.WantedSources;
import org.pentaho.helix.plugins.wanted.WantedState;

/**
 * {@code helix-plugins} and {@code pdi-plugins}. Offline mode (CWBA-564, CWDI-360) changes the plugin folders of a
 * Helix server or a PDI installation directly; changes are staged and applied at the next start, or by {@code apply}
 * while nothing runs from the installation. Online mode ({@code --url}, CWBA-565, see {@link Online}) stages the same
 * changes through a running server's Plugin Manager API with a token. See docs/command-line.md.
 */
public final class Main {

  /** Exit codes (also in docs/command-line.md). 4 and 5 come from {@link Refusal.Reason#exitCode()}. */
  static final int DONE = 0;
  static final int ERROR = 1;
  static final int NOTHING_TO_DO = 2;
  static final int RESTART_NEEDED = 3;
  static final int REQUIREMENT = 4;
  static final int SIGNATURE = 5;
  static final int SAFETY = 6;

  private static final ObjectMapper JSON = new ObjectMapper();

  static final String USAGE = String.join( "\n",
    "usage: helix-plugins --server <pentaho-solutions/system> <command> [options]",
    "       helix-plugins --url <https://host/pentaho> --account <script account> --token-file <file> <command>",
    "       pdi-plugins [--pdi <data-integration/plugins>] <command> [options]",
    "",
    "commands:",
    "  list                        installed plugins and waiting changes",
    "  status                      waiting changes, an unfinished apply, changes that failed",
    "  verify <file.hpk>           check a package without staging it",
    "  install <file.hpk>          stage an install (also: install --file <file.hpk>)",
    "  install --bundle <b.zip>    stage what an offline bundle's plugins.yaml needs, from the bundle",
    "  bundle --for <plugins.yaml> --out <b.zip>  collect the packages a plugins.yaml needs, for a site",
    "                              without internet (needs no installation)",
    "  upgrade <file.hpk>          stage an upgrade to a newer version (to go back, use rollback)",
    "  remove <id> [--remove-data] stage taking a plugin out; its data is kept unless --remove-data",
    "  rollback <id>               stage putting the kept previous version back",
    "  cancel <id>                 drop a waiting change",
    "  plan                        show what the next start will apply",
    "  plan <plugins.yaml>         show what it takes to match a wanted-state file, packages checked; changes nothing",
    "  apply                       apply waiting changes now; only while nothing runs from the installation",
    "  apply <plugins.yaml>        pdi-plugins: match a wanted-state file now (stage and apply), for a PDI or",
    "                              Carte start-up script; packages get the same checks as any install",
    "  link --portal <url> --token-file <file>  link the installation to the license portal, with a server link",
    "                              token from the portal's API tokens page (stored readable by you only)",
    "  unlink                      forget the portal link",
    "  available [--beta]          plugins and updates in the portal's catalog this installation can run, and",
    "                              installed versions the catalog marks withdrawn",
    "  install <id>[@<version>]    stage an install from the portal's catalog (also upgrade <id>[@<version>])",
    "  mirror --out <folder>       copy the portal's catalog and packages into a folder for an internal web server;",
    "                              installations read it with catalog-mirror=<url> in plugin-manager.properties",
    "                              (then available and install <id> need no link) or catalog: <url> in plugins.yaml",
    "  driver list                 connectors whose driver you install: state, installed files, who and when",
    "  driver add <id> <file.jar>  check and add a driver you downloaded from its vendor (next start)",
    "  driver replace <id> <jar>   stage a newer driver; the old one is kept for one rollback (next start)",
    "  driver rollback <id>        stage the driver the last replace took out (next start)",
    "  driver remove <id> <file>   take a driver file out (next start); connections are kept",
    "",
    "options: --json  --yes (no questions)  --kettle-line <9.4|10.1|11.1> (pdi-plugins)",
    "online:  the token is in --token-file (yours only, like an ssh key) or HELIX_PLUGINS_TOKEN; plain HTTP only",
    "         to this computer unless --allow-http; apply is offline only",
    "exit codes: 0 done, 1 error, 2 nothing to do, 3 restart needed, 4 requirement not met,",
    "            5 signature or checksum failed, 6 refused by a safety rule" );

  /** Tells whether a process runs from a folder; replaced in tests. */
  interface Processes {
    Optional<String> runningFrom( Path home );
  }

  private final PrintStream out;
  private final PrintStream err;
  private final Clock clock;
  private final Processes processes;
  private final boolean terminal;
  private final BufferedReader in;
  private final Map<String, String> env;
  /** Opens the portal; replaced in tests. */
  Catalogs.Portals portals = org.pentaho.helix.plugins.catalog.PortalClient::new;

  Main( PrintStream out, PrintStream err, Clock clock, Processes processes, boolean terminal, BufferedReader in ) {
    this( out, err, clock, processes, terminal, in, System.getenv() );
  }

  Main( PrintStream out, PrintStream err, Clock clock, Processes processes, boolean terminal, BufferedReader in,
        Map<String, String> env ) {
    this.env = env;
    this.out = out;
    this.err = err;
    this.clock = clock;
    this.processes = processes;
    this.terminal = terminal;
    this.in = in;
  }

  public static void main( String[] args ) {
    Main m = new Main( System.out, System.err, Clock.systemUTC(), Main::runningFrom, System.console() != null,
      new BufferedReader( new InputStreamReader( System.in, StandardCharsets.UTF_8 ) ) );
    System.exit( m.run( args ) );
  }

  // ---- arguments ----

  static final class Args {
    String server;
    String pdi;
    String kettleLine;
    boolean json;
    boolean yes;
    boolean removeData;
    String file;
    String url;
    String account;
    String tokenFile;
    String forFile;
    String out;
    String bundle;
    boolean allowHttp;
    String portal;
    boolean beta;
    final List<String> words = new ArrayList<>();
  }

  static Args parse( String[] argv ) {
    Args a = new Args();
    for ( int i = 0; i < argv.length; i++ ) {
      String s = argv[ i ];
      switch ( s ) {
        case "--server" -> a.server = value( argv, ++i, s );
        case "--pdi" -> a.pdi = value( argv, ++i, s );
        case "--kettle-line" -> a.kettleLine = value( argv, ++i, s );
        case "--file" -> a.file = value( argv, ++i, s );
        case "--url" -> a.url = value( argv, ++i, s );
        case "--account" -> a.account = value( argv, ++i, s );
        case "--token-file" -> a.tokenFile = value( argv, ++i, s );
        case "--allow-http" -> a.allowHttp = true;
        case "--portal" -> a.portal = value( argv, ++i, s );
        case "--beta" -> a.beta = true;
        case "--for" -> a.forFile = value( argv, ++i, s );
        case "--out" -> a.out = value( argv, ++i, s );
        case "--bundle" -> a.bundle = value( argv, ++i, s );
        case "--token" -> throw new IllegalArgumentException( "--token would show the token to other users of this "
          + "computer; use --token-file or " + Online.TOKEN_ENV );
        case "--json" -> a.json = true;
        case "--yes", "-y" -> a.yes = true;
        case "--remove-data" -> a.removeData = true;
        case "--help", "-h" -> a.words.add( 0, "help" );
        default -> {
          if ( s.startsWith( "--" ) ) {
            throw new IllegalArgumentException( "unknown option " + s );
          }
          a.words.add( s );
        }
      }
    }
    if ( a.kettleLine != null && !a.kettleLine.matches( "\\d+\\.\\d+" ) ) {
      throw new IllegalArgumentException( "--kettle-line takes a line such as 10.1" );
    }
    return a;
  }

  private static String value( String[] argv, int i, String option ) {
    if ( i >= argv.length || argv[ i ].startsWith( "--" ) ) {
      throw new IllegalArgumentException( option + " needs a value" );
    }
    return argv[ i ];
  }

  // ---- running ----

  /** Runs one command and returns the exit code. */
  int run( String[] argv ) {
    Args a;
    try {
      a = parse( argv );
    } catch ( IllegalArgumentException e ) {
      err.println( e.getMessage() );
      err.println( USAGE );
      return ERROR;
    }
    Report r = new Report( a.json );
    if ( a.words.isEmpty() || a.words.get( 0 ).equals( "help" ) ) {
      out.println( USAGE );
      return a.words.isEmpty() ? ERROR : DONE;
    }
    String command = a.words.get( 0 );
    r.json.put( "command", command );
    int code;
    try {
      if ( command.equals( "bundle" ) ) {
        code = bundle( r, a );
        r.json.put( "exitCode", code );
        r.print( out, err );
        return code;
      }
      if ( a.url != null && a.bundle != null ) {
        throw new IllegalArgumentException( "install --bundle is offline: copy the bundle to the server and use "
          + "--server" );
      }
      if ( a.url != null ) {
        Online.Connection c = Online.connect( a, env );
        Asker ask = new Asker() {
          @Override
          public void confirm( String question ) throws Refused, IOException {
            Main.this.confirm( a, question );
          }

          @Override
          public void confirmTyped( String expected, String question ) throws Refused, IOException {
            Main.this.confirmTyped( a, expected, question );
          }
        };
        code = new Online( c ).run( command, a, r, ask );
        r.json.put( "exitCode", code );
        r.print( out, err );
        return code;
      }
      if ( ( a.server == null ) == ( a.pdi == null ) ) {
        throw new IllegalArgumentException( "give the installation: --server <pentaho-solutions/system> or "
          + "--pdi <data-integration/plugins>" );
      }
      Installation inst = a.server != null ? Installation.server( Path.of( a.server ) )
        : Installation.pdi( Path.of( a.pdi ), a.kettleLine );
      r.json.put( "installation", inst.layout.base().toString() );
      r.json.put( "kind", inst.isPdi() ? "pdi" : "server" );
      code = switch ( command ) {
        case "list" -> list( inst, r );
        case "plan" -> a.words.size() > 1 ? wantedPlan( inst, r, Path.of( a.words.get( 1 ) ) ) : status( inst, r, true );
        case "status" -> status( inst, r, false );
        case "verify" -> verify( inst, r, file( a ) );
        case "install" -> a.bundle != null ? installBundle( inst, r, a ) : stageOrFromPortal( inst, r, a, Action.INSTALL );
        case "upgrade" -> stageOrFromPortal( inst, r, a, Action.UPGRADE );
        case "link" -> new Catalogs( inst, clock, portals ).link( a, r, who() );
        case "unlink" -> new Catalogs( inst, clock, portals ).unlink( r );
        case "mirror" -> new Catalogs( inst, clock, portals ).mirror( a, r );
        case "available" -> {
          List<String> warnings = new ArrayList<>();
          int c = new Catalogs( inst, clock, portals ).available( a, r,
            inst.target( new Places( inst, clock ).installed(), warnings ) );
          warnings.forEach( r::warning );
          yield c;
        }
        case "remove" -> remove( inst, r, a );
        case "rollback" -> rollback( inst, r, a );
        case "cancel" -> cancel( inst, r, id( a ) );
        case "apply" -> a.words.size() > 1 ? applyWanted( inst, r, Path.of( a.words.get( 1 ) ) ) : apply( inst, r );
        case "driver" -> {
          if ( inst.isPdi() ) {
            throw new IllegalArgumentException( "driver is for a Helix server (--server); on a PDI or Carte machine, "
              + "put the jar in the connector-drivers folder" );
          }
          yield new Drivers( inst.layout.base(), clock, who() ).run( a.words, r );
        }
        default -> throw new IllegalArgumentException( "unknown command " + command );
      };
    } catch ( PackageRefusedException e ) {
      for ( Refusal x : e.refusals() ) {
        r.refusal( x );
      }
      code = e.refusals().stream().mapToInt( x -> x.reason().exitCode() ).max().orElse( REQUIREMENT );
    } catch ( Refused e ) {
      r.error( e.getMessage() );
      code = e.code;
    } catch ( IllegalArgumentException e ) {
      r.error( e.getMessage() );
      if ( !a.json ) {
        err.println( USAGE );
      }
      code = ERROR;
    } catch ( PluginLock.Busy e ) {
      r.error( e.getMessage() );
      code = ERROR;
    } catch ( IOException | RuntimeException e ) {
      r.error( e.getMessage() == null ? e.toString() : e.getMessage() );
      code = ERROR;
    }
    r.json.put( "exitCode", code );
    r.print( out, err );
    return code;
  }

  /** A refusal that is not about the package: safety rules, a missing answer. */
  static final class Refused extends Exception {
    final int code;

    Refused( int code, String message ) {
      super( message );
      this.code = code;
    }
  }

  /** Questions before a change; online mode asks through the same terminal rules. */
  interface Asker {
    void confirm( String question ) throws Refused, IOException;

    void confirmTyped( String expected, String question ) throws Refused, IOException;
  }

  static String file( Args a ) {
    if ( a.file != null ) {
      return a.file;
    }
    if ( a.words.size() < 2 ) {
      throw new IllegalArgumentException( a.words.get( 0 ) + " needs a package file" );
    }
    String w = a.words.get( 1 );
    if ( w.contains( "@" ) && !w.endsWith( ".hpk" ) ) {
      throw new IllegalArgumentException( w + ": installing by id and version needs the portal's catalog (link the"
        + " installation first, or set catalog-mirror); otherwise give the .hpk file" );
    }
    return w;
  }

  static String id( Args a ) {
    if ( a.words.size() < 2 ) {
      throw new IllegalArgumentException( a.words.get( 0 ) + " needs a plugin id" );
    }
    return a.words.get( 1 );
  }

  private static String who() {
    return "os:" + System.getProperty( "user.name", "unknown" );
  }

  // ---- commands ----

  private int list( Installation inst, Report r ) throws IOException {
    Places places = new Places( inst, clock );
    Stager stager = places.stager( inst.layout );
    Map<String, Manifest> byFolder = new LinkedHashMap<>();
    for ( Manifest m : stager.installed() ) {
      byFolder.put( inst.layout.folderName( m ), m );
    }
    ArrayNode plugins = r.json.putArray( "plugins" );
    Map<String, ObjectNode> byId = new LinkedHashMap<>();
    List<Path> folders = new ArrayList<>();
    try ( Stream<Path> s = Files.list( inst.layout.base() ) ) {
      s.filter( p -> Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) )
        .filter( p -> !p.getFileName().toString().startsWith( "." ) ).sorted().forEach( folders::add );
    }
    for ( Path f : folders ) {
      String name = f.getFileName().toString();
      Manifest m = byFolder.get( name );
      ObjectNode p = plugins.addObject();
      p.put( "folder", name );
      if ( m != null ) {
        p.put( "id", m.id() );
        p.put( "name", m.name() );
        p.put( "version", m.version().toString() );
        // the license id the manifest names, for the designer's window (CWDI-363); null when it needs none
        p.put( "license", m.license() );
        p.put( "managed", true );
        p.putArray( "parts" ).add( inst.layout.kind().part() );
        byId.put( m.id(), p );
        r.line( String.format( "%-32s %-12s %s", m.id(), m.version(), m.name() ) );
      } else {
        p.put( "managed", false );
        r.line( String.format( "%-32s %-12s %s", name, "-", "(not installed by the Plugin Manager)" ) );
      }
    }
    // on a server, the pdi/ parts the manager put into system/kettle/plugins (CWBA-710); Kettle's own plugins there
    // are not listed
    for ( Layout l : places.layouts() ) {
      if ( l == places.main() ) {
        continue;
      }
      for ( Manifest m : places.stager( l ).installed() ) {
        if ( !Files.exists( l.live( l.folderName( m ) ) ) ) {
          continue;
        }
        ObjectNode p = byId.get( m.id() );
        if ( p != null ) {
          ( (ArrayNode) p.get( "parts" ) ).add( l.kind().part() );
          continue;
        }
        p = plugins.addObject();
        p.put( "folder", "kettle/plugins/" + l.folderName( m ) );
        p.put( "id", m.id() );
        p.put( "name", m.name() );
        p.put( "version", m.version().toString() );
        // the license id the manifest names, for the designer's window (CWDI-363); null when it needs none
        p.put( "license", m.license() );
        p.put( "managed", true );
        p.putArray( "parts" ).add( l.kind().part() );
        byId.put( m.id(), p );
        r.line( String.format( "%-32s %-12s %s", m.id(), m.version(), m.name() + " (PDI steps, in kettle/plugins)" ) );
      }
    }
    pendingInto( places, r );
    return DONE;
  }

  private int status( Installation inst, Report r, boolean planOnly ) throws IOException {
    Places places = new Places( inst, clock );
    int waiting = pendingInto( places, r );
    boolean unfinished = false;
    for ( Layout l : places.layouts() ) {
      unfinished |= Applier.unfinished( l );
    }
    r.json.put( "unfinishedApply", unfinished );
    if ( unfinished ) {
      r.line( "An apply was cut off; the next start (or apply) finishes it." );
    }
    if ( !planOnly ) {
      ArrayNode failed = r.json.putArray( "failed" );
      for ( Layout l : places.layouts() ) {
        if ( Files.isDirectory( l.failed() ) ) {
          try ( Stream<Path> s = Files.list( l.failed() ) ) {
            s.sorted().forEach( p -> {
              failed.add( p.getFileName().toString() );
              r.line( "failed: " + p.getFileName() + " (kept in " + p + ")" );
            } );
          }
        }
      }
    }
    if ( waiting == 0 && !unfinished ) {
      r.line( "Nothing waiting for the next start." );
      return NOTHING_TO_DO;
    }
    return DONE;
  }

  /** What a wanted-state file (CWBA-566) would change here; nothing is changed. */
  private int wantedPlan( Installation inst, Report r, Path file ) throws IOException, Refused {
    try ( Planned p = planFor( inst, r, file ) ) {
      WantedPlan plan = p.plan();
      if ( !plan.problems().isEmpty() ) {
        return REQUIREMENT;
      }
      if ( plan.changes().isEmpty() ) {
        r.line( "Everything in " + file.getFileName() + " is in place." );
        return NOTHING_TO_DO;
      }
      return DONE;
    }
  }

  /** A plan, and the packages it uses; closing it deletes those downloaded from a catalog mirror. */
  private record Planned( WantedPlan plan, WantedSources sources ) implements AutoCloseable {
    @Override
    public void close() throws IOException {
      sources.close();
    }
  }

  /**
   * The plan for a wanted-state file, every package checked. With a catalog mirror in the file (CWBA-568), the
   * packages the changes use are downloaded from it to be checked.
   */
  private Planned planFor( Installation inst, Report r, Path file ) throws IOException, Refused {
    WantedState wanted;
    try {
      wanted = WantedState.read( file );
    } catch ( WantedState.Invalid e ) {
      throw new Refused( ERROR, e.getMessage() );
    }
    Places places = new Places( inst, clock );
    List<Manifest> installed = places.installed();
    Set<String> managed = new HashSet<>();
    places.stager( inst.layout ).installed().forEach( m -> managed.add( inst.layout.folderName( m ) ) );
    Set<String> builtIn = new HashSet<>();
    try ( Stream<Path> s = Files.list( inst.layout.base() ) ) {
      s.filter( p -> Files.isDirectory( p, LinkOption.NOFOLLOW_LINKS ) ).map( p -> p.getFileName().toString() )
        .filter( n -> !n.startsWith( "." ) && !managed.contains( n ) ).forEach( builtIn::add );
    }
    Set<String> pending = new HashSet<>();
    places.pending().forEach( c -> pending.add( c.id() ) );
    WantedSources sources = WantedSources.open( wanted, inst.layout,
      org.pentaho.helix.plugins.catalog.MirrorClient::new, clock );
    sources.warnings().forEach( r::warning );
    // every package the plan would use gets the checks of an install: a bad checksum or signature is a problem
    List<String> warnings = new ArrayList<>();
    WantedPlan plan;
    try {
      plan = WantedApply.verify( sources.fetch( WantedPlan.compute( wanted, installed, builtIn, pending, id -> false,
        sources.available() ) ), inst.trustedKeys(), inst.allowUnsigned(),
        p -> inst.target( others( inst, p.manifest().id() ), warnings ) );
    } catch ( IOException | RuntimeException e ) {
      sources.close();
      throw e;
    }
    warnings.stream().distinct().forEach( r::warning );
    wanted.mirror().ifPresent( m -> r.json.put( "mirror", m.toString() ) );
    r.json.put( "file", file.toAbsolutePath().normalize().toString() );
    r.json.put( "removeOthers", wanted.removeOthers() );
    ArrayNode steps = r.json.putArray( "steps" );
    for ( WantedPlan.Step st : plan.steps() ) {
      ObjectNode o = steps.addObject();
      o.put( "kind", st.kind().json() );
      o.put( "id", st.id() );
      o.put( "from", st.from() );
      o.put( "to", st.to() );
      o.put( "package", st.pkg() == null ? null : st.pkg().toString() );
      o.put( "message", st.message() );
      if ( st.kind() != WantedPlan.Kind.KEEP ) {
        r.line( String.format( "%-8s %-32s %s", st.kind().json(), st.id(), ( st.from() == null ? "" : st.from() )
          + ( st.to() == null ? "" : ( st.from() == null ? "" : " -> " ) + st.to() ) + ( st.message() == null ? ""
          : "  (" + st.message() + ")" ) ) );
      }
    }
    return new Planned( plan, sources );
  }

  /** {@code bundle --for plugins.yaml --out bundle.zip} (CWBA-567). */
  private int bundle( Report r, Args a ) throws IOException, Refused {
    if ( a.forFile == null || a.out == null ) {
      throw new IllegalArgumentException( "bundle needs --for <plugins.yaml> and --out <bundle.zip>" );
    }
    if ( a.url != null || a.server != null || a.pdi != null ) {
      throw new IllegalArgumentException( "bundle needs no installation; leave out --url, --server and --pdi" );
    }
    Path outFile = Path.of( a.out );
    Bundles.Made made = Bundles.make( Path.of( a.forFile ), outFile, clock, "helix-plugins " + HelixPluginCore.version() );
    ArrayNode list = r.json.putArray( "packages" );
    made.packages().forEach( p -> list.addObject().put( "id", p.id() ).put( "version", p.version().toString() ) );
    if ( !made.problems().isEmpty() ) {
      made.problems().forEach( x -> r.error( x ) );
      r.line( "No bundle was written." );
      return REQUIREMENT;
    }
    made.packages().forEach( p -> r.line( "bundled: " + p.id() + " " + p.version() ) );
    r.json.put( "bundle", outFile.toAbsolutePath().normalize().toString() );
    r.line( "Wrote " + outFile + " (" + made.packages().size() + " packages). On the server: helix-plugins --server "
      + "<pentaho-solutions/system> install --bundle " + outFile.getFileName() );
    return DONE;
  }

  /** {@code install --bundle bundle.zip}: stages the installs and upgrades the bundle's plugins.yaml needs. */
  private int installBundle( Installation inst, Report r, Args a ) throws IOException, Refused {
    Path tmp = Files.createTempDirectory( "helix-bundle-" );
    try {
      Path wanted = Bundles.unpack( Path.of( a.bundle ), tmp.toRealPath() );
      WantedPlan plan;
      // a bundle's plugins.yaml is offline (Bundles.unpack), so nothing was downloaded to keep
      try ( Planned p = planFor( inst, r, wanted ) ) {
        plan = p.plan();
      }
      List<WantedPlan.Step> todo = plan.changes().stream().filter( st -> st.kind() != WantedPlan.Kind.REMOVE )
        .toList();
      if ( plan.changes().size() != todo.size() ) {
        r.warning( "install --bundle only installs and upgrades; remove-others applies through the server's own "
          + "plugins.yaml" );
      }
      if ( todo.isEmpty() ) {
        r.line( plan.problems().isEmpty() ? "Everything in the bundle is in place." : "Nothing can be staged." );
        return plan.problems().isEmpty() ? NOTHING_TO_DO : REQUIREMENT;
      }
      StringBuilder q = new StringBuilder();
      todo.forEach( st -> q.append( q.length() == 0 ? "" : ", " ).append( st.kind().json() ).append( ' ' )
        .append( st.id() ).append( ' ' ).append( st.to() ) );
      confirm( a, q + " at the next start?" );
      ArrayNode staged = r.json.putArray( "staged" );
      int worst = plan.problems().isEmpty() ? RESTART_NEEDED : REQUIREMENT;
      for ( WantedPlan.Step st : todo ) {
        try ( PluginPackage pkg = checked( inst, r, st.pkg().toString() ) ) {
          Stager.Staged s = new Places( inst, clock ).stage( pkg, r.verified, st.kind() == WantedPlan.Kind.INSTALL
            ? Action.INSTALL : Action.UPGRADE, who(), "bundle:" + Path.of( a.bundle ).toAbsolutePath().normalize() );
          staged.addObject().put( "id", s.id() ).put( "version", s.version() ).put( "action", st.kind().json() );
          r.line( "Staged: " + st.kind().json() + " " + s.id() + " " + s.version() + "." );
        } catch ( PackageRefusedException e ) {
          // the others still go ahead; the exit code says the worst
          for ( Refusal x : e.refusals() ) {
            r.refusal( x );
            worst = Math.max( worst, x.reason().exitCode() );
          }
        }
      }
      if ( staged.size() > 0 ) {
        r.line( "They apply at the next start (or with apply while nothing runs)." );
      }
      return staged.size() == 0 && worst == RESTART_NEEDED ? NOTHING_TO_DO : worst;
    } finally {
      try ( Stream<Path> s = Files.walk( tmp ) ) {
        s.sorted( java.util.Comparator.reverseOrder() ).forEach( p -> p.toFile().delete() );
      }
    }
  }

  private int pendingInto( Places places, Report r ) throws IOException {
    ArrayNode pending = r.json.putArray( "pending" );
    List<Stager.Change> changes = places.pending();
    for ( Stager.Change c : changes ) {
      ObjectNode p = pending.addObject();
      p.put( "id", c.id() );
      p.put( "action", c.action().json() );
      p.put( "version", c.version() );
      p.put( "stagedBy", c.stagedBy() );
      p.put( "stagedAt", c.stagedAt() );
      r.line( "waiting: " + c.action().json() + " " + c.id() + ( c.version() == null ? "" : " " + c.version() )
        + " (by " + c.stagedBy() + ", " + c.stagedAt() + ")" );
    }
    return changes.size();
  }

  /** Opens, verifies and resolves a package; the caller closes it. */
  private PluginPackage checked( Installation inst, Report r, String file ) throws IOException,
    PackageRefusedException {
    Path f = Path.of( file );
    if ( !Files.isRegularFile( f ) ) {
      throw new IOException( file + " is not a file" );
    }
    List<String> warnings = new ArrayList<>();
    // the same checks as every install, on the server and at Kettle's start-up (CWDI-362)
    PackageCheck.Checked c = PackageCheck.check( f, f.getFileName().toString(), inst.trustedKeys(),
      inst.allowUnsigned(), p -> inst.target( others( inst, p.manifest().id() ), warnings ) );
    PluginPackage pkg = c.pkg();
    Manifest m = pkg.manifest();
    r.json.put( "id", m.id() );
    r.json.put( "version", m.version().toString() );
    r.json.put( "sha256", pkg.sha256() );
    r.json.put( "signedBy", c.verified().keyId().orElse( null ) );
    if ( !c.verified().signed() ) {
      r.warning( "The package is not signed; it is accepted only because allow-unsigned is set in "
        + Installation.SETTINGS + "." );
    }
    warnings.addAll( c.warnings() );
    warnings.forEach( r::warning );
    r.verified = c.verified();
    return pkg;
  }

  /** The installed plugins other than {@code id}, which a package's requirements are checked against. */
  private List<Manifest> others( Installation inst, String id ) throws IOException {
    List<Manifest> others = new ArrayList<>();
    for ( Manifest o : new Places( inst, clock ).installed() ) {
      if ( !o.id().equals( id ) ) {
        others.add( o );
      }
    }
    return others;
  }

  private int verify( Installation inst, Report r, String file ) throws IOException, PackageRefusedException {
    try ( PluginPackage pkg = checked( inst, r, file ) ) {
      List<Layout> where = new Places( inst, clock ).placesFor( pkg );
      if ( where.isEmpty() ) {
        StringBuilder parts = new StringBuilder();
        inst.places().forEach( l -> parts.append( parts.length() == 0 ? "" : " or " ).append( l.kind().part() )
          .append( '/' ) );
        throw new PackageRefusedException( Refusal.Reason.BAD_MANIFEST, pkg.manifest().name()
          + " has no " + parts + " part, so it can't be installed here" );
      }
      ArrayNode parts = r.json.putArray( "parts" );
      where.forEach( l -> parts.add( l.kind().part() ) );
      r.line( pkg.manifest().id() + " " + pkg.manifest().version() + " can be installed here"
        + r.verified.keyId().map( k -> " (signed by " + k + ")" ).orElse( " (unsigned)" ) );
      return DONE;
    }
  }

  /** {@code install}/{@code upgrade} of a package file, or of {@code <id>[@<version>]} from the portal's catalog. */
  private int stageOrFromPortal( Installation inst, Report r, Args a, Action action ) throws IOException,
    PackageRefusedException, Refused {
    Optional<String[]> word = a.file == null && a.words.size() > 1 ? Catalogs.catalogWord( a.words.get( 1 ) )
      : Optional.empty();
    if ( word.isEmpty() ) {
      return stage( inst, r, a, action, null );
    }
    Path dir = Files.createTempDirectory( "helix-plugins-" );
    try {
      List<String> warnings = new ArrayList<>();
      String id = word.get()[ 0 ];
      Catalogs.Downloaded d = new Catalogs( inst, clock, portals ).download( a, r, word.get(),
        inst.target( others( inst, id ), warnings ), dir );
      a.file = d.file().toString();
      return stage( inst, r, a, action, d.source() );
    } finally {
      try ( var files = Files.list( dir ) ) {
        for ( Path p : files.toList() ) {
          Files.deleteIfExists( p );
        }
      }
      Files.deleteIfExists( dir );
    }
  }

  private int stage( Installation inst, Report r, Args a, Action action, String source ) throws IOException,
    PackageRefusedException, Refused {
    try ( PluginPackage pkg = checked( inst, r, file( a ) ) ) {
      Manifest m = pkg.manifest();
      Places places = new Places( inst, clock );
      Optional<Manifest> current = places.installed( m.id() );
      if ( action == Action.UPGRADE && m.takesPartInSignIn() ) {
        throw signInRule( m.id(), "upgraded" );
      }
      String change = current.map( c -> c.version() + " -> " + m.version() ).orElse( "new, " + m.version() );
      confirm( a, action.json() + " " + m.id() + " (" + change + ") at the next start?" );
      Stager.Staged s = places.stage( pkg, r.verified, action, who(), source != null ? source : "file:"
        + Path.of( file( a ) ).toAbsolutePath().normalize() );
      r.json.put( "staged", action.json() );
      r.line( "Staged: " + action.json() + " " + s.id() + " " + s.version() + ". It applies at the next start"
        + " (or with apply while nothing runs)." );
      return RESTART_NEEDED;
    }
  }

  private int remove( Installation inst, Report r, Args a ) throws IOException, PackageRefusedException, Refused {
    String id = id( a );
    Optional<Manifest> m = new Places( inst, clock ).installed( id );
    if ( m.isPresent() && m.get().takesPartInSignIn() ) {
      throw signInRule( id, "removed" );
    }
    if ( a.removeData ) {
      List<String> data = new ArrayList<>();
      m.ifPresent( x -> x.data().forEach( d -> data.add( d.root() + ":" + d.path() ) ) );
      r.line( "Remove data too: " + ( data.isEmpty() ? "(no data folders named)" : String.join( ", ", data ) ) );
      confirmTyped( a, id, "Type the plugin id (" + id + ") to remove it with its data:" );
    } else {
      confirm( a, "remove " + id + " at the next start? Its data folders are kept." );
    }
    new Places( inst, clock ).stageRemove( id, a.removeData, who() );
    r.json.put( "staged", "remove" );
    r.line( "Staged: remove " + id + ( a.removeData ? " with its data" : "" ) + ". It applies at the next start." );
    return RESTART_NEEDED;
  }

  private int rollback( Installation inst, Report r, Args a ) throws IOException, PackageRefusedException, Refused {
    String id = id( a );
    Optional<Manifest> m = new Places( inst, clock ).installed( id );
    if ( m.isPresent() && m.get().takesPartInSignIn() ) {
      throw signInRule( id, "rolled back" );
    }
    confirm( a, "put the kept previous version of " + id + " back at the next start?" );
    Stager.Staged s = new Places( inst, clock ).stageRollback( id, who() );
    r.json.put( "staged", "rollback" );
    r.line( "Staged: roll back " + id + ( s.version() == null ? "" : " to " + s.version() )
      + ". It applies at the next start." );
    return RESTART_NEEDED;
  }

  private int cancel( Installation inst, Report r, String id ) throws IOException {
    if ( new Places( inst, clock ).cancel( id, who() ) ) {
      r.line( "Cancelled the waiting change of " + id + "." );
      return DONE;
    }
    r.line( "No change of " + id + " is waiting." );
    return NOTHING_TO_DO;
  }

  /**
   * {@code pdi-plugins apply plugins.yaml} (CWDI-362): stages what it takes to match the file, with the checks of any
   * install, and applies it now. For the start-up script of a PDI or Carte machine, before Kettle starts.
   */
  private int applyWanted( Installation inst, Report r, Path file ) throws IOException, Refused {
    if ( !inst.isPdi() ) {
      throw new IllegalArgumentException( "apply <plugins.yaml> is for PDI and Carte machines; a Helix server applies "
        + "its own plugins.yaml at every start (or check it with plan <plugins.yaml>)" );
    }
    WantedState wanted;
    try {
      wanted = WantedState.read( file );
    } catch ( WantedState.Invalid e ) {
      throw new Refused( ERROR, e.getMessage() );
    }
    Optional<String> running = processes.runningFrom( inst.home );
    if ( running.isPresent() ) {
      throw new Refused( SAFETY, "A process runs from " + inst.home + " (" + running.get() + "). Stop it first: "
        + "Kettle applies " + file.getFileName() + " at its next start anyway." );
    }
    if ( inst.kettleLine().isEmpty() ) {
      r.warning( "The Kettle line of " + inst.home + " could not be found (no lib/kettle-core jar); give --kettle-line" );
    }
    r.json.put( "file", file.toAbsolutePath().normalize().toString() );
    ArrayNode steps = r.json.putArray( "steps" );
    boolean problems = false;
    for ( WantedApply.Result x : WantedApply.stage( inst.layout, wanted, inst.kettleLine().orElse( null ), clock ) ) {
      ObjectNode o = steps.addObject();
      o.put( "kind", x.kind().json() );
      o.put( "id", x.id() );
      o.put( "from", x.from() );
      o.put( "to", x.to() );
      o.put( "message", x.message() );
      o.put( "sha256", x.sha256() );
      o.put( "signedBy", x.signedBy() );
      if ( x.kind() == WantedPlan.Kind.PROBLEM ) {
        problems = true;
        r.error( x.id() + ": " + x.message() );
      } else if ( x.kind() != WantedPlan.Kind.KEEP ) {
        r.line( "staged: " + x.kind().json() + " " + x.id() + ( x.to() == null ? "" : " " + x.to() ) );
      }
    }
    int applied = apply( inst, r );
    return problems ? REQUIREMENT : applied;
  }

  private int apply( Installation inst, Report r ) throws IOException, Refused {
    List<Applier> appliers = new ArrayList<>();
    for ( Layout l : inst.places() ) {
      Applier x = new Applier( l, clock );
      if ( x.hasWork() ) {
        appliers.add( x );
      }
    }
    if ( appliers.isEmpty() ) {
      r.line( "Nothing waiting for the next start." );
      return NOTHING_TO_DO;
    }
    Optional<String> running = processes.runningFrom( inst.home );
    if ( running.isPresent() ) {
      throw new Refused( SAFETY, "A process runs from " + inst.home + " (" + running.get() + "). Stop it first: "
        + "its waiting changes apply at its next start anyway." );
    }
    ArrayNode results = r.json.putArray( "results" );
    boolean failed = false;
    List<Applier.Result> all = new ArrayList<>();
    for ( Applier applier : appliers ) {
      all.addAll( applier.applyAll() );
    }
    for ( Applier.Result x : all ) {
      ObjectNode o = results.addObject();
      o.put( "id", x.id() );
      o.put( "action", x.action() == null ? null : x.action().json() );
      o.put( "outcome", x.outcome().name().toLowerCase() );
      o.put( "version", x.version() );
      o.put( "message", x.message() );
      r.line( x.outcome().name().toLowerCase() + ": " + ( x.action() == null ? "?" : x.action().json() ) + " "
        + x.id() + ( x.version() == null ? "" : " " + x.version() ) + ( x.message() == null ? "" : " - "
        + x.message() ) );
      failed |= x.outcome() == Applier.Outcome.FAILED;
    }
    return failed ? ERROR : DONE;
  }

  private static Refused signInRule( String id, String what ) {
    return new Refused( SAFETY, id + " takes part in signing in, so it is " + what + " only from the Plugins page "
      + "of a running server, after a local administrator sign-in without it is shown to work (CWBA-562)." );
  }

  private void confirm( Args a, String question ) throws Refused, IOException {
    if ( a.yes ) {
      return;
    }
    if ( !terminal || a.json ) {
      throw new Refused( ERROR, "No terminal to ask: " + question + " Add --yes to go ahead." );
    }
    out.print( question + " [y/N] " );
    out.flush();
    String answer = in.readLine();
    if ( answer == null || !( answer.trim().equalsIgnoreCase( "y" ) || answer.trim().equalsIgnoreCase( "yes" ) ) ) {
      throw new Refused( ERROR, "Not confirmed; nothing was changed." );
    }
  }

  private void confirmTyped( Args a, String expected, String question ) throws Refused, IOException {
    if ( a.yes ) {
      return;
    }
    if ( !terminal || a.json ) {
      throw new Refused( ERROR, "No terminal to ask: " + question + " Add --yes to go ahead." );
    }
    out.print( question + " " );
    out.flush();
    String answer = in.readLine();
    if ( answer == null || !answer.trim().equals( expected ) ) {
      throw new Refused( ERROR, "Not confirmed; nothing was changed." );
    }
  }

  /**
   * A Java process whose command line names {@code home}: a server's Tomcat (catalina.base), Spoon, Pan, Kitchen or
   * Carte started from data-integration. This command and the processes that started it (helix-plugins.sh or .bat,
   * the shell) are not counted: their command lines name {@code home} too. Processes of other users may not show their
   * command line, so this is a guard against mistakes, not a guarantee.
   */
  static Optional<String> runningFrom( Path home ) {
    return runningFrom( home, ProcessHandle.allProcesses(), selfAndAncestors( ProcessHandle.current() ) );
  }

  /** As {@link #runningFrom(Path)}, over the given processes, leaving out those in {@code skip}. */
  static Optional<String> runningFrom( Path home, Stream<ProcessHandle> processes, Set<Long> skip ) {
    String h = home.toAbsolutePath().normalize().toString();
    Predicate<ProcessHandle> names = p -> !skip.contains( p.pid() ) && isJava( p.info() )
      && p.info().commandLine().map( c -> c.contains( h ) ).orElse( false );
    return processes.filter( names ).findFirst()
      .map( p -> "process " + p.pid() + p.info().command().map( c -> ", " + fileName( c ) ).orElse( "" ) );
  }

  /** The last part of a program's path, with / or \\ between folders (whatever system this runs on). */
  static String fileName( String command ) {
    return command.substring( Math.max( command.lastIndexOf( '/' ), command.lastIndexOf( '\\' ) ) + 1 );
  }

  /** The pids of a process and of the processes that started it, up to the first one (at most 64 levels). */
  static Set<Long> selfAndAncestors( ProcessHandle self ) {
    Set<Long> pids = new HashSet<>();
    Optional<ProcessHandle> p = Optional.of( self );
    for ( int i = 0; i < 64 && p.isPresent() && pids.add( p.get().pid() ); i++ ) {
      p = p.get().parent();
    }
    return pids;
  }

  /** Whether a process runs a Java launcher (java, java.exe or javaw.exe). */
  static boolean isJava( ProcessHandle.Info info ) {
    return info.command().map( c -> {
      String n = fileName( c ).toLowerCase( java.util.Locale.ROOT );
      return n.equals( "java" ) || n.equals( "java.exe" ) || n.equals( "javaw.exe" );
    } ).orElse( false );
  }

  // ---- output ----

  /** What a command reports: text lines, or one JSON object with --json. */
  static final class Report {
    final boolean asJson;
    final ObjectNode json = JSON.createObjectNode();
    final List<String> lines = new ArrayList<>();
    final List<String> problems = new ArrayList<>();
    SignatureVerifier.Verified verified;

    Report( boolean asJson ) {
      this.asJson = asJson;
      json.put( "tool", "helix-plugins " + HelixPluginCore.version() );
    }

    void line( String s ) {
      lines.add( s );
    }

    void warning( String s ) {
      json.withArray( "warnings" ).add( s );
      lines.add( "warning: " + s );
    }

    void refusal( Refusal x ) {
      ObjectNode o = json.withArray( "refusals" ).addObject();
      o.put( "reason", x.reason().name() );
      o.put( "message", x.message() );
      problems.add( "refused: " + x.message() );
    }

    void error( String s ) {
      json.put( "error", s );
      problems.add( "error: " + s );
    }

    void print( PrintStream out, PrintStream err ) {
      if ( asJson ) {
        try {
          out.println( JSON.writerWithDefaultPrettyPrinter().writeValueAsString( json ) );
        } catch ( IOException e ) {
          err.println( e.getMessage() );
        }
        return;
      }
      lines.forEach( out::println );
      problems.forEach( err::println );
    }
  }
}
