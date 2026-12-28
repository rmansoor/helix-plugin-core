/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.catalog.CatalogFiles;
import org.pentaho.helix.plugins.catalog.CatalogFixture;
import org.pentaho.helix.plugins.catalog.PortalClient;
import org.pentaho.helix.plugins.pkg.TestPackages;
import org.pentaho.helix.plugins.stage.Layout;

/**
 * {@code link}, {@code available} and {@code install <id>} from the portal's catalog (CWBA-588), end to end on a
 * server folder, with a local stand-in for the portal. Keys are made at run time: one for packages, one for catalogs.
 */
class CatalogCommandsTest {
  static final String TOKEN = "pdil_" + "t".repeat( 43 );

  @TempDir
  Path dir;

  Path system;
  HttpServer portal;
  String url;
  KeyPair packageKey;
  KeyPair catalogKey;
  byte[] catalog;
  byte[] signature;
  final Map<String, byte[]> packages = new HashMap<>();
  String stdout;

  @BeforeEach
  void setUp() throws Exception {
    system = dir.resolve( "pentaho-server/pentaho-solutions/system" );
    MainTest.provides( system, "1.0.0" );
    packageKey = CatalogFixture.key();
    catalogKey = CatalogFixture.key();
    Path root = system.resolve( Layout.ROOT );
    Files.writeString( root.resolve( Installation.TRUSTED_KEYS ), "{\"version\":1,\"keys\":[{\"id\":\"packages\","
      + "\"status\":\"active\",\"publicKey\":\"" + Base64.getEncoder().encodeToString(
        packageKey.getPublic().getEncoded() ) + "\"}]}" );
    Files.writeString( root.resolve( CatalogFiles.CATALOG_KEYS ), CatalogFixture.trustedJson( catalogKey ) );

    portal = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    url = "http://127.0.0.1:" + portal.getAddress().getPort();
    portal.createContext( "/", x -> {
      String path = x.getRequestURI().getPath();
      boolean authorized = ( "Bearer " + TOKEN ).equals( x.getRequestHeaders().getFirst( "Authorization" ) );
      byte[] body;
      int status = 200;
      if ( path.equals( PortalClient.CATALOG ) && authorized ) {
        body = catalog;
        x.getResponseHeaders().add( PortalClient.SIGNATURE_HEADER, new String( signature, StandardCharsets.US_ASCII ) );
      } else if ( path.startsWith( "/api/v1/plugins/packages/" ) && authorized ) {
        body = ( "{\"url\":\"" + url + "/signed/" + path.substring( path.lastIndexOf( '/' ) + 1 ) + "\"}" )
          .getBytes( StandardCharsets.UTF_8 );
      } else if ( path.startsWith( "/signed/" ) && packages.containsKey( path.substring( 8 ) ) ) {
        body = packages.get( path.substring( 8 ) );
      } else {
        status = authorized ? 404 : 401;
        body = "{}".getBytes( StandardCharsets.UTF_8 );
      }
      x.sendResponseHeaders( status, body.length );
      x.getResponseBody().write( body );
      x.close();
    } );
    portal.start();
  }

  @AfterEach
  void stop() {
    portal.stop( 0 );
  }

  /** A signed server package, published at asset {@code id}; returns its SHA-256. */
  String publish( String assetId, String plugin, String version ) throws Exception {
    TestPackages p = TestPackages.server( plugin, version );
    Signature s = Signature.getInstance( "SHA256withECDSA" );
    s.initSign( packageKey.getPrivate() );
    s.update( p.sumsText().getBytes( StandardCharsets.UTF_8 ) );
    p.files.put( "SHA256SUMS.sig", Base64.getEncoder().encode( s.sign() ) );
    Files.createDirectories( dir.resolve( "built" ) );
    byte[] bytes = Files.readAllBytes( p.write( dir.resolve( "built" ), plugin + "-" + version + ".hpk" ) );
    packages.put( assetId, bytes );
    return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( bytes ) );
  }

  void serve( CatalogFixture f, KeyPair signer ) throws Exception {
    catalog = f.bytes();
    signature = CatalogFixture.sign( catalog, signer );
  }

  JsonNode run( String... args ) throws Exception {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    Main m = new Main( new PrintStream( o, true, StandardCharsets.UTF_8 ), new PrintStream( new ByteArrayOutputStream(),
      true, StandardCharsets.UTF_8 ), MainTest.CLOCK, home -> Optional.empty(), false,
      new BufferedReader( new StringReader( "" ) ) );
    String[] all = new String[ args.length + 3 ];
    all[ 0 ] = "--server";
    all[ 1 ] = system.toString();
    System.arraycopy( args, 0, all, 2, args.length );
    all[ all.length - 1 ] = "--json";
    int code = m.run( all );
    stdout = o.toString( StandardCharsets.UTF_8 );
    JsonNode j = new ObjectMapper().readTree( stdout );
    assertEquals( code, j.path( "exitCode" ).asInt(), stdout );
    return j;
  }

  Path tokenFile() throws Exception {
    Path f = dir.resolve( "link.token" );
    Files.writeString( f, TOKEN + "\n" );
    if ( Files.getFileStore( f ).supportsFileAttributeView( "posix" ) ) {
      Files.setPosixFilePermissions( f, PosixFilePermissions.fromString( "rw-------" ) );
    }
    return f;
  }

  @Test
  void aLinkedServerSeesWhatItCanRunAndInstallsItThroughTheStagedPath() throws Exception {
    CatalogFixture f = new CatalogFixture();
    ObjectNode p = f.plugin( "studio-reporting", "server", "none" );
    CatalogFixture.version( p, "1.0.0", "stable", publish( "71", "studio-reporting", "1.0.0" ), ">=1.0.0 <2.0.0", 71 );
    CatalogFixture.version( p, "2.0.0", "stable", publish( "72", "studio-reporting", "2.0.0" ), ">=2.0.0 <3.0.0", 72 );
    serve( f, catalogKey );

    JsonNode j = run( "available" );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt() );
    assertTrue( j.path( "error" ).asText().contains( "isn't linked" ), stdout );

    j = run( "link", "--portal", url, "--token-file", tokenFile().toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertTrue( Files.isRegularFile( system.resolve( Layout.ROOT ).resolve( CatalogFiles.LINK_TOKEN ) ) );

    j = run( "available" );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "catalog-test", j.path( "catalogSignedBy" ).asText() );
    assertEquals( 1, j.path( "available" ).size(), stdout );
    assertEquals( "1.0.0", j.path( "available" ).get( 0 ).path( "version" ).asText() );
    // 2.0.0 needs Helix 2: named, not offered
    assertEquals( "2.0.0", j.path( "available" ).get( 0 ).path( "newerVersion" ).asText() );

    j = run( "install", "studio-reporting", "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "portal", j.path( "from" ).asText() );
    assertEquals( "packages", j.path( "signedBy" ).asText() );
    assertEquals( "1.0.0", j.path( "version" ).asText() );
    assertTrue( Files.isDirectory( system.resolve( Layout.ROOT ).resolve( "pending" ).resolve( "studio-reporting" ) ),
      stdout );

    j = run( "install", "studio-reporting@9.9.9", "--yes" );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt() );
    assertTrue( j.path( "error" ).asText().contains( "isn't in the catalog" ), stdout );
  }

  @Test
  void aCatalogSignedWithAnotherKeyIsRefused() throws Exception {
    CatalogFixture f = new CatalogFixture();
    ObjectNode p = f.plugin( "studio-reporting", "server", "none" );
    CatalogFixture.version( p, "1.0.0", "stable", publish( "71", "studio-reporting", "1.0.0" ), ">=1.0.0 <2.0.0", 71 );
    // the package key is trusted for packages, not for catalogs
    serve( f, packageKey );
    run( "link", "--portal", url, "--token-file", tokenFile().toString() );
    JsonNode j = run( "available" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "SIGNATURE", j.path( "refusals" ).get( 0 ).path( "reason" ).asText() );
    j = run( "install", "studio-reporting", "--yes" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt(), stdout );
    assertFalse( Files.exists( system.resolve( Layout.ROOT ).resolve( "pending" ).resolve( "studio-reporting" ) ) );
  }

  @Test
  void anInstalledVersionTheCatalogWithdrewIsAWarningWithTheUpdate() throws Exception {
    CatalogFixture f = new CatalogFixture();
    ObjectNode p = f.plugin( "studio-reporting", "server", "none" );
    CatalogFixture.version( p, "1.0.0", "stable", publish( "71", "studio-reporting", "1.0.0" ), ">=1.0.0 <2.0.0", 71 );
    serve( f, catalogKey );
    run( "link", "--portal", url, "--token-file", tokenFile().toString() );
    assertEquals( Main.RESTART_NEEDED, run( "install", "studio-reporting", "--yes" ).path( "exitCode" ).asInt() );
    assertEquals( Main.DONE, run( "apply" ).path( "exitCode" ).asInt(), stdout );

    f = new CatalogFixture();
    p = f.plugin( "studio-reporting", "server", "none" );
    ObjectNode broken = CatalogFixture.version( p, "1.0.0", "stable", publish( "71", "studio-reporting", "1.0.0" ),
      ">=1.0.0 <2.0.0", 71 );
    broken.put( "withdrawn", true );
    broken.put( "withdrawnReason", "Loses rows on restart; use 1.0.1" );
    broken.putNull( "download" );
    CatalogFixture.version( p, "1.0.1", "stable", publish( "73", "studio-reporting", "1.0.1" ), ">=1.0.0 <2.0.0", 73 );
    serve( f, catalogKey );

    JsonNode j = run( "available" );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "Loses rows on restart; use 1.0.1", j.path( "withdrawn" ).get( 0 ).path( "reason" ).asText() );
    assertTrue( j.path( "warnings" ).toString().contains( "has been withdrawn" ), stdout );
    assertEquals( "1.0.1", j.path( "updates" ).get( 0 ).path( "version" ).asText() );
    assertEquals( "1.0.0", j.path( "updates" ).get( 0 ).path( "installed" ).asText() );
    j = run( "upgrade", "studio-reporting", "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "1.0.1", j.path( "version" ).asText() );

    assertEquals( Main.DONE, run( "unlink" ).path( "exitCode" ).asInt() );
    assertEquals( Main.NOTHING_TO_DO, run( "unlink" ).path( "exitCode" ).asInt() );
  }
}
