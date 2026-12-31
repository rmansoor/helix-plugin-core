/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorReader;

/**
 * The connectors installed on a server, each in its own class loader (CWBA-618).
 *
 * <p>{@link #load} reads every installed plugin's {@code connectors/<id>/connector.json} (after the Plugin Manager has
 * applied staged changes), makes a {@link ConnectorClassLoader} over the connector's {@code lib/*.jar}, and, for a JDBC
 * connector, registers a {@link DriverShim} with {@link DriverManager}. The real driver loads on first use. A connector
 * that can't be used (a bad descriptor, a missing jar, the same id in two plugins) is left out and listed in
 * {@link #problems()}; the others load. Callers ask for a connector by id ({@link #connector}) or by URL
 * ({@link #forUrl}) and never need {@code Class.forName} or a driver jar in WEB-INF/lib.
 *
 * <p>{@link #add} loads the connectors of a plugin installed while the server runs (CWBA-633): a connector id the
 * registry already has is refused, so a loaded connector is never replaced while pools may use it.
 *
 * <p>{@link #close()} unloads everything: the shims leave DriverManager, drivers that registered themselves are
 * deregistered from inside their own loader, and the loaders are closed, so nothing keeps them in memory.
 *
 * <p>The registry never sees connection settings or secrets; it only passes them from the caller to the driver.
 */
public final class ConnectorRegistry implements AutoCloseable {

  /** Packages a connector shares with the server: the connector SPI (CWBA-626). */
  public static final List<String> SHARED_PACKAGES = List.of( "org.pentaho.helix.connector.spi." );

  /**
   * Class loaders of drivers with native code ({@code driver.nativeCode}), kept for the JVM's life: such a driver's
   * native library holds its classes, so the loader could never be unloaded, and a new one each time the connector
   * loads would leave one more copy behind. Keyed by connector id, the jars' SHA-256 and the host loader; a new
   * version of the jars gets a new loader, and the old one stays until the JVM stops.
   */
  private static final Map<String, ConnectorClassLoader> NATIVE = new ConcurrentHashMap<>();

  /**
   * @param host                      the loader shared packages come from (the server's)
   * @param sharedPackages            package prefixes shared with connectors, each ending with a dot
   * @param registerWithDriverManager whether JDBC connectors' shims are registered with {@link DriverManager}, so that
   *                                  code which only knows a URL (Kettle, Mondrian) reaches them
   */
  public record Options( ClassLoader host, List<String> sharedPackages, boolean registerWithDriverManager ) {
    public static Options defaults() {
      return new Options( ConnectorRegistry.class.getClassLoader(), SHARED_PACKAGES, true );
    }
  }

  /** Why a connector was left out. {@code where} is its folder. */
  public record Problem( String connectorId, Path where, String message ) { }

  /**
   * A connector whose customer-supplied driver is missing or not accepted (CWBA-623): not loaded, but listed so an
   * administrator can see what to supply. {@code drivers} is its folder under {@code system/connector-drivers}.
   */
  public record Waiting( ConnectorDescriptor descriptor, String pluginId, Path folder, Path drivers,
                         CustomerDrivers.Found found ) { }

  /** One loaded connector. */
  public static final class Connector {
    private final ConnectorDescriptor descriptor;
    private final String pluginId;
    private final Path folder;
    private final ConnectorClassLoader loader;
    private final DriverShim shim;

    Connector( ConnectorDescriptor descriptor, String pluginId, Path folder, ConnectorClassLoader loader,
               DriverShim shim ) {
      this.descriptor = descriptor;
      this.pluginId = pluginId;
      this.folder = folder;
      this.loader = loader;
      this.shim = shim;
    }

    public String id() {
      return descriptor.id();
    }

    public ConnectorDescriptor descriptor() {
      return descriptor;
    }

    /** The plugin that carries it. */
    public String pluginId() {
      return pluginId;
    }

    public Path folder() {
      return folder;
    }

    /** The connector's own class loader (native connectors load their SPI implementation from it). */
    public ClassLoader classLoader() {
      return loader;
    }

    /** The JDBC driver, as a shim that accepts only this connector's URLs; empty for a native connector. */
    public Optional<Driver> driver() {
      return Optional.ofNullable( shim );
    }

    /**
     * CWBA-1370: the files folder of a connection with these settings, when the connector lists the {@code files}
     * capability and its driver says where it is; empty otherwise (no upload for that connection).
     */
    public Optional<java.nio.file.Path> filesFolder( java.util.Map<String, String> settings ) throws SQLException {
      if ( shim == null || !descriptor.can( ConnectorDescriptor.Capability.FILES ) ) {
        return Optional.empty();
      }
      return shim.filesFolder( settings );
    }

    /**
     * CWBA-1371: the data folder its connections use now, when the connector lists the {@code data-folder} capability
     * and its driver says; empty otherwise.
     */
    public Optional<org.pentaho.helix.connector.spi.DataFolder.InUse> dataFolder() throws SQLException {
      if ( shim == null || !descriptor.can( ConnectorDescriptor.Capability.DATA_FOLDER ) ) {
        return Optional.empty();
      }
      return shim.dataFolder();
    }

    private volatile org.pentaho.helix.connector.spi.SourceConnector source;

    /**
     * A native connector's implementation (CWBA-626): its {@code native.factoryClass}, made once in the connector's own
     * class loader; empty for a JDBC connector.
     *
     * @throws org.pentaho.helix.connector.spi.ConnectorException when the class can't be made or isn't a
     *                                                             {@code SourceConnector}
     */
    public Optional<org.pentaho.helix.connector.spi.SourceConnector> source() {
      if ( descriptor.kind() != ConnectorDescriptor.Kind.NATIVE ) {
        return Optional.empty();
      }
      org.pentaho.helix.connector.spi.SourceConnector s = source;
      if ( s == null ) {
        synchronized ( this ) {
          s = source;
          if ( s == null ) {
            s = newSource( loader, descriptor.nativeImpl().factoryClass(), id() );
            source = s;
          }
        }
      }
      return Optional.of( s );
    }

    /**
     * Opens a JDBC connection with this connector's driver. The URL must start with one of the connector's prefixes:
     * a connection can't be pointed at another driver through its URL.
     */
    public Connection connect( String url, Properties info ) throws SQLException {
      if ( shim == null ) {
        throw new SQLException( "The connector " + id() + " is not a JDBC connector" );
      }
      if ( !shim.handles( url ) ) {
        throw new SQLException( "The connector " + id() + " only accepts URLs that start with "
          + String.join( " or ", descriptor.jdbc().urlPrefixes() ), "08001" );
      }
      return shim.connect( url, info );
    }

    @Override
    public String toString() {
      return "Connector[" + id() + " from " + pluginId + "]";
    }
  }

  private final Map<String, Connector> connectors;
  private final List<Problem> problems;
  private final List<Waiting> waiting;
  private final boolean registered;
  private final Options options;
  private final Path driversFolder;
  private volatile List<DriverStore.Change> driverChanges = List.of();
  private volatile boolean closed;

  private ConnectorRegistry( Read read, Path driversFolder, Options options ) {
    // CWBA-791: connectors send tokens and keys over HTTP clients whose loggers write headers below INFO
    org.pentaho.helix.connector.spi.HttpHeaderLogs.hold();
    this.connectors = Collections.synchronizedMap( new LinkedHashMap<>( read.loaded() ) );
    this.problems = new CopyOnWriteArrayList<>( read.problems() );
    this.waiting = new CopyOnWriteArrayList<>( read.waiting() );
    this.registered = options.registerWithDriverManager();
    this.options = options;
    this.driversFolder = driversFolder;
  }

  /** What {@link #add} loaded, and what it left out. */
  public record Added( List<Connector> loaded, List<Problem> problems, List<Waiting> waiting ) { }

  /** What reading some plugin folders gave. */
  private record Read( Map<String, Connector> loaded, List<Problem> problems, List<Waiting> waiting ) { }

  /**
   * Loads the connectors of every plugin folder in {@code systemFolder} ({@code pentaho-solutions/system}). Folders
   * whose name starts with a dot (the Plugin Manager's own) are skipped.
   */
  public static ConnectorRegistry load( Path systemFolder, Options options ) throws IOException {
    List<Path> plugins = new ArrayList<>();
    if ( Files.isDirectory( systemFolder ) ) {
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( systemFolder ) ) {
        for ( Path p : s ) {
          if ( !p.getFileName().toString().startsWith( "." )
            && Files.isDirectory( p.resolve( ConnectorDescriptor.FOLDER ), LinkOption.NOFOLLOW_LINKS ) ) {
            plugins.add( p );
          }
        }
      }
    }
    Collections.sort( plugins );
    Path drivers = systemFolder.resolve( CustomerDrivers.FOLDER );
    List<DriverStore.Change> changes = new ArrayList<>();
    if ( Files.isDirectory( drivers, LinkOption.NOFOLLOW_LINKS ) ) {
      // staged driver replacements take effect, and hand-placed jars are checked and recorded (CWBA-772)
      DriverStore store = new DriverStore( drivers, java.time.Clock.systemUTC() );
      for ( ConnectorDescriptor d : DriverStore.customerConnectors( systemFolder ) ) {
        try {
          changes.addAll( store.startUp( d ) );
        } catch ( IOException | IllegalArgumentException e ) {
          changes.add( new DriverStore.Change( d.id(), "-", null, null, "not applied", "reason=\"" + e.getMessage()
            + "\"" ) );
        }
      }
    }
    ConnectorRegistry r = loadPlugins( plugins, drivers, options );
    r.driverChanges = List.copyOf( changes );
    return r;
  }

  /**
   * System properties that let a driver's class loader be unloaded, set unless the administrator set them. MySQL
   * Connector/J's abandoned-connection cleanup keeps an executor whose JDK cleaner holds the driver's loader for good
   * (Oracle recommends turning it off in application servers); connections are closed by the pools and connectors.
   */
  static final Map<String, String> DRIVER_SYSTEM_PROPERTIES = Map.of(
    "com.mysql.cj.disableAbandonedConnectionCleanup", "true" );

  static void driverSystemProperties() {
    try {
      DRIVER_SYSTEM_PROPERTIES.forEach( ( k, v ) -> System.getProperties().putIfAbsent( k, v ) );
    } catch ( SecurityException ignored ) {
      // the server's policy refuses it: such a driver then stays in memory after unloading
    }
  }

  /**
   * What happened to customer-installed drivers while the connectors loaded: replacements applied, hand-placed jars
   * recorded or refused. The server writes them to its audit log.
   */
  public List<DriverStore.Change> driverChanges() {
    return driverChanges;
  }

  /**
   * Loads the connectors of the given plugin folders (each a {@code system/<plugin-id>/}). Connectors whose driver the
   * customer supplies wait: see {@link #loadPlugins(List, Path, Options)}.
   */
  public static ConnectorRegistry loadPlugins( List<Path> pluginFolders, Options options ) throws IOException {
    return loadPlugins( pluginFolders, null, options );
  }

  /**
   * Loads the connectors of the given plugin folders; customer-supplied drivers come from {@code driversFolder}
   * ({@code system/connector-drivers}, one folder per connector id), checked by {@link CustomerDrivers}.
   */
  public static ConnectorRegistry loadPlugins( List<Path> pluginFolders, Path driversFolder, Options options )
    throws IOException {
    driverSystemProperties();
    return new ConnectorRegistry( read( pluginFolders, driversFolder, options, Map.of() ), driversFolder, options );
  }

  /**
   * Loads the connectors of plugins installed while the server runs (CWBA-633), with the options and drivers folder
   * this registry was loaded with. A connector whose id this registry already has, loaded or waiting for its driver,
   * is left out and listed in the answer's problems: a restart applies it. The others are added; nothing already
   * loaded changes.
   *
   * @throws IllegalStateException when the registry is closed
   */
  public synchronized Added add( List<Path> pluginFolders ) throws IOException {
    if ( closed ) {
      throw new IllegalStateException( "the connector registry is closed" );
    }
    Map<String, String> taken = new TreeMap<>();
    for ( Connector c : connectors() ) {
      taken.put( c.id(), c.pluginId() );
    }
    for ( Waiting w : waiting ) {
      taken.putIfAbsent( w.descriptor().id(), w.pluginId() );
    }
    Read r = read( pluginFolders, driversFolder, options, taken );
    connectors.putAll( r.loaded() );
    problems.addAll( r.problems() );
    waiting.addAll( r.waiting() );
    return new Added( List.copyOf( r.loaded().values() ), r.problems(), r.waiting() );
  }

  /**
   * Loads connector {@code id}, which waits for its customer-supplied driver, once its driver files are in the drivers
   * folder (a worker fetched them from its server, CWBA-772). Nothing already loaded changes. Empty when the connector
   * isn't waiting or its driver is still not complete; the connector then keeps waiting.
   *
   * @throws IllegalStateException when the registry is closed
   */
  public synchronized Optional<Connector> loadWaiting( String id ) throws IOException {
    if ( closed ) {
      throw new IllegalStateException( "the connector registry is closed" );
    }
    Waiting w = waiting.stream().filter( x -> x.descriptor().id().equals( id ) ).findFirst().orElse( null );
    if ( w == null || connectors.containsKey( id ) ) {
      return Optional.empty();
    }
    Path plugin = w.folder().getParent().getParent();
    Map<String, String> taken = new TreeMap<>();
    for ( Connector c : connectors() ) {
      taken.put( c.id(), c.pluginId() );
    }
    for ( Waiting x : waiting ) {
      if ( !x.descriptor().id().equals( id ) ) {
        taken.putIfAbsent( x.descriptor().id(), x.pluginId() );
      }
    }
    Read r = read( List.of( plugin ), driversFolder, options, taken );
    Connector c = r.loaded().get( id );
    if ( c == null ) {
      return Optional.empty(); // the plugin's other connectors are all taken, so only this one can load
    }
    connectors.put( id, c );
    waiting.removeIf( x -> x.descriptor().id().equals( id ) );
    problems.removeIf( p -> p.connectorId().equals( id ) );
    return Optional.of( c );
  }

  /** Reads the plugin folders; a connector id in {@code taken} (id to plugin) is left out. */
  private static Read read( List<Path> pluginFolders, Path driversFolder, Options options, Map<String, String> taken )
    throws IOException {
    List<Problem> problems = new ArrayList<>();
    List<Waiting> waiting = new ArrayList<>();
    // read every descriptor first, so an id found twice can be refused in both places
    Map<String, List<Found>> byId = new TreeMap<>();
    for ( Path plugin : pluginFolders ) {
      Path dir = plugin.resolve( ConnectorDescriptor.FOLDER );
      if ( !Files.isDirectory( dir, LinkOption.NOFOLLOW_LINKS ) ) {
        continue;
      }
      List<Path> folders = new ArrayList<>();
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( dir ) ) {
        s.forEach( folders::add );
      }
      Collections.sort( folders );
      for ( Path folder : folders ) {
        String name = folder.getFileName().toString();
        if ( !Files.isDirectory( folder, LinkOption.NOFOLLOW_LINKS ) ) {
          continue;
        }
        Path file = folder.resolve( ConnectorDescriptor.FILE );
        if ( !Files.isRegularFile( file, LinkOption.NOFOLLOW_LINKS ) ) {
          problems.add( new Problem( name, folder, "no " + ConnectorDescriptor.FILE ) );
          continue;
        }
        ConnectorDescriptor d;
        try ( InputStream in = Files.newInputStream( file ) ) {
          d = ConnectorReader.read( in, plugin.getFileName() + "/" + ConnectorDescriptor.FOLDER + "/" + name + "/"
            + ConnectorDescriptor.FILE );
        } catch ( PackageRefusedException e ) {
          problems.add( new Problem( name, folder, e.getMessage() ) );
          continue;
        }
        if ( !d.id().equals( name ) ) {
          problems.add( new Problem( name, folder, "its connector.json has id " + d.id()
            + "; it must be the folder name" ) );
          continue;
        }
        byId.computeIfAbsent( d.id(), k -> new ArrayList<>() ).add(
          new Found( d, plugin.getFileName().toString(), folder ) );
      }
    }

    Map<String, Connector> loaded = new LinkedHashMap<>();
    for ( Map.Entry<String, List<Found>> e : byId.entrySet() ) {
      List<Found> found = e.getValue();
      if ( found.size() > 1 ) {
        String plugins = String.join( ", ", found.stream().map( Found::pluginId ).toList() );
        for ( Found f : found ) {
          problems.add( new Problem( e.getKey(), f.folder(), "the connector " + e.getKey()
            + " is in more than one plugin (" + plugins + "); none of them is used until only one is left" ) );
        }
        continue;
      }
      Found f = found.get( 0 );
      ConnectorDescriptor d = f.descriptor();
      if ( taken.containsKey( d.id() ) ) {
        problems.add( new Problem( d.id(), f.folder(), "the connector " + d.id() + " is already on this server (plugin "
          + taken.get( d.id() ) + "); a restart sorts out which one is used" ) );
        continue;
      }
      List<URL> jars = jars( f.folder().resolve( ConnectorDescriptor.LIB ) );
      if ( d.driver().source() == ConnectorDescriptor.Driver.Source.CUSTOMER ) {
        // the jars the customer supplied, each one checked against the accepted builds (CWBA-623)
        Path drivers = driversFolder == null ? null : CustomerDrivers.folder( driversFolder, d.id() );
        CustomerDrivers.Found supplied = CustomerDrivers.find( d, driversFolder );
        if ( !supplied.ready() ) {
          waiting.add( new Waiting( d, f.pluginId(), f.folder(), drivers, supplied ) );
          problems.add( new Problem( d.id(), f.folder(), supplied.reason() ) );
          continue;
        }
        jars = new ArrayList<>( jars );
        for ( Path p : supplied.jars() ) {
          jars.add( p.toUri().toURL() );
        }
      }
      if ( d.kind() == ConnectorDescriptor.Kind.JDBC && jars.isEmpty() ) {
        problems.add( new Problem( d.id(), f.folder(), "lib/ holds no jar with its driver" ) );
        continue;
      }
      ConnectorClassLoader loader;
      if ( d.driver().nativeCode() ) {
        String key;
        try {
          key = nativeKey( d.id(), jars, options );
        } catch ( IOException ex ) {
          problems.add( new Problem( d.id(), f.folder(), "its jars can't be read: " + ex.getMessage() ) );
          continue;
        }
        List<URL> urls = jars;
        loader = NATIVE.computeIfAbsent( key, k -> new ConnectorClassLoader( d.id(), urls.toArray( new URL[ 0 ] ),
          options.host(), options.sharedPackages() ) );
      } else {
        loader = new ConnectorClassLoader( d.id(), jars.toArray( new URL[ 0 ] ), options.host(),
          options.sharedPackages() );
      }
      DriverShim shim = null;
      if ( d.kind() == ConnectorDescriptor.Kind.JDBC ) {
        String driverClass = d.jdbc().driverClass();
        Integer connectSeconds = d.limits() == null ? null : d.limits().connectTimeoutSeconds();
        shim = new DriverShim( d.id(), d.jdbc().urlPrefixes(), loader, () -> newDriver( loader, driverClass ),
          d.jdbc().handshakeTimeoutProperty(), connectSeconds == null ? 30_000 : connectSeconds * 1000 );
        if ( options.registerWithDriverManager() ) {
          try {
            DriverManager.registerDriver( shim );
          } catch ( SQLException ex ) {
            problems.add( new Problem( d.id(), f.folder(), "can't be registered with DriverManager: "
              + ex.getMessage() ) );
            if ( !d.driver().nativeCode() ) {
              closeQuietly( loader );
            }
            continue;
          }
        }
      }
      loaded.put( d.id(), new Connector( d, f.pluginId(), f.folder(), loader, shim ) );
    }
    return new Read( loaded, List.copyOf( problems ), List.copyOf( waiting ) );
  }

  private static org.pentaho.helix.connector.spi.SourceConnector newSource( ClassLoader loader, String className,
                                                                         String id ) {
    Thread t = Thread.currentThread();
    ClassLoader before = t.getContextClassLoader();
    t.setContextClassLoader( loader );
    try {
      Class<?> c = Class.forName( className, true, loader );
      if ( !org.pentaho.helix.connector.spi.SourceConnector.class.isAssignableFrom( c ) ) {
        throw new org.pentaho.helix.connector.spi.ConnectorException(
          org.pentaho.helix.connector.spi.ConnectorException.Reason.CONFIG, "The connector " + id + "'s class "
          + className + " is not a SourceConnector" );
      }
      return (org.pentaho.helix.connector.spi.SourceConnector) c.getDeclaredConstructor().newInstance();
    } catch ( ReflectiveOperationException | LinkageError e ) {
      throw new org.pentaho.helix.connector.spi.ConnectorException(
        org.pentaho.helix.connector.spi.ConnectorException.Reason.CONFIG, "The connector " + id + " could not be"
        + " started: " + e.getClass().getSimpleName(), e );
    } finally {
      t.setContextClassLoader( before );
    }
  }

  private record Found( ConnectorDescriptor descriptor, String pluginId, Path folder ) { }

  private static List<URL> jars( Path lib ) throws IOException {
    List<Path> files = new ArrayList<>();
    if ( Files.isDirectory( lib, LinkOption.NOFOLLOW_LINKS ) ) {
      try ( DirectoryStream<Path> s = Files.newDirectoryStream( lib, "*.jar" ) ) {
        for ( Path p : s ) {
          if ( Files.isRegularFile( p, LinkOption.NOFOLLOW_LINKS ) ) {
            files.add( p );
          }
        }
      }
    }
    Collections.sort( files );
    List<URL> urls = new ArrayList<>();
    for ( Path p : files ) {
      try {
        urls.add( p.toUri().toURL() );
      } catch ( MalformedURLException e ) {
        throw new IOException( "can't use " + p, e );
      }
    }
    return urls;
  }

  private static Driver newDriver( ClassLoader loader, String driverClass ) {
    try {
      Class<?> c = Class.forName( driverClass, true, loader );
      if ( c.getClassLoader() != loader ) {
        throw new IllegalStateException( driverClass + " is not in the connector's jars" );
      }
      if ( !Driver.class.isAssignableFrom( c ) ) {
        throw new IllegalStateException( driverClass + " is not a java.sql.Driver" );
      }
      return (Driver) c.getDeclaredConstructor().newInstance();
    } catch ( ReflectiveOperationException | LinkageError e ) {
      throw new IllegalStateException( driverClass + " can't be loaded (" + e.getClass().getSimpleName() + ")", e );
    }
  }

  public List<Connector> connectors() {
    synchronized ( connectors ) {
      return List.copyOf( connectors.values() );
    }
  }

  public Optional<Connector> connector( String id ) {
    return Optional.ofNullable( connectors.get( id ) );
  }

  /** The JDBC connectors whose prefixes the URL starts with (several connectors may share a driver's prefix). */
  public List<Connector> forUrl( String url ) {
    return connectors().stream().filter( c -> c.shim != null && c.shim.handles( url ) ).toList();
  }

  /** The connectors that were left out, and why. */
  public List<Problem> problems() {
    return List.copyOf( problems );
  }

  /** The connectors waiting for a customer-supplied driver (CWBA-623), by id. */
  public List<Waiting> waiting() {
    return List.copyOf( waiting );
  }

  /** Unloads every connector: shims leave DriverManager, drivers are deregistered, bundles dropped, loaders closed. */
  @Override
  public void close() {
    List<Connector> all;
    synchronized ( this ) {
      if ( closed ) {
        return;
      }
      closed = true;
      all = connectors();
      connectors.clear();
    }
    for ( Connector c : all ) {
      unload( c );
    }
  }

  private void unload( Connector c ) {
    closeSource( c );
    if ( c.shim != null ) {
      if ( registered ) {
        try {
          DriverManager.deregisterDriver( c.shim );
        } catch ( SQLException | SecurityException ignored ) {
          // already gone
        }
      }
      boolean wasLoaded = c.shim.loaded();
      c.shim.close( !c.descriptor.driver().nativeCode() );
      if ( c.descriptor.driver().nativeCode() ) {
        return; // the loader is kept for the next load (NATIVE), with its drivers
      }
      if ( wasLoaded ) {
        try {
          Class<?> cleanup = Class.forName( DriverCleanup.class.getName(), true, c.loader );
          cleanup.getMethod( "deregisterAll" ).invoke( null );
        } catch ( ReflectiveOperationException | LinkageError ignored ) {
          // the loader may then stay in memory until the server stops
        }
      }
    }
    if ( !c.descriptor.driver().nativeCode() ) {
      closeQuietly( c.loader );
    }
  }

  /**
   * Closes a native connector's implementation when it is {@link AutoCloseable} (CWBA-649): a client library that keeps
   * a JVM-wide thread or pool, such as the MongoDB driver's buffer pool pruner, stops it there; otherwise it would keep
   * the connector's class loader in memory. Not when the connector has native code: its loader is kept for the next
   * load, and its library's JVM-wide state with it.
   */
  private static void closeSource( Connector c ) {
    org.pentaho.helix.connector.spi.SourceConnector s = c.source;
    c.source = null;
    if ( s instanceof AutoCloseable closeable && !c.descriptor.driver().nativeCode() ) {
      Thread t = Thread.currentThread();
      ClassLoader before = t.getContextClassLoader();
      t.setContextClassLoader( c.loader );
      try {
        closeable.close();
      } catch ( Exception | LinkageError ignored ) {
        // it may keep the loader in memory until the server stops
      } finally {
        t.setContextClassLoader( before );
      }
    }
  }

  /** The key of a native driver's loader: the connector, each jar's SHA-256, the host loader and shared packages. */
  private static String nativeKey( String id, List<URL> jars, Options options ) throws IOException {
    java.security.MessageDigest sha;
    try {
      sha = java.security.MessageDigest.getInstance( "SHA-256" );
    } catch ( java.security.NoSuchAlgorithmException e ) {
      throw new IOException( e );
    }
    List<String> sums = new ArrayList<>();
    for ( URL u : jars ) {
      try ( InputStream in = u.openStream() ) {
        sha.reset();
        byte[] buf = new byte[ 1 << 16 ];
        for ( int n; ( n = in.read( buf ) ) > 0; ) {
          sha.update( buf, 0, n );
        }
      }
      sums.add( java.util.HexFormat.of().formatHex( sha.digest() ) );
    }
    Collections.sort( sums );
    return id + "|" + String.join( ",", sums ) + "|" + System.identityHashCode( options.host() ) + "|"
      + options.sharedPackages();
  }

  private static void closeQuietly( ConnectorClassLoader loader ) {
    // The JDK's ResourceBundle cache keeps bundles a driver loaded (mssql-jdbc does) through soft references, which a
    // GC only clears when memory runs short: until then they would keep the connector's loader in memory.
    ResourceBundle.clearCache( loader );
    try {
      loader.close();
    } catch ( IOException ignored ) {
      // its jars stay open until the server stops
    }
  }
}
