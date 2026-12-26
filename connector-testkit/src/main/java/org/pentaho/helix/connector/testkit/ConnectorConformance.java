package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.Filter;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Kind;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.sign.TrustedKeys;

/**
 * The connector conformance kit (CWBA-629). A connector's repository has one test class that extends this one, names
 * its connector, says how to reach its test source and describes a fixture table there:
 *
 * <pre>
 * class PostgresConformanceTest extends ConnectorConformance {
 *   protected String connectorId() { return "postgresql"; }
 *   protected Endpoint endpoint() { return new Endpoint( "localhost", 5432 ); }
 *   protected Map&lt;String, String&gt; settings( Endpoint e ) {
 *     return Map.of( "host", e.host(), "port", "" + e.port(), "database", "kit", "user", "kit", "password", "..." );
 *   }
 *   protected Fixture fixture() { ... }
 * }
 * </pre>
 *
 * <p>The package under test is the built {@code .hpk}, given as the system property {@code helix.connector.hpk} (or by
 * overriding {@link #pluginPackage()}). The kit installs it the way a server does (unpacked into a plugins folder,
 * loaded by the {@link ConnectorRegistry} in the connector's own class loader) and checks design section 9, points 1 to
 * 8: the package, isolation, Test connection, browse and types, read, write, secrets and unload. Point 9 (a pooled data
 * source, Mondrian, reports and Kettle on the connector) needs the server and runs in the platform's own tests.
 *
 * <p>Checks that don't apply are skipped and say why: endpoint checks without {@link #endpoint()}, the JDBC timeout
 * check without {@code limits.connectTimeoutSeconds}, the signature check unless {@code helix.connector.trustedKeys}
 * names the trusted keys file (set it in the release workflow).
 */
@TestInstance( TestInstance.Lifecycle.PER_CLASS )
@TestMethodOrder( MethodOrderer.OrderAnnotation.class )
public abstract class ConnectorConformance {

  /** The system property naming the package under test. */
  /** The system property with the customer-installed driver jars for the test run (CWBA-772). */
  public static final String DRIVERS = "helix.connector.drivers";

  public static final String HPK = "helix.connector.hpk";
  /** The system property naming a trusted keys file; when set, the package must be signed by one of its keys. */
  public static final String TRUSTED_KEYS = "helix.connector.trustedKeys";

  private static final Pattern PLACEHOLDER = Pattern.compile( "\\{([^{}]*)\\}" );
  private static final Set<String> JDBC_FIELDS = Set.of( "host", "port", "database", "user", "password" );

  private SecretWatch watch;
  private Path work;
  private ConnectorRegistry registry;
  private ConnectorRegistry.Connector connector;
  private ConnectorDescriptor descriptor;
  private Fixture fixture;
  private final Set<String> secrets = new LinkedHashSet<>();
  private final List<Source> open = new ArrayList<>();

  // ---- what a connector's test says

  /** The id of the connector under test, as in its {@code connector.json}. */
  protected abstract String connectorId();

  /**
   * The settings of a connection to the test source at {@code endpoint} (null when {@link #endpoint()} is), by the
   * descriptor's property names. JDBC connectors use {@code host}, {@code port}, {@code database}, {@code user} and
   * {@code password} as the platform does. Secret values must be the real ones: the kit checks they never show.
   */
  protected abstract Map<String, String> settings( Endpoint endpoint );

  /** The table the kit reads, and the empty one it may write. */
  protected abstract Fixture fixture();

  /** Where the test source listens, or null for a source with no host (files, an in-memory database). */
  protected Endpoint endpoint() {
    return null;
  }

  /** The built package. */
  protected Path pluginPackage() {
    String p = System.getProperty( HPK );
    if ( p == null || p.isBlank() ) {
      throw new IllegalStateException( "Set the system property " + HPK + " to the built .hpk, or override "
        + "pluginPackage()" );
    }
    return Path.of( p );
  }

  /**
   * The setting the bad-password check changes: {@code password} for JDBC when the connector has it, else the first
   * secret property.
   */
  protected String passwordProperty() {
    if ( descriptor.kind() == Kind.JDBC ) {
      // a JDBC connector without a password (an in-process database, a file) has nothing to get wrong
      return descriptor.properties().stream().anyMatch( p -> p.name().equals( "password" ) ) ? "password" : null;
    }
    return descriptor.secretProperties().isEmpty() ? null : descriptor.secretProperties().get( 0 );
  }

  /**
   * The files a native connector with a {@code vfs-connection} property gets in its context (CWBA-652), such as a
   * {@link LocalFiles} over a test folder; null for none.
   */
  protected org.pentaho.helix.connector.spi.ConnectorFiles files() {
    return null;
  }

  /** The timeout native connectors get in their context, and the time a JDBC connection may take to fail. */
  protected Duration timeout() {
    return Duration.ofSeconds( 5 );
  }

  // ---- set-up

  @BeforeAll
  void install() throws Exception {
    watch = new SecretWatch();
    fixture = fixture();
    work = Files.createTempDirectory( "connector-testkit" );
    Path hpk = pluginPackage();
    assertTrue( Files.isRegularFile( hpk ), "no package at " + hpk );
    try ( PluginPackage pkg = PluginPackage.open( hpk ) ) {
      pkg.unpack( PluginPackage.SERVER, work.resolve( "system" ).resolve( pkg.manifest().id() ) );
    }
    supplyDrivers( work.resolve( "system" ) );
    load();
    Map<String, String> s = settings( endpoint() );
    for ( String name : secretNames() ) {
      if ( s.get( name ) != null ) {
        secrets.add( s.get( name ) );
      }
    }
  }

  /**
   * The driver jars to supply to connectors whose driver the customer installs (CWBA-772): by default the system
   * property {@value #DRIVERS}, a list of jar paths separated by the path separator. Never put such a jar in the
   * package or the repository; the test build fetches it (checksum pinned) for the test run only.
   */
  protected List<Path> customerDrivers() {
    String v = System.getProperty( DRIVERS );
    List<Path> out = new ArrayList<>();
    if ( v != null ) {
      for ( String p : v.split( java.io.File.pathSeparator ) ) {
        if ( !p.isBlank() ) {
          out.add( Path.of( p.trim() ) );
        }
      }
    }
    return out;
  }

  /** Puts the supplied driver jars where the server keeps them, for each customer-driver connector they fit. */
  private void supplyDrivers( Path system ) throws IOException {
    List<Path> jars = customerDrivers();
    if ( jars.isEmpty() ) {
      return;
    }
    Path root = system.resolve( org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.FOLDER );
    for ( ConnectorDescriptor d : org.pentaho.helix.plugins.connector.runtime.DriverStore.customerConnectors( system ) ) {
      for ( Path jar : jars ) {
        String name = jar.getFileName().toString();
        if ( org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.expected( d.driver(), name ) ) {
          Path dir = Files.createDirectories(
            org.pentaho.helix.plugins.connector.runtime.CustomerDrivers.folder( root, d.id() ) );
          Files.copy( jar, dir.resolve( name ), java.nio.file.StandardCopyOption.REPLACE_EXISTING );
        }
      }
    }
  }

  private void load() throws IOException {
    registry = ConnectorRegistry.load( work.resolve( "system" ), new ConnectorRegistry.Options(
      ConnectorConformance.class.getClassLoader(), ConnectorRegistry.SHARED_PACKAGES, false ) );
    connector = registry.connector( connectorId() ).orElseThrow( () -> new AssertionError( "the registry didn't "
      + "load " + connectorId() + ": " + registry.problems() + " waiting: " + registry.waiting() ) );
    descriptor = connector.descriptor();
  }

  @AfterAll
  void uninstall() throws IOException {
    closeSources();
    if ( registry != null ) {
      registry.close();
    }
    if ( watch != null ) {
      watch.close();
    }
    if ( work != null ) {
      try ( Stream<Path> files = Files.walk( work ) ) {
        files.sorted( Comparator.reverseOrder() ).forEach( p -> p.toFile().delete() );
      }
    }
  }

  private Set<String> secretNames() {
    Set<String> names = new LinkedHashSet<>( descriptor.secretProperties() );
    if ( descriptor.kind() == Kind.JDBC ) {
      names.add( "password" );
    }
    return names;
  }

  /** A connection with {@code settings}; closed after the class. */
  private Source source( Map<String, String> settings ) {
    Source s;
    if ( descriptor.kind() == Kind.JDBC ) {
      s = new JdbcSource( connector, url( settings ), properties( settings ) );
    } else {
      Map<String, String> plain = new LinkedHashMap<>();
      Map<String, String> secret = new LinkedHashMap<>();
      settings.forEach( ( k, v ) -> ( secretNames().contains( k ) ? secret : plain ).put( k, v ) );
      SourceConnector sc = connector.source().orElseThrow( () -> new AssertionError( "the native connector made no "
        + "source" ) );
      org.pentaho.helix.connector.spi.ConnectorFiles files = files();
      s = new NativeSource( sc, plain, secret, files == null ? ConnectorContext.of( timeout() )
        : ConnectorContext.of( timeout(), files ) );
    }
    open.add( s );
    return s;
  }

  private Source source() {
    return source( settings( endpoint() ) );
  }

  /** The URL as the platform builds it: the descriptor's template with each placeholder's value. */
  private String url( Map<String, String> settings ) {
    Matcher m = PLACEHOLDER.matcher( descriptor.jdbc().urlTemplate() );
    StringBuilder url = new StringBuilder();
    while ( m.find() ) {
      String v = settings.get( m.group( 1 ) );
      assertNotNull( v, "the settings have no value for " + m.group( 1 ) + ", which the URL template uses" );
      m.appendReplacement( url, Matcher.quoteReplacement( v ) );
    }
    m.appendTail( url );
    assertTrue( descriptor.jdbc().accepts( url.toString() ), "the URL template makes a URL none of urlPrefixes "
      + "accepts" );
    return url.toString();
  }

  /** The user, the password and every setting the URL doesn't use, as the platform passes them. */
  private Properties properties( Map<String, String> settings ) {
    Properties p = new Properties();
    Set<String> inUrl = new LinkedHashSet<>();
    Matcher m = PLACEHOLDER.matcher( descriptor.jdbc().urlTemplate() );
    while ( m.find() ) {
      inUrl.add( m.group( 1 ) );
    }
    settings.forEach( ( k, v ) -> {
      if ( v != null && !v.isEmpty() && ( k.equals( "user" ) || k.equals( "password" ) || !JDBC_FIELDS.contains( k )
        && !inUrl.contains( k ) ) ) {
        p.put( k, v );
      }
    } );
    return p;
  }

  private void closeSources() {
    for ( Source s : open ) {
      try {
        s.close();
      } catch ( RuntimeException e ) {
        watch.saw( e );
      }
    }
    open.clear();
  }

  /** Runs {@code call} and returns what it threw, failing when it didn't throw or took longer than {@code limit}. */
  private Throwable failsWithin( Duration limit, String what, Callable<?> call ) throws InterruptedException {
    AtomicReference<Throwable> thrown = new AtomicReference<>();
    Thread t = new Thread( () -> {
      try {
        call.call();
      } catch ( Throwable e ) {
        thrown.set( e );
      }
    }, "connector-testkit-" + what.replace( ' ', '-' ) );
    t.setDaemon( true );
    t.start();
    t.join( limit.toMillis() );
    if ( t.isAlive() ) {
      t.interrupt();
      fail( what + ": still waiting after " + limit.toSeconds() + " s; the connector must give up on its own" );
    }
    Throwable e = thrown.get();
    if ( e == null ) {
      fail( what + ": the connection worked, but it shouldn't have" );
    }
    watch.saw( e );
    assertTrue( e instanceof java.sql.SQLException || e instanceof ConnectorException, what + ": failed with "
      + e.getClass().getName() + " rather than an SQLException or a ConnectorException: " + e );
    String msg = e.getMessage();
    assertTrue( msg != null && !msg.isBlank(), what + ": the error has no message to show" );
    return e;
  }

  private void assumeReason( Throwable e, ConnectorException.Reason want, String what ) {
    if ( e instanceof ConnectorException ce ) {
      assertEquals( want, ce.reason(), what + ": " + ce.getMessage() );
    }
  }

  // ---- 1. the package

  @Test
  @Order( 1 )
  @DisplayName( "1. the package is valid and declares the connector" )
  void packageIsValid() throws Exception {
    try ( PluginPackage pkg = PluginPackage.open( pluginPackage() ) ) {
      assertNotNull( pkg.manifest().provides(), "the manifest has no provides" );
      assertTrue( pkg.manifest().provides().connectors().contains( connectorId() ), "the manifest's "
        + "provides.connectors doesn't list " + connectorId() );
      assertTrue( pkg.connectors().stream().anyMatch( d -> d.id().equals( connectorId() ) ), "the package has no "
        + "server/connectors/" + connectorId() + "/connector.json" );
    }
  }

  @Test
  @Order( 2 )
  @DisplayName( "1. the SBOM lists every jar in lib/" )
  void sbomListsEveryJar() throws Exception {
    List<String> jars = new ArrayList<>();
    Map<String, String> sums;
    try ( PluginPackage pkg = PluginPackage.open( pluginPackage() ) ) {
      sums = pkg.checksums();
    }
    String lib = PluginPackage.CONNECTORS + connectorId() + "/" + ConnectorDescriptor.LIB + "/";
    sums.keySet().stream().filter( p -> p.startsWith( lib ) && p.endsWith( ".jar" ) ).forEach( jars::add );
    JsonNode sbom;
    try ( ZipFile zip = new ZipFile( pluginPackage().toFile() ) ) {
      ZipEntry e = zip.getEntry( PluginPackage.SBOM );
      assertNotNull( e, "no sbom.json" );
      try ( InputStream in = zip.getInputStream( e ) ) {
        sbom = new ObjectMapper().readTree( in );
      }
    }
    List<JsonNode> components = new ArrayList<>();
    flatten( sbom.path( "components" ), components );
    List<String> missing = new ArrayList<>();
    for ( String jar : jars ) {
      String file = jar.substring( jar.lastIndexOf( '/' ) + 1 );
      String sha = sums.get( jar );
      boolean listed = components.stream().anyMatch( c -> listsJar( c, file, sha ) );
      if ( !listed ) {
        missing.add( file );
      }
    }
    assertEquals( List.of(), missing, "jars in lib/ that sbom.json doesn't list (by SHA-256, or by name-version.jar)" );
  }

  private static void flatten( JsonNode list, List<JsonNode> out ) {
    for ( JsonNode c : list ) {
      out.add( c );
      flatten( c.path( "components" ), out );
    }
  }

  private static boolean listsJar( JsonNode c, String file, String sha ) {
    for ( JsonNode h : c.path( "hashes" ) ) {
      if ( "SHA-256".equalsIgnoreCase( h.path( "alg" ).asText() ) && sha != null && sha.equalsIgnoreCase( h.path(
        "content" ).asText() ) ) {
        return true;
      }
    }
    String name = c.path( "name" ).asText( "" );
    String version = c.path( "version" ).asText( "" );
    return !name.isEmpty() && ( file.equals( name + "-" + version + ".jar" ) || file.equals( name + ".jar" ) );
  }

  @Test
  @Order( 3 )
  @DisplayName( "1. the package is signed by a trusted key" )
  void packageIsSigned() throws Exception {
    String keys = System.getProperty( TRUSTED_KEYS );
    assumeTrue( keys != null && !keys.isBlank(), "no " + TRUSTED_KEYS + ": an unsigned build; the release workflow "
      + "checks the signature" );
    try ( PluginPackage pkg = PluginPackage.open( pluginPackage() ) ) {
      assertTrue( SignatureVerifier.verify( pkg, TrustedKeys.read( Path.of( keys ) ), false ).signed() );
    }
  }

  // ---- 2. isolation

  @Test
  @Order( 10 )
  @DisplayName( "2. the connector loads in its own class loader and sees only the SPI" )
  void loadsInItsOwnClassLoader() throws Exception {
    // a package may hold several connectors; those waiting for a driver the customer installs (CWBA-772) aren't errors
    java.util.Set<String> waiting = new java.util.HashSet<>();
    registry.waiting().forEach( w -> waiting.add( w.descriptor().id() ) );
    assertEquals( List.of(), registry.problems().stream()
      .filter( p -> p.connectorId().equals( connectorId() ) || !waiting.contains( p.connectorId() ) ).toList(),
      "the registry left connectors out" );
    ClassLoader loader = connector.classLoader();
    Class<?> own;
    if ( descriptor.kind() == Kind.JDBC ) {
      assumeTrue( !connector.descriptor().driver().source().equals( ConnectorDescriptor.Driver.Source.CUSTOMER )
        || connector.driver().isPresent(), "a customer-supplied driver that isn't there" );
      own = Class.forName( descriptor.jdbc().driverClass(), false, loader );
    } else {
      own = connector.source().orElseThrow().getClass();
    }
    assertSame( loader, own.getClassLoader(), own.getName() + " doesn't come from the connector's own jars" );
    try {
      Class<?> hosts = Class.forName( own.getName(), false, ConnectorConformance.class.getClassLoader() );
      assertNotSame( hosts, own, "the connector uses the server's copy of " + own.getName() );
    } catch ( ClassNotFoundException expected ) {
      // the server doesn't have it at all: better still
    }
    assertSame( SourceConnector.class, loader.loadClass( SourceConnector.class.getName() ), "the SPI must be the "
      + "server's" );
    assertThrows( ClassNotFoundException.class, () -> loader.loadClass( ConnectorRegistry.class.getName() ),
      "server classes other than the SPI are visible to the connector" );
  }

  // ---- 3. Test connection

  @Test
  @Order( 20 )
  @DisplayName( "3. Test connection works with good settings" )
  void testConnectionWorks() throws Exception {
    source().test();
  }

  @Test
  @Order( 21 )
  @DisplayName( "3. a bad password fails safely" )
  void badPasswordFailsSafely() throws Exception {
    String prop = passwordProperty();
    assumeTrue( prop != null, "the connector has no secret to get wrong" );
    Map<String, String> s = new LinkedHashMap<>( settings( endpoint() ) );
    String wrong = "kit-Wrong-" + Long.toHexString( System.nanoTime() );
    s.put( prop, wrong );
    secrets.add( wrong );
    Throwable e = failsWithin( timeout().plusSeconds( 5 ), "bad password", () -> {
      source( s ).test();
      return null;
    } );
    assumeReason( e, ConnectorException.Reason.AUTH, "bad password" );
  }

  @Test
  @Order( 22 )
  @DisplayName( "3. a wrong host fails safely" )
  void wrongHostFailsSafely() throws Exception {
    assumeTrue( endpoint() != null, "the test source has no host" );
    Map<String, String> s = settings( SilentServer.closedPort() );
    Throwable e = failsWithin( timeout().plusSeconds( 5 ), "wrong host", () -> {
      source( s ).test();
      return null;
    } );
    assumeReason( e, ConnectorException.Reason.UNREACHABLE, "wrong host" );
  }

  @Test
  @Order( 23 )
  @DisplayName( "3. a host that never answers times out" )
  void silentHostTimesOut() throws Exception {
    assumeTrue( endpoint() != null, "the test source has no host" );
    Duration limit = timeout();
    if ( descriptor.kind() == Kind.JDBC ) {
      Integer seconds = descriptor.limits() == null ? null : descriptor.limits().connectTimeoutSeconds();
      assumeTrue( seconds != null, "the descriptor sets no limits.connectTimeoutSeconds" );
      limit = Duration.ofSeconds( seconds );
    }
    try ( SilentServer silent = new SilentServer() ) {
      Map<String, String> s = settings( silent.endpoint() );
      Throwable e = failsWithin( limit.plusSeconds( 5 ), "silent host", () -> {
        source( s ).test();
        return null;
      } );
      assumeReason( e, ConnectorException.Reason.TIMEOUT, "silent host" );
    }
  }

  // ---- 4. browse and types

  @Test
  @Order( 30 )
  @DisplayName( "4. browsing lists the fixture table" )
  void browseListsTheFixtureTable() throws Exception {
    assumeTrue( descriptor.kind() == Kind.JDBC || descriptor.can( Capability.BROWSE ), "the connector doesn't browse" );
    List<TableRef> tables = source().tables();
    assertTrue( tables.contains( fixture.table() ), "no " + fixture.table() + " among " + tables );
  }

  @Test
  @Order( 31 )
  @DisplayName( "4. the fixture's columns map to the right portable types" )
  void columnsMapToPortableTypes() throws Exception {
    TableSchema got = source().describe( fixture.table() );
    List<String> wrong = new ArrayList<>();
    for ( Column want : fixture.columns() ) {
      Column c = got.column( want.name() ).orElse( null );
      if ( c == null ) {
        wrong.add( want.name() + " is missing" );
      } else if ( c.type() != want.type() ) {
        wrong.add( want.name() + " is " + c.type() + ", not " + want.type() );
      }
    }
    assertEquals( List.of(), wrong, "columns of " + fixture.table() );
    assertEquals( fixture.names(), got.columns().stream().map( Column::name ).toList(), "column order" );
  }

  // ---- 5. read

  @Test
  @Order( 40 )
  @DisplayName( "5. reading the whole table gives every row" )
  void readsEveryRow() throws Exception {
    assertNull( Values.rowsDiffer( fixture.rows(), source().read( fixture.table(), ReadRequest.ALL ) ) );
  }

  @Test
  @Order( 41 )
  @DisplayName( "5. reading some columns gives only those" )
  void readsAProjection() throws Exception {
    List<String> names = fixture.names();
    List<String> pick = names.size() == 1 ? names : List.of( names.get( names.size() - 1 ), names.get( 0 ) );
    List<Object[]> want = fixture.rows().stream().map( r -> pick.size() == 1 ? new Object[] { r[ 0 ] }
      : new Object[] { r[ names.size() - 1 ], r[ 0 ] } ).toList();
    String diff = Values.rowsDiffer( want, source().read( fixture.table(), ReadRequest.ALL.withColumns( pick.toArray(
      String[]::new ) ) ) );
    assertNull( diff, "columns " + pick );
  }

  @Test
  @Order( 42 )
  @DisplayName( "5. a filter gives only the matching rows" )
  void readsWithAFilter() throws Exception {
    Object key = fixture.rows().get( 1 )[ 0 ];
    String col = fixture.names().get( 0 );
    assertNull( Values.rowsDiffer( List.<Object[]>of( fixture.rows().get( 1 ) ), source().read( fixture.table(), ReadRequest.ALL
      .withFilters( Filter.eq( col, key ) ) ) ), col + " = " + key );
    List<Object[]> others = fixture.rows().stream().filter( r -> !Values.same( r[ 0 ], key ) ).toList();
    assertNull( Values.rowsDiffer( others, source().read( fixture.table(), ReadRequest.ALL.withFilters( Filter.of( col,
      Filter.Op.NE, key ) ) ) ), col + " <> " + key );
  }

  @Test
  @Order( 43 )
  @DisplayName( "5. a limit stops the read" )
  void readsWithALimit() throws Exception {
    List<Object[]> got = source().read( fixture.table(), ReadRequest.ALL.withLimit( 1 ) );
    assertEquals( 1, got.size(), "rows with limit 1" );
    assertTrue( fixture.rows().stream().anyMatch( r -> Values.sameRow( r, got.get( 0 ) ) ), "the row isn't one of the "
      + "fixture's: " + Values.show( got.get( 0 ) ) );
  }

  // ---- 6. write

  @Test
  @Order( 50 )
  @DisplayName( "6. writing: append, replace and upsert round-trip, or are refused when not declared" )
  void writes() throws Exception {
    boolean jdbc = descriptor.kind() == Kind.JDBC;
    if ( !descriptor.can( Capability.WRITE ) ) {
      assumeTrue( !jdbc, "a JDBC connector that doesn't declare write" );
      TableRef target = fixture.writeTable() == null ? fixture.table() : fixture.writeTable();
      ConnectorException e = assertThrows( ConnectorException.class, () -> source().write( new TableSchema( target,
        fixture.columns() ), WriteMode.APPEND, List.of() ), "a connector that doesn't declare write must refuse it" );
      assertEquals( ConnectorException.Reason.UNSUPPORTED, e.reason(), e.getMessage() );
      return;
    }
    assertNotNull( fixture.writeTable(), "the connector declares write: give the fixture an empty write table" );
    TableSchema schema = new TableSchema( fixture.writeTable(), fixture.columns() );
    Source s = source();
    boolean replace = jdbc || descriptor.can( Capability.REPLACE );
    if ( replace ) {
      s.write( schema, WriteMode.REPLACE, List.of() );
    }
    assertEquals( List.of(), s.read( schema.table(), ReadRequest.ALL ).stream().map( Values::show ).toList(),
      "the write table must start empty" );

    assertEquals( fixture.rows().size(), s.write( schema, WriteMode.APPEND, fixture.rows() ), "rows appended" );
    assertNull( Values.rowsDiffer( fixture.rows(), s.read( schema.table(), ReadRequest.ALL ) ), "after append" );

    if ( replace ) {
      List<Object[]> one = List.<Object[]>of( fixture.rows().get( 0 ) );
      s.write( schema, WriteMode.REPLACE, one );
      assertNull( Values.rowsDiffer( one, s.read( schema.table(), ReadRequest.ALL ) ), "after replace" );
    }
    if ( descriptor.can( Capability.UPSERT ) && !jdbc ) {
      List<Object[]> two = fixture.rows().subList( 0, 2 );
      s.write( schema, WriteMode.UPSERT, two );
      s.write( schema, WriteMode.UPSERT, two );
      List<Object[]> want = new ArrayList<>( two );
      if ( !replace ) {
        want = new ArrayList<>( fixture.rows() );
      }
      assertNull( Values.rowsDiffer( want, s.read( schema.table(), ReadRequest.ALL ) ), "after upsert twice" );
    }
    if ( replace ) {
      s.write( schema, WriteMode.REPLACE, List.of() );
    }
  }

  // ---- 8. unload and reload

  @Test
  @Order( 60 )
  @DisplayName( "8. the connector unloads without leaving its class loader behind, and loads again" )
  void unloadsAndReloads() throws Exception {
    closeSources();
    if ( descriptor.driver().nativeCode() ) {
      // a driver with native code can't be unloaded (driver.nativeCode): the registry keeps its loader and reuses it,
      // so loading again must not make another copy
      ClassLoader before = connector.classLoader();
      connector = null;
      registry.close();
      registry = null;
      load();
      assertSame( before, connector.classLoader(), "loading again made a second copy of a native driver" );
      source().test();
      return;
    }
    WeakReference<ClassLoader> ref = new WeakReference<>( connector.classLoader() );
    connector = null;
    registry.close();
    registry = null;
    List<String> threads = threadsOf( ref );
    assertEquals( List.of(), threads, "threads still running with the connector's class loader" );
    for ( int i = 0; i < 50 && ref.get() != null; i++ ) {
      System.gc();
      Thread.sleep( 100 );
    }
    // A daemon thread of the driver's own classes that ends by itself once idle (Okio's watchdog, inside Trino's
    // driver, waits a minute without work and can't be stopped sooner) holds the loader until then: that isn't a leak,
    // so give such threads up to 75 seconds.
    List<String> ending = ref.get() == null ? List.of() : threadsDefinedBy( ref );
    for ( long until = System.nanoTime() + 75_000_000_000L; ref.get() != null && !threadsDefinedBy( ref ).isEmpty()
      && System.nanoTime() < until; ) {
      System.gc();
      Thread.sleep( 250 );
    }
    if ( ref.get() != null ) {
      // Soft references (the JDK's ResourceBundle cache, Jackson's per-thread buffer recyclers kept in a ThreadLocal
      // of the thread that read) only go when memory runs short, and System.gc() doesn't clear them: they would hold
      // the loader until then, which isn't a leak. Make memory run short once, as the JVM would.
      squeezeSoftReferences();
      for ( int i = 0; i < 20 && ref.get() != null; i++ ) {
        System.gc();
        Thread.sleep( 100 );
      }
    }
    assertNull( ref.get(), "the connector's class loader stays in memory after unloading: a thread, a static field "
      + "elsewhere or a registration (JDBC, JMX, a shutdown hook) still holds it"
      + ( ending.isEmpty() ? "" : "; threads of its own classes that ran after unloading: " + ending
      + ( threadsDefinedBy( ref ).isEmpty() ? " (they ended)" : " (still running after 75 s)" ) ) );
    load();
    source().test();
  }

  /**
   * Allocates until the heap is full, then lets it all go: the JVM clears every soft reference before it would throw
   * {@link OutOfMemoryError}.
   */
  @SuppressWarnings( "unused" )
  private static void squeezeSoftReferences() {
    List<long[]> fill = new ArrayList<>();
    try {
      long max = Runtime.getRuntime().maxMemory();
      for ( long taken = 0; taken < 2 * max; taken += 8L * ( 1 << 20 ) ) {
        fill.add( new long[ 1 << 20 ] );
      }
    } catch ( OutOfMemoryError expected ) {
      // what it was for
    } finally {
      fill.clear();
    }
  }

  /** Live daemon threads whose own class the connector's loader defined (a driver's helper thread). */
  private static List<String> threadsDefinedBy( WeakReference<ClassLoader> ref ) {
    ClassLoader loader = ref.get();
    List<String> out = new ArrayList<>();
    for ( Thread t : Thread.getAllStackTraces().keySet() ) {
      if ( loader != null && t.isAlive() && t.isDaemon() && t.getClass().getClassLoader() == loader ) {
        out.add( t.getName() );
      }
    }
    return out;
  }

  private static List<String> threadsOf( WeakReference<ClassLoader> ref ) {
    ClassLoader loader = ref.get();
    List<String> out = new ArrayList<>();
    for ( Thread t : Thread.getAllStackTraces().keySet() ) {
      if ( t.isAlive() && t.getContextClassLoader() == loader && loader != null ) {
        out.add( t.getName() );
      }
    }
    return out;
  }

  // ---- 7. secrets (last: it looks at everything the other checks made)

  @Test
  @Order( 90 )
  @DisplayName( "7. no secret shows in output, logs or error messages" )
  void secretsNeverShow() {
    assertEquals( List.of(), watch.leaks( secrets ), "secrets " + descriptor.secretProperties().stream().map(
      n -> n.toLowerCase( Locale.ROOT ) ).toList() );
  }
}
