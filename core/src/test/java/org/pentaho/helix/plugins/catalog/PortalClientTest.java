/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.stage.Layout;
import org.pentaho.helix.plugins.version.Version;

/** The portal client against a local stand-in for the portal and the download host; and the link files. */
class PortalClientTest {
  static final String TOKEN = "pdil_" + "x".repeat( 43 );

  @TempDir
  Path dir;

  HttpServer server;
  URI base;
  final List<String> seen = new CopyOnWriteArrayList<>();
  byte[] catalog;
  byte[] signature;
  byte[] pkg = "package bytes".getBytes( StandardCharsets.UTF_8 );
  int catalogStatus = 200;
  int signedStatus = 200;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    base = URI.create( "http://127.0.0.1:" + server.getAddress().getPort() );
    server.createContext( "/", x -> {
      seen.add( x.getRequestURI().getPath() + " " + x.getRequestHeaders().getFirst( "Authorization" ) );
      String path = x.getRequestURI().getPath();
      byte[] body;
      int status = 200;
      if ( path.equals( PortalClient.CATALOG ) ) {
        status = catalogStatus;
        body = status == 200 ? catalog : "{\"error\":\"from the portal\"}".getBytes( StandardCharsets.UTF_8 );
        if ( status == 200 ) x.getResponseHeaders().add( PortalClient.SIGNATURE_HEADER, new String( signature,
          StandardCharsets.US_ASCII ) );
        if ( status == 429 ) x.getResponseHeaders().add( "Retry-After", "17" );
      } else if ( path.equals( "/api/v1/plugins/packages/71" ) ) {
        body = ( "{\"url\":\"" + base + "/signed/71\"}" ).getBytes( StandardCharsets.UTF_8 );
      } else if ( path.equals( "/signed/71" ) ) {
        status = signedStatus;
        body = pkg;
      } else {
        status = 404;
        body = "{}".getBytes( StandardCharsets.UTF_8 );
      }
      x.sendResponseHeaders( status, body.length );
      x.getResponseBody().write( body );
      x.close();
    } );
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop( 0 );
  }

  static String sha( byte[] b ) throws Exception {
    return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( b ) );
  }

  @Test
  void theCatalogAndAPackageComeFromThePortalAndThePackageMatchesTheCatalog() throws Exception {
    KeyPair key = CatalogFixture.key();
    CatalogFixture f = new CatalogFixture();
    ObjectNode p = f.plugin( "studio-reporting", "server", "helix.studio-reporting" );
    CatalogFixture.version( p, "1.0.0", "stable", sha( pkg ), ">=1.0.0", 71 );
    catalog = f.bytes();
    signature = CatalogFixture.sign( catalog, key );

    PortalClient client = new PortalClient( base, TOKEN );
    PortalClient.Fetched fetched = client.catalog();
    assertArrayEquals( catalog, fetched.json() );
    PluginCatalog c = PluginCatalog.read( fetched.json(), fetched.signature(), CatalogFixture.trusted( key ) );
    PluginCatalog.Entry e = c.entry( "studio-reporting", Version.parse( "1.0.0" ) ).orElseThrow();
    Path file = dir.resolve( "studio-reporting-1.0.0.hpk" );
    client.download( e, file, 1 << 20 );
    assertArrayEquals( pkg, Files.readAllBytes( file ) );
    // the token goes to the portal only, never to the download host
    assertTrue( seen.contains( PortalClient.CATALOG + " Bearer " + TOKEN ), seen.toString() );
    assertTrue( seen.contains( "/api/v1/plugins/packages/71 Bearer " + TOKEN ), seen.toString() );
    assertTrue( seen.contains( "/signed/71 null" ), seen.toString() );

    // a package that isn't the catalog's is refused and deleted
    pkg = "other bytes".getBytes( StandardCharsets.UTF_8 );
    Path other = dir.resolve( "other.hpk" );
    PackageRefusedException bad = assertThrows( PackageRefusedException.class, () -> client.download( e, other,
      1 << 20 ) );
    assertEquals( Reason.BAD_CHECKSUM, bad.refusals().get( 0 ).reason() );
    assertFalse( Files.exists( other ) );
    // too large: refused, and the partial file is deleted
    assertEquals( Reason.TOO_LARGE, assertThrows( PackageRefusedException.class,
      () -> client.download( e, dir.resolve( "big.hpk" ), 4 ) ).refusals().get( 0 ).reason() );
    assertFalse( Files.exists( dir.resolve( "big.hpk" ) ) );
    // the download host answers an error: nothing stays behind either
    signedStatus = 500;
    assertThrows( IOException.class, () -> client.download( e, dir.resolve( "failed.hpk" ), 1 << 20 ) );
    assertFalse( Files.exists( dir.resolve( "failed.hpk" ) ) );
  }

  @Test
  void aCatalogDownloadOutsideThePackagePathIsNotFollowed() throws Exception {
    PluginCatalog.Entry e = new PluginCatalog.Entry( "x-plugin", Version.parse( "1.0.0" ), "stable", "x.hpk",
      CatalogFixture.SHA_A, 1, null, null, false, null, "/api/v1/licenses", null );
    IOException no = assertThrows( IOException.class, () -> new PortalClient( base, TOKEN ).download( e,
      dir.resolve( "x.hpk" ), 100 ) );
    assertTrue( no.getMessage().contains( "no download" ), no.getMessage() );
    assertTrue( seen.isEmpty(), seen.toString() );
  }

  @Test
  void theReasonForARevokedTokenIsShown() {
    catalogStatus = 401;
    IOException no = assertThrows( IOException.class, () -> new PortalClient( base, TOKEN ).catalog() );
    assertTrue( no.getMessage().contains( "link again" ), no.getMessage() );
    // the portal's own 401 text is for API scripts (Authorization: Bearer ...), not for the Plugins page
    assertFalse( no.getMessage().contains( "from the portal" ), no.getMessage() );
    catalogStatus = 429;
    no = assertThrows( IOException.class, () -> new PortalClient( base, TOKEN ).catalog() );
    assertEquals( "the portal is limiting this server's calls: try again in 17 s", no.getMessage() );
    catalogStatus = 503;
    no = assertThrows( IOException.class, () -> new PortalClient( base, TOKEN ).catalog() );
    assertTrue( no.getMessage().contains( "from the portal" ), no.getMessage() );
  }

  @Test
  void theLinkKeepsTheTokenForItsOwnerOnly() throws Exception {
    Layout layout = Layout.server( dir.resolve( "system" ) );
    assertTrue( CatalogFiles.link( layout ).isEmpty() );
    CatalogFiles.writeLink( layout, URI.create( "https://licensing.example.test/" ), TOKEN, "os:ana",
      Instant.parse( "2026-12-24T10:00:00Z" ) );
    CatalogFiles.Link link = CatalogFiles.link( layout ).orElseThrow();
    assertEquals( URI.create( "https://licensing.example.test" ), link.portal() );
    assertEquals( "os:ana", link.linkedBy() );
    assertEquals( TOKEN, CatalogFiles.token( layout ) );
    Path tokenFile = layout.root().resolve( CatalogFiles.LINK_TOKEN );
    if ( Files.getFileStore( tokenFile ).supportsFileAttributeView( "posix" ) ) {
      assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( tokenFile ) ) );
      Files.setPosixFilePermissions( tokenFile, PosixFilePermissions.fromString( "rw-r--r--" ) );
      assertThrows( IOException.class, () -> CatalogFiles.token( layout ) );
    }
    assertTrue( CatalogFiles.unlink( layout ) );
    assertFalse( CatalogFiles.unlink( layout ) );
    assertTrue( CatalogFiles.link( layout ).isEmpty() );

    for ( String wrong : List.of( "http://licensing.example.test", "ftp://x", "https://user@x.test", "https://x/?a=1" ) ) {
      assertThrows( IOException.class, () -> CatalogFiles.portalUri( wrong ), wrong );
    }
    assertEquals( URI.create( "http://localhost:8481" ), CatalogFiles.portalUri( "http://localhost:8481" ) );
    assertThrows( IOException.class, () -> CatalogFiles.writeLink( layout, URI.create( "https://x.test" ),
      "ghp_notaportaltoken", "os:ana", Instant.now() ) );
  }
}
