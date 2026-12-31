/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.catalog.CatalogFiles;
import org.pentaho.helix.plugins.catalog.CatalogFixture;
import org.pentaho.helix.plugins.catalog.MirrorClient;
import org.pentaho.helix.plugins.catalog.PortalClient;
import org.pentaho.helix.plugins.pkg.TestPackages;
import org.pentaho.helix.plugins.stage.Layout;
import org.pentaho.helix.plugins.stage.PluginSettings;

/**
 * The internal mirror of the plugin catalog (CWBA-568), end to end: {@code mirror --out} on a linked server writes the
 * folder, a plain local web server serves it, and a second server that isn't linked reads it through
 * {@code catalog-mirror}, or a plugins.yaml through {@code catalog:}. Keys are made at run time.
 */
class CatalogMirrorTest {
  static final String TOKEN = "pdil_" + "m".repeat( 43 );

  @TempDir
  Path dir;

  Path linked;
  Path site;
  Path folder;
  HttpServer portal;
  HttpServer web;
  String portalUrl;
  String mirrorUrl;
  KeyPair packageKey;
  KeyPair catalogKey;
  byte[] catalog;
  byte[] signature;
  final Map<String, byte[]> packages = new HashMap<>();
  final List<String> mirrorAuth = new CopyOnWriteArrayList<>();
  String stdout;

  @BeforeEach
  void setUp() throws Exception {
    packageKey = CatalogFixture.key();
    catalogKey = CatalogFixture.key();
    linked = server( "linked" );
    site = server( "site" );
    folder = dir.resolve( "www/helix-mirror" );

    portal = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    portalUrl = "http://127.0.0.1:" + portal.getAddress().getPort();
    portal.createContext( "/", x -> {
      String path = x.getRequestURI().getPath();
      boolean authorized = ( "Bearer " + TOKEN ).equals( x.getRequestHeaders().getFirst( "Authorization" ) );
      byte[] body;
      int status = 200;
      if ( path.equals( PortalClient.CATALOG ) && authorized ) {
        body = catalog;
        x.getResponseHeaders().add( PortalClient.SIGNATURE_HEADER, new String( signature, StandardCharsets.US_ASCII ) );
      } else if ( path.startsWith( "/api/v1/plugins/packages/" ) && authorized ) {
        body = ( "{\"url\":\"" + portalUrl + "/signed/" + path.substring( path.lastIndexOf( '/' ) + 1 ) + "\"}" )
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

    // a plain web folder: files only, no token, nothing else
    web = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    mirrorUrl = "http://127.0.0.1:" + web.getAddress().getPort() + "/helix-mirror";
    web.createContext( "/helix-mirror/", x -> {
      mirrorAuth.add( String.valueOf( x.getRequestHeaders().getFirst( "Authorization" ) ) );
      Path f = folder.resolve( x.getRequestURI().getPath().substring( "/helix-mirror/".length() ) ).normalize();
      byte[] body = f.startsWith( folder ) && Files.isRegularFile( f ) ? Files.readAllBytes( f ) : null;
      x.sendResponseHeaders( body == null ? 404 : 200, body == null ? -1 : body.length );
      if ( body != null ) x.getResponseBody().write( body );
      x.close();
    } );
    web.start();
  }

  @AfterEach
  void stop() {
    portal.stop( 0 );
    web.stop( 0 );
  }

  Path server( String name ) throws Exception {
    Path system = dir.resolve( name + "/pentaho-server/pentaho-solutions/system" );
    MainTest.provides( system, "1.0.0" );
    Path root = system.resolve( Layout.ROOT );
    Files.writeString( root.resolve( Installation.TRUSTED_KEYS ), "{\"version\":1,\"keys\":[{\"id\":\"packages\","
      + "\"status\":\"active\",\"publicKey\":\"" + Base64.getEncoder().encodeToString(
        packageKey.getPublic().getEncoded() ) + "\"}]}" );
    Files.writeString( root.resolve( CatalogFiles.CATALOG_KEYS ), CatalogFixture.trustedJson( catalogKey ) );
    return system;
  }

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

  /** studio-reporting 1.0.0 and 1.1.0, and 0.9.0 withdrawn. */
  void catalog() throws Exception {
    catalog( "2026-12-21T12:00:00Z", false );
  }

  /** As {@link #catalog()}, generated at {@code generatedAt}; {@code withdraw11}: 1.1.0 is withdrawn too. */
  void catalog( String generatedAt, boolean withdraw11 ) throws Exception {
    CatalogFixture f = new CatalogFixture();
    f.root.put( "generatedAt", generatedAt );
    ObjectNode p = f.plugin( "studio-reporting", "server", "none" );
    ObjectNode old = CatalogFixture.version( p, "0.9.0", "stable", publish( "70", "studio-reporting", "0.9.0" ),
      ">=1.0.0 <2.0.0", 70 );
    old.put( "withdrawn", true );
    old.put( "withdrawnReason", "Test: broken build" );
    old.putNull( "download" );
    CatalogFixture.version( p, "1.0.0", "stable", publish( "71", "studio-reporting", "1.0.0" ), ">=1.0.0 <2.0.0", 71 );
    ObjectNode v11 = CatalogFixture.version( p, "1.1.0", "stable", publish( "72", "studio-reporting", "1.1.0" ),
      ">=1.0.0 <2.0.0", 72 );
    if ( withdraw11 ) {
      v11.put( "withdrawn", true );
      v11.put( "withdrawnReason", "Test: broken build" );
      v11.putNull( "download" );
    }
    catalog = f.bytes();
    signature = CatalogFixture.sign( catalog, catalogKey );
  }

  JsonNode run( Path system, String... args ) throws Exception {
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

  void link() throws Exception {
    Path f = dir.resolve( "link.token" );
    Files.writeString( f, TOKEN + "\n" );
    if ( Files.getFileStore( f ).supportsFileAttributeView( "posix" ) ) {
      Files.setPosixFilePermissions( f, PosixFilePermissions.fromString( "rw-------" ) );
    }
    assertEquals( Main.DONE, run( linked, "link", "--portal", portalUrl, "--token-file", f.toString() )
      .path( "exitCode" ).asInt(), stdout );
  }

  void useMirror( Path system ) throws Exception {
    Files.writeString( system.resolve( Layout.ROOT ).resolve( PluginSettings.SETTINGS ),
      CatalogFiles.MIRROR_SETTING + "=" + mirrorUrl + "\n" );
  }

  @Test
  void mirrorCopiesTheCatalogUnchangedAndEveryVersionNotWithdrawn() throws Exception {
    catalog();
    JsonNode j = run( linked, "mirror", "--out", folder.toString() );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt(), stdout );
    assertTrue( j.path( "error" ).asText().contains( "link this installation first" ), stdout );

    link();
    j = run( linked, "mirror", "--out", folder.toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertArrayEquals( catalog, Files.readAllBytes( folder.resolve( MirrorClient.CATALOG ) ) );
    assertArrayEquals( signature, Files.readAllBytes( folder.resolve( MirrorClient.SIGNATURE ) ) );
    assertArrayEquals( packages.get( "71" ), Files.readAllBytes( folder.resolve( "packages/studio-reporting-1.0.0.hpk" ) ) );
    assertArrayEquals( packages.get( "72" ), Files.readAllBytes( folder.resolve( "packages/studio-reporting-1.1.0.hpk" ) ) );
    assertFalse( Files.exists( folder.resolve( "packages/studio-reporting-0.9.0.hpk" ) ), "withdrawn: not copied" );
    assertEquals( 2, j.path( "copied" ).size(), stdout );

    // again: nothing is downloaded twice
    j = run( linked, "mirror", "--out", folder.toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( 0, j.path( "copied" ).size(), stdout );
    assertEquals( 2, j.path( "kept" ).size(), stdout );
  }

  @Test
  void aServerThatIsNotLinkedInstallsFromTheMirrorWithTheSameChecks() throws Exception {
    catalog();
    link();
    run( linked, "mirror", "--out", folder.toString() );
    useMirror( site );

    JsonNode j = run( site, "available" );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( mirrorUrl, j.path( "mirror" ).asText(), stdout );
    assertEquals( "catalog-test", j.path( "catalogSignedBy" ).asText() );
    assertEquals( "1.1.0", j.path( "available" ).get( 0 ).path( "version" ).asText() );

    j = run( site, "install", "studio-reporting@1.0.0", "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "mirror", j.path( "from" ).asText() );
    assertEquals( "packages", j.path( "signedBy" ).asText() );
    String pending = Files.readString( site.resolve( Layout.ROOT ).resolve( "pending/studio-reporting.json" ) );
    assertTrue( pending.contains( "mirror:" + mirrorUrl + " studio-reporting-1.0.0.hpk" ), pending );
    assertTrue( mirrorAuth.stream().allMatch( "null"::equals ), "no token goes to a mirror: " + mirrorAuth );

    j = run( site, "install", "studio-reporting@0.9.0", "--yes" );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt(), stdout );
    assertTrue( j.path( "error" ).asText().contains( "withdrawn" ), stdout );
  }

  @Test
  void aChangedPackageOrCatalogInTheMirrorIsRefused() throws Exception {
    catalog();
    link();
    run( linked, "mirror", "--out", folder.toString() );
    useMirror( site );
    Path pkg = folder.resolve( "packages/studio-reporting-1.1.0.hpk" );
    Files.write( pkg, packages.get( "71" ) );

    JsonNode j = run( site, "install", "studio-reporting", "--yes" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "BAD_CHECKSUM", j.path( "refusals" ).get( 0 ).path( "reason" ).asText(), stdout );
    assertFalse( Files.exists( site.resolve( Layout.ROOT ).resolve( "pending/studio-reporting.json" ) ) );

    byte[] changed = catalog.clone();
    changed[ changed.length - 2 ] = (byte) ' ';
    Files.write( folder.resolve( MirrorClient.CATALOG ), changed );
    j = run( site, "available" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "SIGNATURE", j.path( "refusals" ).get( 0 ).path( "reason" ).asText(), stdout );
  }

  @Test
  void aPluginsYamlNamingTheMirrorPlansFromItAndADownMirrorIsAProblemWithTheReason() throws Exception {
    catalog();
    link();
    run( linked, "mirror", "--out", folder.toString() );
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "catalog: " + mirrorUrl + "\nplugins:\n  studio-reporting: 1.0.x\n" );

    JsonNode j = run( site, "plan", yaml.toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    JsonNode step = j.path( "steps" ).get( 0 );
    assertEquals( "install", step.path( "kind" ).asText(), stdout );
    assertEquals( "1.0.0", step.path( "to" ).asText(), stdout );
    assertEquals( mirrorUrl, j.path( "mirror" ).asText(), stdout );

    web.stop( 0 );
    j = run( site, "plan", yaml.toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), stdout );
    String message = j.path( "steps" ).get( 0 ).path( "message" ).asText();
    assertTrue( message.contains( "no package of studio-reporting" ) && message.contains( "can't be read" ), message );
    assertNull( j.path( "steps" ).get( 0 ).get( "package" ).textValue() );
  }

  /** CWBA-1432: a mirror nothing answers at is named, with what happened in words, never a bare exception name. */
  @Test
  void aMirrorNothingAnswersAtIsNamedWithTheReason() throws Exception {
    int port;
    try ( java.net.ServerSocket free = new java.net.ServerSocket( 0, 1, java.net.InetAddress.getLoopbackAddress() ) ) {
      port = free.getLocalPort();
    }
    String down = "http://127.0.0.1:" + port + "/helix-mirror";
    Files.writeString( site.resolve( Layout.ROOT ).resolve( PluginSettings.SETTINGS ),
      CatalogFiles.MIRROR_SETTING + "=" + down + "\n" );

    JsonNode j = run( site, "available" );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( "The catalog mirror " + down + " can't be reached: nothing answers at that address",
      j.path( "error" ).asText(), stdout );
  }

  /** CWBA-1432: a mirror address the server won't use says what an address must be. */
  @Test
  void aMirrorAddressThatIsntAllowedSaysWhatItMustBe() throws Exception {
    Files.writeString( site.resolve( Layout.ROOT ).resolve( PluginSettings.SETTINGS ),
      CatalogFiles.MIRROR_SETTING + "=http://mirror.example.internal/helix-mirror\n" );

    JsonNode j = run( site, "available" );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt(), stdout );
    assertTrue( j.path( "error" ).asText().contains( "catalog-mirror: The mirror address must be https://host[/path] (http"
      + " only to this computer): http://mirror.example.internal/helix-mirror" ), stdout );
  }

  /** A mirror can't hide a withdrawal by serving an older copy once a newer one was read. */
  @Test
  void anOlderCatalogThanOneAlreadyReadIsRefused() throws Exception {
    catalog();
    link();
    run( linked, "mirror", "--out", folder.toString() );
    Path saved = dir.resolve( "old-mirror" );
    Files.createDirectories( saved );
    Files.copy( folder.resolve( MirrorClient.CATALOG ), saved.resolve( MirrorClient.CATALOG ) );
    Files.copy( folder.resolve( MirrorClient.SIGNATURE ), saved.resolve( MirrorClient.SIGNATURE ) );
    useMirror( site );
    assertEquals( Main.DONE, run( site, "available" ).path( "exitCode" ).asInt(), stdout );

    // the portal withdraws 1.1.0; the mirror is updated and read
    catalog( "2026-12-21T18:00:00Z", true );
    run( linked, "mirror", "--out", folder.toString() );
    JsonNode j = run( site, "available" );
    assertEquals( "2026-12-21T18:00:00Z", j.path( "catalogGeneratedAt" ).asText(), stdout );
    assertEquals( "1.0.0", j.path( "available" ).get( 0 ).path( "version" ).asText(), "1.1.0 is withdrawn: " + stdout );

    // the mirror goes back to the old copy, still correctly signed
    Files.copy( saved.resolve( MirrorClient.CATALOG ), folder.resolve( MirrorClient.CATALOG ),
      java.nio.file.StandardCopyOption.REPLACE_EXISTING );
    Files.copy( saved.resolve( MirrorClient.SIGNATURE ), folder.resolve( MirrorClient.SIGNATURE ),
      java.nio.file.StandardCopyOption.REPLACE_EXISTING );
    j = run( site, "available" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt(), stdout );
    assertTrue( j.path( "refusals" ).get( 0 ).path( "message" ).asText().contains( "before the one this installation"
      + " already read (2026-12-21T18:00:00Z)" ), stdout );
    j = run( site, "install", "studio-reporting@1.1.0", "--yes" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt(), stdout );
    assertFalse( Files.exists( site.resolve( Layout.ROOT ).resolve( "pending/studio-reporting.json" ) ) );
  }

  @Test
  void aCatalogOlderThanSevenDaysIsAWarningWithItsAge() throws Exception {
    // MainTest.CLOCK is 2026-12-22T10:00:00Z
    catalog( "2026-12-01T10:00:00Z", false );
    link();
    JsonNode j = run( linked, "available" );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), stdout );
    assertEquals( 21, j.path( "catalogAgeDays" ).asInt(), stdout );
    assertTrue( j.path( "warnings" ).toString().contains( "generated 21 days ago" ), stdout );

    catalog( "2026-12-20T10:00:00Z", false );
    j = run( linked, "available" );
    assertEquals( 2, j.path( "catalogAgeDays" ).asInt(), stdout );
    assertFalse( j.path( "warnings" ).toString().contains( "days ago" ), stdout );
  }

  @Test
  void aBundleIsOffline() {
    assertEquals( "packages: packages\ncatalog: offline\nplugins:\n  a: 1.0.0\n",
      Bundles.rewritePackages( "catalog: https://mirror.example/m\nplugins:\n  a: 1.0.0\n" ) );
  }

  @Test
  void aMirrorMustBeHttpsUnlessOnThisComputer() throws Exception {
    Files.writeString( site.resolve( Layout.ROOT ).resolve( PluginSettings.SETTINGS ),
      CatalogFiles.MIRROR_SETTING + "=http://mirror.example/m\n" );
    JsonNode j = run( site, "available" );
    assertEquals( Main.ERROR, j.path( "exitCode" ).asInt(), stdout );
    assertTrue( j.path( "error" ).asText().contains( "catalog-mirror" ) && j.path( "error" ).asText()
      .contains( "https://" ), stdout );
  }
}
