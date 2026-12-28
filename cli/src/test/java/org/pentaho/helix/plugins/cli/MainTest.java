/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.plugins.pkg.TestPackages;
import org.pentaho.helix.plugins.stage.Layout;

/** The command line end to end on folders made for each test. Keys are made at run time. */
class MainTest {

  static final Clock CLOCK = Clock.fixed( Instant.parse( "2026-12-22T10:00:00Z" ), ZoneOffset.UTC );

  @TempDir
  Path dir;

  Path system;
  Path plugins;
  String running;
  String stdout;
  String stderr;
  boolean terminal;
  String typed = "";

  @BeforeEach
  void folders() throws Exception {
    system = dir.resolve( "pentaho-server/pentaho-solutions/system" );
    Files.createDirectories( system );
    plugins = dir.resolve( "data-integration/plugins" );
    Files.createDirectories( plugins );
    Files.createDirectories( dir.resolve( "pkgs" ) );
    provides( system, "1.0.0" );
  }

  /** What the server build writes (CWBA-554). */
  static void provides( Path system, String helix ) throws Exception {
    Files.createDirectories( system.resolve( Layout.ROOT ) );
    Files.writeString( system.resolve( Layout.ROOT ).resolve( "provides.json" ), "{\"schema\":1,\"product\":"
      + "\"helix-server\",\"helix\":\"" + helix + "\",\"platform\":\"11.1.0.0\",\"kettle\":\"11.1.0.0\","
      + "\"libraries\":[]}" );
  }

  int run( String... args ) {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    ByteArrayOutputStream e = new ByteArrayOutputStream();
    Main m = new Main( new PrintStream( o, true, StandardCharsets.UTF_8 ), new PrintStream( e, true,
      StandardCharsets.UTF_8 ), CLOCK, home -> Optional.ofNullable( running ), terminal,
      new BufferedReader( new StringReader( typed ) ) );
    int code = m.run( args );
    stdout = o.toString( StandardCharsets.UTF_8 );
    stderr = e.toString( StandardCharsets.UTF_8 );
    return code;
  }

  JsonNode json( String... args ) throws Exception {
    String[] all = new String[ args.length + 1 ];
    System.arraycopy( args, 0, all, 0, args.length );
    all[ args.length ] = "--json";
    int code = run( all );
    JsonNode j = new ObjectMapper().readTree( stdout );
    assertEquals( code, j.path( "exitCode" ).asInt() );
    return j;
  }

  void allowUnsigned( Path base ) throws Exception {
    Files.createDirectories( base.resolve( Layout.ROOT ) );
    Files.writeString( base.resolve( Layout.ROOT ).resolve( Installation.SETTINGS ), "allow-unsigned=true\n" );
  }

  Path write( TestPackages p, String id, String version ) throws Exception {
    return p.write( dir.resolve( "pkgs" ), id + "-" + version + ".hpk" );
  }

  Path serverPkg( String id, String version, String extra ) throws Exception {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\"}" + extra + "}" );
    p.text( "server/plugin.xml", "<plugin/>" );
    p.text( "server/version.txt", version );
    p.text( "sbom.json", "{}" );
    return write( p, id, version );
  }

  Path pdiPkg( String id, String version, String lines, KeyPair signer ) throws Exception {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"pdi\",\"license\":\"plugin.x\","
      + "\"requires\":{\"kettle\":[" + lines + "]}}" );
    p.text( "pdi/" + id + ".jar", "jar " + version );
    p.text( "sbom.json", "{}" );
    if ( signer != null ) {
      Signature s = Signature.getInstance( "SHA256withECDSA" );
      s.initSign( signer.getPrivate() );
      s.update( p.sumsText().getBytes( StandardCharsets.UTF_8 ) );
      p.files.put( "SHA256SUMS.sig", Base64.getEncoder().encode( s.sign() ) );
    }
    return write( p, id, version );
  }

  static KeyPair key() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance( "EC" );
    g.initialize( new ECGenParameterSpec( "secp256r1" ) );
    return g.generateKeyPair();
  }

  void trust( Path base, String id, KeyPair k ) throws Exception {
    Files.createDirectories( base.resolve( Layout.ROOT ) );
    Files.writeString( base.resolve( Layout.ROOT ).resolve( Installation.TRUSTED_KEYS ), "{\"version\":1,\"keys\":[{"
      + "\"id\":\"" + id + "\",\"status\":\"active\",\"publicKey\":\""
      + Base64.getEncoder().encodeToString( k.getPublic().getEncoded() ) + "\"}]}" );
  }

  /** data-integration/lib/<name>, an empty jar with Implementation-Upstream when given. */
  void kettleCore( String name, String upstream ) throws Exception {
    Path lib = plugins.getParent().resolve( "lib" );
    Files.createDirectories( lib );
    Manifest mf = new Manifest();
    mf.getMainAttributes().put( Attributes.Name.MANIFEST_VERSION, "1.0" );
    if ( upstream != null ) {
      mf.getMainAttributes().putValue( "Implementation-Upstream", upstream );
    }
    try ( OutputStream o = Files.newOutputStream( lib.resolve( name ) );
          JarOutputStream j = new JarOutputStream( o, mf ) ) {
      j.flush();
    }
  }

  @Test
  void planShowsWhatAWantedStateFileWouldChange() throws Exception {
    allowUnsigned( system );
    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "install",
      serverPkg( "demo", "1.0.0", "" ).toString(), "--yes" ) );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    Files.createDirectories( system.resolve( "cda" ) );
    serverPkg( "demo", "1.1.0", "" );
    serverPkg( "extra", "2.0.0", "" );
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "packages: pkgs\nplugins:\n  demo: 1.1.x\n  extra: ^2.0.0\n  cda: '*'\n" );
    JsonNode j = json( "--server", system.toString(), "plan", yaml.toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "[\"keep cda\",\"upgrade demo\",\"install extra\"]", stepsOf( j ) );
    assertFalse( Files.exists( system.resolve( Layout.ROOT ).resolve( "pending/demo.json" ) ), "plan changes nothing" );

    Files.writeString( yaml, "packages: pkgs\nplugins:\n  demo: 1.0.x\n  missing: '*'\n" );
    j = json( "--server", system.toString(), "plan", yaml.toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt() );
    assertEquals( "[\"keep demo\",\"problem missing\"]", stepsOf( j ) );

    Files.writeString( yaml, "plugins:\n  demo: 1.0.0\n" );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", system.toString(), "plan", yaml.toString() ) );
    Files.writeString( yaml, "plugin:\n  demo: 1.0.0\n" );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "plan", yaml.toString() ) );
    assertTrue( stderr.contains( "unknown key 'plugin'" ), stderr );
  }

  /** A signed PDI package whose jar was changed after signing: its SHA256SUMS and signature are the original ones. */
  Path tamperedPdiPkg( String id, String version, KeyPair signer ) throws Exception {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"pdi\",\"license\":\"plugin.x\","
      + "\"requires\":{\"kettle\":[\"10.1\"]}}" );
    p.text( "pdi/" + id + ".jar", "jar " + version );
    p.text( "sbom.json", "{}" );
    Signature s = Signature.getInstance( "SHA256withECDSA" );
    s.initSign( signer.getPrivate() );
    s.update( p.sumsText().getBytes( StandardCharsets.UTF_8 ) );
    p.files.put( "SHA256SUMS.sig", Base64.getEncoder().encode( s.sign() ) );
    p.sums = p.sumsText();
    p.text( "pdi/" + id + ".jar", "something else" );
    return write( p, id, version );
  }

  @Test
  void pdiPlansAndAppliesAWantedStateFileWithTheChecksOfAnInstall() throws Exception {
    KeyPair k = key();
    trust( plugins, "k1", k );
    kettleCore( "kettle-core-10.1.0.0-1.jar", null );
    pdiPkg( "good", "1.0.0", "\"10.1\"", k );
    pdiPkg( "nosig", "1.0.0", "\"10.1\"", null );
    pdiPkg( "other", "1.0.0", "\"10.1\"", key() ); // signed, but not by a trusted key
    tamperedPdiPkg( "changed", "1.0.0", k );
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "packages: pkgs\nplugins:\n  good: ^1.0.0\n  nosig: ^1.0.0\n  other: ^1.0.0\n"
      + "  changed: ^1.0.0\n" );

    JsonNode j = json( "--pdi", plugins.toString(), "plan", yaml.toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "[\"problem changed\",\"install good\",\"problem nosig\",\"problem other\"]", stepsOf( j ) );
    for ( JsonNode st : j.path( "steps" ) ) {
      if ( st.path( "kind" ).asText().equals( "problem" ) ) {
        assertTrue( st.path( "message" ).asText().startsWith( "refused: " ), st.toString() );
      }
    }
    assertFalse( Files.exists( plugins.resolve( Layout.ROOT ).resolve( "pending" ).resolve( "good.json" ) ),
      "plan changes nothing" );

    j = json( "--pdi", plugins.toString(), "apply", yaml.toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "jar 1.0.0", Files.readString( plugins.resolve( "good/good.jar" ) ) );
    assertFalse( Files.exists( plugins.resolve( "nosig" ) ) );
    assertFalse( Files.exists( plugins.resolve( "other" ) ) );
    assertFalse( Files.exists( plugins.resolve( "changed" ) ) );

    // allow-unsigned lets an unsigned package through, never a changed one or an untrusted signature
    allowUnsigned( plugins );
    j = json( "--pdi", plugins.toString(), "plan", yaml.toString() );
    assertEquals( "[\"problem changed\",\"keep good\",\"install nosig\",\"problem other\"]", stepsOf( j ) );
  }

  @Test
  void pdiApplyOfAWantedStateFileIsRefusedWhileKettleRuns() throws Exception {
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "plugins: {}\n" );
    running = "Carte (pid 42)";
    assertEquals( Main.SAFETY, run( "--pdi", plugins.toString(), "apply", yaml.toString() ) );
    running = null;
    assertEquals( Main.ERROR, run( "--server", system.toString(), "apply", yaml.toString() ) );
    assertTrue( stderr.contains( "for PDI and Carte machines" ), stderr );
  }

  @Test
  void serverPlanRefusesAnUnsignedPackage() throws Exception {
    serverPkg( "demo", "1.0.0", "" );
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "packages: pkgs\nplugins:\n  demo: ^1.0.0\n" );
    JsonNode j = json( "--server", system.toString(), "plan", yaml.toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "[\"problem demo\"]", stepsOf( j ) );
  }

  @Test
  void aBundleMadeHereInstallsWithoutThePackagesFolder() throws Exception {
    serverPkg( "demo", "1.0.0", "" );
    serverPkg( "demo", "1.1.0", "" );
    serverPkg( "extra", "2.0.0", "" );
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "packages: pkgs\nplugins:\n  demo: 1.0.x\n  extra: ^2.0.0\n" );
    Path zip = dir.resolve( "bundle.zip" );
    JsonNode j = json( "bundle", "--for", yaml.toString(), "--out", zip.toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), j.toString() );
    try ( java.util.zip.ZipFile z = new java.util.zip.ZipFile( zip.toFile() ) ) {
      assertTrue( z.getEntry( "packages/demo-1.0.0.hpk" ) != null );
      assertTrue( z.getEntry( "packages/demo-1.1.0.hpk" ) == null, "only the newest in range" );
      assertTrue( new String( z.getInputStream( z.getEntry( "plugins.yaml" ) ).readAllBytes(), StandardCharsets.UTF_8 )
        .startsWith( "packages: packages\n" ) );
    }
    try ( var files = Files.list( dir.resolve( "pkgs" ) ) ) {
      for ( Path f : files.toList() ) {
        Files.delete( f );
      }
    }

    allowUnsigned( system );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "install", "--bundle", zip.toString() ) );
    assertTrue( stderr.contains( "--yes" ), stderr );
    j = json( "--server", system.toString(), "install", "--bundle", zip.toString(), "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( 2, j.path( "staged" ).size() );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", system.toString(), "install", "--bundle", zip.toString(),
      "--yes" ) );
  }

  @Test
  void aBundleIsRefusedWhenAPackageIsMissingOrTheBundleWasChanged() throws Exception {
    serverPkg( "demo", "1.0.0", "" );
    Path yaml = dir.resolve( "plugins.yaml" );
    Files.writeString( yaml, "packages: pkgs\nplugins:\n  demo: 1.0.x\n  missing: '*'\n" );
    Path zip = dir.resolve( "bundle.zip" );
    assertEquals( Main.REQUIREMENT, run( "bundle", "--for", yaml.toString(), "--out", zip.toString() ) );
    assertFalse( Files.exists( zip ) );
    assertTrue( stderr.contains( "missing" ), stderr );

    Files.writeString( yaml, "packages: pkgs\nplugins:\n  demo: 1.0.x\n" );
    assertEquals( Main.DONE, run( "bundle", "--for", yaml.toString(), "--out", zip.toString() ) );
    allowUnsigned( system );
    for ( String[] change : new String[][] { { "packages/demo-1.0.0.hpk", "changed" },
      { "../escape.txt", "x" }, { "packages/other-1.0.0.hpk", "not listed" } } ) {
      Path bad = dir.resolve( "bad.zip" );
      try ( java.util.zip.ZipFile in = new java.util.zip.ZipFile( zip.toFile() );
            java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream( Files.newOutputStream( bad ) ) ) {
        for ( java.util.zip.ZipEntry e : java.util.Collections.list( in.entries() ) ) {
          if ( e.getName().equals( change[ 0 ] ) ) {
            continue;
          }
          out.putNextEntry( new java.util.zip.ZipEntry( e.getName() ) );
          out.write( in.getInputStream( e ).readAllBytes() );
          out.closeEntry();
        }
        out.putNextEntry( new java.util.zip.ZipEntry( change[ 0 ] ) );
        out.write( change[ 1 ].getBytes( StandardCharsets.UTF_8 ) );
        out.closeEntry();
      }
      assertEquals( Main.SIGNATURE, run( "--server", system.toString(), "install", "--bundle", bad.toString(),
        "--yes" ), change[ 0 ] );
      assertFalse( Files.exists( system.resolve( Layout.ROOT ).resolve( "pending/demo.json" ) ) );
    }
    assertFalse( Files.exists( dir.resolve( "escape.txt" ) ) );
  }

  static String stepsOf( JsonNode j ) {
    StringBuilder b = new StringBuilder( "[" );
    for ( JsonNode s : j.path( "steps" ) ) {
      b.append( b.length() > 1 ? "," : "" ).append( '"' ).append( s.path( "kind" ).asText() ).append( ' ' )
        .append( s.path( "id" ).asText() ).append( '"' );
    }
    return b.append( "]" ).toString();
  }

  @Test
  void usageAndBadArguments() {
    assertEquals( Main.ERROR, run() );
    assertEquals( Main.DONE, run( "--help" ) );
    assertTrue( stdout.contains( "exit codes" ) );
    assertEquals( Main.ERROR, run( "list" ) );
    assertTrue( stderr.contains( "--server" ), stderr );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "--pdi", plugins.toString(), "list" ) );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "frobnicate" ) );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "--bogus", "list" ) );
    assertEquals( Main.ERROR, run( "--pdi", plugins.toString(), "--kettle-line", "ten", "list" ) );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "install", "demo@1.0.0" ) );
    assertTrue( stderr.contains( "catalog" ), stderr );
    assertEquals( Main.ERROR, run( "--server", dir.resolve( "nope" ).toString(), "list" ) );
  }

  @Test
  void unsignedPackagesAreRefusedUnlessTheSettingsFileAllowsThem() throws Exception {
    Path f = serverPkg( "demo", "1.0.0", "" );
    JsonNode j = json( "--server", system.toString(), "install", f.toString(), "--yes" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt() );
    assertEquals( "UNSIGNED", j.path( "refusals" ).get( 0 ).path( "reason" ).asText() );
    assertFalse( Files.exists( system.resolve( Layout.ROOT ).resolve( "pending" ) ) );

    allowUnsigned( system );
    j = json( "--server", system.toString(), "install", "--file", f.toString(), "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), j.toString() );
    assertTrue( j.path( "warnings" ).toString().contains( "not signed" ) );
  }

  @Test
  void serverInstallApplyListUpgradeRollback() throws Exception {
    allowUnsigned( system );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", system.toString(), "plan" ) );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", system.toString(), "apply" ) );
    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "install",
      serverPkg( "demo", "1.0.0", "" ).toString(), "--yes" ) );
    JsonNode plan = json( "--server", system.toString(), "plan" );
    assertEquals( Main.DONE, plan.path( "exitCode" ).asInt() );
    assertEquals( "install", plan.path( "pending" ).get( 0 ).path( "action" ).asText() );
    assertTrue( plan.path( "pending" ).get( 0 ).path( "stagedBy" ).asText().startsWith( "os:" ) );

    running = "process 42, java";
    assertEquals( Main.SAFETY, run( "--server", system.toString(), "apply" ) );
    assertTrue( stderr.contains( "Stop it first" ), stderr );
    running = null;

    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertTrue( stdout.contains( "applied: install demo 1.0.0" ), stdout );
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );

    Files.createDirectories( system.resolve( "cdf" ) );
    JsonNode list = json( "--server", system.toString(), "list" );
    assertEquals( "cdf", list.path( "plugins" ).get( 0 ).path( "folder" ).asText() );
    assertFalse( list.path( "plugins" ).get( 0 ).path( "managed" ).asBoolean() );
    assertEquals( "1.0.0", list.path( "plugins" ).get( 1 ).path( "version" ).asText() );
    // the manifest's license id, for the designer's Plugin Manager window (CWDI-363)
    assertEquals( "none", list.path( "plugins" ).get( 1 ).path( "license" ).asText() );
    assertTrue( list.path( "plugins" ).get( 0 ).path( "license" ).isMissingNode(), "a folder it didn't install has none" );

    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "upgrade",
      serverPkg( "demo", "1.1.0", "" ).toString(), "--yes" ) );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertEquals( "1.1.0", Files.readString( system.resolve( "demo/version.txt" ) ) );

    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "rollback", "demo", "--yes" ) );
    assertEquals( Main.DONE, run( "--server", system.toString(), "cancel", "demo" ) );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", system.toString(), "cancel", "demo" ) );
    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "rollback", "demo", "--yes" ) );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertEquals( "1.0.0", Files.readString( system.resolve( "demo/version.txt" ) ) );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", system.toString(), "status" ) );
  }

  @Test
  void requirementsRefuseWithExitCode4() throws Exception {
    allowUnsigned( system );
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"needy\",\"name\":\"needy\",\"version\":\"1.0.0\","
      + "\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\",\"requires\":{\"helix\":\"*\","
      + "\"plugins\":[{\"id\":\"base\",\"version\":\"^1.0.0\"}]}}" );
    p.text( "server/plugin.xml", "<plugin/>" );
    p.text( "sbom.json", "{}" );
    JsonNode j = json( "--server", system.toString(), "verify", write( p, "needy", "1.0.0" ).toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "MISSING_PLUGIN", j.path( "refusals" ).get( 0 ).path( "reason" ).asText() );
  }

  @Test
  void questionsNeedATerminalOrYes() throws Exception {
    allowUnsigned( system );
    run( "--server", system.toString(), "install", serverPkg( "demo", "1.0.0", "" ).toString(), "--yes" );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "remove", "demo" ) );
    assertTrue( stderr.contains( "--yes" ), stderr );
    terminal = true;
    typed = "n\n";
    assertEquals( Main.ERROR, run( "--server", system.toString(), "remove", "demo" ) );
    typed = "wrong\n";
    assertEquals( Main.ERROR, run( "--server", system.toString(), "remove", "demo", "--remove-data" ) );
    typed = "demo\n";
    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "remove", "demo", "--remove-data" ) );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertFalse( Files.exists( system.resolve( "demo" ) ) );
  }

  @Test
  void theSignInPluginIsRefusedBySafetyRule() throws Exception {
    allowUnsigned( system );
    run( "--server", system.toString(), "install", serverPkg( "helix-sso", "1.0.0", ",\"safety\":[\"sign-in\"]" )
      .toString(), "--yes" );
    assertEquals( Main.DONE, run( "--server", system.toString(), "apply" ) );
    assertEquals( Main.SAFETY, run( "--server", system.toString(), "remove", "helix-sso", "--yes" ) );
    assertEquals( Main.SAFETY, run( "--server", system.toString(), "upgrade", serverPkg( "helix-sso", "1.1.0",
      ",\"safety\":[\"sign-in\"]" ).toString(), "--yes" ) );
    assertEquals( Main.SAFETY, run( "--server", system.toString(), "rollback", "helix-sso", "--yes" ) );
    assertTrue( Files.exists( system.resolve( "helix-sso" ) ) );
  }

  @Test
  void pdiChecksTheKettleLineAndSignatures() throws Exception {
    KeyPair k = key();
    trust( plugins, "test-key", k );
    kettleCore( "kettle-core-2.1.0.jar", "10.1" );

    JsonNode j = json( "--pdi", plugins.toString(), "install", pdiPkg( "cdc-plugin", "1.0.0", "\"11.1\"", k )
      .toString(), "--yes" );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "KETTLE_LINE", j.path( "refusals" ).get( 0 ).path( "reason" ).asText() );

    j = json( "--pdi", plugins.toString(), "install", pdiPkg( "cdc-plugin", "1.0.1", "\"9.4\",\"10.1\"", k )
      .toString(), "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), j.toString() );
    assertEquals( "test-key", j.path( "signedBy" ).asText() );
    assertEquals( Main.DONE, run( "--pdi", plugins.toString(), "apply" ) );
    assertEquals( "jar 1.0.1", Files.readString( plugins.resolve( "cdc-plugin/cdc-plugin.jar" ) ) );
    assertTrue( Files.exists( plugins.resolve( Layout.ROOT ).resolve( Layout.KETTLE_IGNORE ) ) );

    // signed by a key that is not trusted
    j = json( "--pdi", plugins.toString(), "upgrade", pdiPkg( "cdc-plugin", "1.1.0", "\"10.1\"", key() ).toString(),
      "--yes" );
    assertEquals( Main.SIGNATURE, j.path( "exitCode" ).asInt() );
    assertEquals( "SIGNATURE", j.path( "refusals" ).get( 0 ).path( "reason" ).asText() );

    // --kettle-line wins over the jar
    j = json( "--pdi", plugins.toString(), "--kettle-line", "11.1", "verify", pdiPkg( "other", "1.0.0", "\"11.1\"",
      k ).toString() );
    assertEquals( Main.DONE, j.path( "exitCode" ).asInt(), j.toString() );
  }

  @Test
  void kettleLineFromTheJarName() throws Exception {
    kettleCore( "kettle-core-9.4.0.0-343.jar", null );
    assertEquals( Optional.of( "9.4" ), Installation.pdi( plugins, null ).kettleLine() );
  }

  /** A plugin that ships with the server: its folder in system/ with its own manifest (the reporting runtime). */
  void builtIn( String id, String version ) throws Exception {
    Path d = system.resolve( id );
    Files.createDirectories( d );
    Files.writeString( d.resolve( "plugin.xml" ), "<plugin/>" );
    Files.writeString( d.resolve( "helix-plugin.json" ), "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\""
      + id + "\",\"version\":\"" + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\"}}" );
  }

  @Test
  void aPluginThatShipsWithTheServerSatisfiesARequirement() throws Exception {
    allowUnsigned( system );
    builtIn( "reporting", "11.1.0" );
    Path pkg = serverPkgRequiring( "studio-reporting", "0.3.0", "reporting", ">=11.1.0" );
    JsonNode j = json( "--server", system.toString(), "install", pkg.toString(), "--yes" );
    assertEquals( Main.RESTART_NEEDED, j.path( "exitCode" ).asInt(), j.toString() );
  }

  @Test
  void withoutTheBuiltInPluginTheRequirementIsRefused() throws Exception {
    allowUnsigned( system );
    Path pkg = serverPkgRequiring( "studio-reporting", "0.3.0", "reporting", ">=11.1.0" );
    JsonNode j = json( "--server", system.toString(), "install", pkg.toString(), "--yes" );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt() );
    assertTrue( j.path( "refusals" ).toString().contains( "needs the plugin reporting" ), j.toString() );
  }

  @Test
  void aBuiltInPluginTurnedOffOrTooOldDoesNotCount() throws Exception {
    allowUnsigned( system );
    builtIn( "reporting", "11.0.0" );
    Path pkg = serverPkgRequiring( "studio-reporting", "0.3.0", "reporting", ">=11.1.0" );
    JsonNode old = json( "--server", system.toString(), "install", pkg.toString(), "--yes" );
    assertEquals( Main.REQUIREMENT, old.path( "exitCode" ).asInt() );
    assertTrue( old.path( "refusals" ).toString().contains( "11.0.0 is installed" ), old.toString() );

    builtIn( "reporting", "11.1.0" );
    Files.writeString( system.resolve( "reporting" ).resolve( ".helix-disabled" ), "" );
    JsonNode off = json( "--server", system.toString(), "install", pkg.toString(), "--yes" );
    assertEquals( Main.REQUIREMENT, off.path( "exitCode" ).asInt() );
    assertTrue( off.path( "refusals" ).toString().contains( "which is not installed" ), off.toString() );
  }

  @Test
  void aManifestInAnotherPluginsFolderDoesNotCount() throws Exception {
    allowUnsigned( system );
    builtIn( "reporting", "11.1.0" );
    Files.move( system.resolve( "reporting" ), system.resolve( "other-folder" ) );
    Path pkg = serverPkgRequiring( "studio-reporting", "0.3.0", "reporting", ">=11.1.0" );
    JsonNode j = json( "--server", system.toString(), "install", pkg.toString(), "--yes" );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt() );
  }

  Path serverPkgRequiring( String id, String version, String needId, String needVersion ) throws Exception {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"server\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\",\"plugins\":[{\"id\":\"" + needId + "\",\"version\":\""
      + needVersion + "\"}]}}" );
    p.text( "server/plugin.xml", "<plugin/>" );
    p.text( "server/version.txt", version );
    p.text( "sbom.json", "{}" );
    return write( p, id, version );
  }

  @Test
  void aServerWithoutProvidesJsonRefusesInstalls() throws Exception {
    allowUnsigned( system );
    Files.delete( system.resolve( Layout.ROOT ).resolve( "provides.json" ) );
    JsonNode j = json( "--server", system.toString(), "install", serverPkg( "demo", "1.0.0", "" ).toString(),
      "--yes" );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt() );
    assertTrue( j.path( "refusals" ).toString().contains( "provides.json" ), j.toString() );
  }

  @Test
  void aHelixTooOldIsRefused() throws Exception {
    allowUnsigned( system );
    provides( system, "0.9.0" );
    JsonNode j = json( "--server", system.toString(), "verify", serverPkg( "demo", "1.0.0", "" ).toString() );
    assertEquals( "HELIX_VERSION", j.path( "refusals" ).get( 0 ).path( "reason" ).asText() );
  }

  @Test
  void aServerPackageIsNotForPdi() throws Exception {
    allowUnsigned( plugins );
    kettleCore( "kettle-core-10.1.0.0-SNAPSHOT.jar", null );
    JsonNode j = json( "--pdi", plugins.toString(), "verify", serverPkg( "demo", "1.0.0", "" ).toString() );
    assertEquals( Main.REQUIREMENT, j.path( "exitCode" ).asInt(), j.toString() );
  }

  /** A {@code both} package: a server part and PDI steps. */
  Path bothPkg( String id, String version ) throws Exception {
    TestPackages p = new TestPackages();
    p.text( "helix-plugin.json", "{\"manifestVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\""
      + version + "\",\"vendor\":\"Test\",\"kind\":\"both\",\"license\":\"none\","
      + "\"requires\":{\"helix\":\">=1.0.0 <2.0.0\",\"kettle\":[\"11.1\"]}}" );
    p.text( "server/plugin.xml", "<plugin/>" );
    p.text( "server/version.txt", version );
    p.text( "pdi/" + id + ".jar", "jar " + version );
    p.text( "sbom.json", "{}" );
    return write( p, id, version );
  }

  @Test
  void aServerTakesBothPartsOfAPackage() throws Exception {
    allowUnsigned( system );
    Path kettle = system.resolve( "kettle/plugins" );
    String srv = system.toString();
    JsonNode v = json( "--server", srv, "verify", bothPkg( "cdc", "1.0.0" ).toString() );
    assertEquals( Main.DONE, v.path( "exitCode" ).asInt(), v.toString() );
    assertEquals( "[\"server\",\"pdi\"]", v.path( "parts" ).toString() );

    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "install", bothPkg( "cdc", "1.0.0" ).toString(),
      "--yes" ) );
    JsonNode st = json( "--server", srv, "status" );
    assertEquals( 1, st.path( "pending" ).size(), st.toString() );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertEquals( "1.0.0", Files.readString( system.resolve( "cdc/version.txt" ) ) );
    assertEquals( "jar 1.0.0", Files.readString( kettle.resolve( "cdc/cdc.jar" ) ) );
    assertTrue( Files.exists( kettle.resolve( Layout.ROOT ).resolve( Layout.KETTLE_IGNORE ) ) );

    JsonNode list = json( "--server", srv, "list" );
    JsonNode cdc = null;
    for ( JsonNode n : list.path( "plugins" ) ) {
      cdc = "cdc".equals( n.path( "id" ).asText() ) ? n : cdc;
    }
    assertEquals( "[\"server\",\"pdi\"]", cdc.path( "parts" ).toString(), list.toString() );

    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "upgrade", bothPkg( "cdc", "1.1.0" ).toString(),
      "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertEquals( "jar 1.1.0", Files.readString( kettle.resolve( "cdc/cdc.jar" ) ) );

    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "rollback", "cdc", "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "cancel", "cdc" ) );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", srv, "status" ) );
    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "rollback", "cdc", "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertEquals( "1.0.0", Files.readString( system.resolve( "cdc/version.txt" ) ) );
    assertEquals( "jar 1.0.0", Files.readString( kettle.resolve( "cdc/cdc.jar" ) ) );

    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "remove", "cdc", "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertFalse( Files.exists( system.resolve( "cdc" ) ) );
    assertFalse( Files.exists( kettle.resolve( "cdc" ) ) );
  }

  @Test
  void afterAFailedApplyStatusSaysNothingIsWaiting() throws Exception {
    // CWDI-416: status said an apply was cut off, with exit 0
    allowUnsigned( system );
    String srv = system.toString();
    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "install", pdiPkg( "steps", "1.0.0", "\"11.1\"", null )
      .toString(), "--yes" ) );
    Files.createDirectories( system.resolve( "kettle/plugins/steps" ) ); // a folder in the way
    assertEquals( Main.ERROR, run( "--server", srv, "apply" ) );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", srv, "status" ) );
    JsonNode st = json( "--server", srv, "status" );
    assertFalse( st.path( "unfinishedApply" ).asBoolean(), st.toString() );
    assertEquals( 1, st.path( "failed" ).size(), st.toString() );
  }

  @Test
  void aPdiOnlyPackageGoesIntoTheServersKettlePlugins() throws Exception {
    allowUnsigned( system );
    Path kettle = system.resolve( "kettle/plugins" );
    String srv = system.toString();
    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "install", pdiPkg( "steps", "1.0.0", "\"11.1\"", null )
      .toString(), "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertEquals( "jar 1.0.0", Files.readString( kettle.resolve( "steps/steps.jar" ) ) );
    assertFalse( Files.exists( system.resolve( "steps" ) ) );

    JsonNode list = json( "--server", srv, "list" );
    assertTrue( list.toString().contains( "\"folder\":\"kettle/plugins/steps\"" ), list.toString() );

    // Kettle's own plugins in that folder are not the manager's: not listed, not removable
    Files.createDirectories( kettle.resolve( "kettle-json-plugin" ) );
    assertFalse( json( "--server", srv, "list" ).toString().contains( "kettle-json-plugin" ) );

    // a second part that refuses takes back the first: the server part of this both package stages, the pdi part
    // clashes with the installed steps, and nothing is left waiting
    JsonNode j = json( "--server", srv, "install", bothPkg( "steps", "2.0.0" ).toString(), "--yes" );
    assertEquals( "CLASH", j.path( "refusals" ).get( 0 ).path( "reason" ).asText(), j.toString() );
    assertEquals( Main.NOTHING_TO_DO, run( "--server", srv, "status" ) );

    // an upgrade adds the server part the installed version did not have
    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "upgrade", bothPkg( "steps", "2.0.0" ).toString(),
      "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertEquals( "2.0.0", Files.readString( system.resolve( "steps/version.txt" ) ) );
    assertEquals( "jar 2.0.0", Files.readString( kettle.resolve( "steps/steps.jar" ) ) );

    assertEquals( Main.RESTART_NEEDED, run( "--server", srv, "remove", "steps", "--yes" ) );
    assertEquals( Main.DONE, run( "--server", srv, "apply" ) );
    assertFalse( Files.exists( kettle.resolve( "steps" ) ) );
    assertTrue( Files.exists( kettle.resolve( "kettle-json-plugin" ) ) );
  }

  // ---- driver (CWBA-772)

  Path customerConnector() throws Exception {
    Path folder = Files.createDirectories( system.resolve( "connector-vendor/connectors/vendor" ) );
    Files.writeString( folder.resolve( "connector.json" ), """
      {"descriptorVersion":1,"id":"vendor","name":"Vendor DB","category":"database","kind":"jdbc",
       "jdbc":{"driverClass":"com.vendor.Driver","urlTemplate":"jdbc:vendor:{db}","urlPrefixes":["jdbc:vendor:"]},
       "driver":{"source":"customer","files":["vendordb-*.jar"],"accepted":{"versions":">=2.0.0 <4.0.0"},
                 "name":"Vendor JDBC","className":"com.vendor.Driver","licence":"Vendor Licence 1.0",
                 "downloadUrl":"https://vendor.example.com/jdbc"},
       "properties":[{"name":"db","label":"Database","type":"string"}],
       "capabilities":["read"]}
      """ );
    return folder;
  }

  Path vendorJar( String name, String version ) throws Exception {
    Path to = Files.createDirectories( dir.resolve( "downloads" ) ).resolve( name );
    java.util.jar.Manifest m = new java.util.jar.Manifest();
    m.getMainAttributes().put( java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0" );
    m.getMainAttributes().put( java.util.jar.Attributes.Name.IMPLEMENTATION_VERSION, version );
    try ( var o = Files.newOutputStream( to ); var j = new java.util.jar.JarOutputStream( o, m ) ) {
      j.putNextEntry( new java.util.jar.JarEntry( "com/vendor/Driver.class" ) );
      j.write( new byte[] { 1, 2, 3 } );
      j.closeEntry();
    }
    return to;
  }

  @Test
  void driverAddListReplaceAndRemoveOnAServerWithoutTheConsole() throws Exception {
    customerConnector();
    JsonNode list = json( "--server", system.toString(), "driver", "list" );
    assertEquals( "driver needed", list.path( "connectors" ).get( 0 ).path( "state" ).asText() );
    assertEquals( "Vendor JDBC", list.path( "connectors" ).get( 0 ).path( "driver" ).asText() );

    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "driver", "add", "vendor",
      vendorJar( "vendordb-2.4.jar", "2.4.0" ).toString() ) );
    assertTrue( stdout.contains( "Added vendordb-2.4.jar for vendor (version 2.4.0)" ), stdout );
    Path folder = system.resolve( "connector-drivers/vendor" );
    assertTrue( Files.exists( folder.resolve( "vendordb-2.4.jar" ) ) );

    list = json( "--server", system.toString(), "driver", "list" );
    JsonNode c = list.path( "connectors" ).get( 0 );
    assertEquals( "ready", c.path( "state" ).asText() );
    assertEquals( "os:" + System.getProperty( "user.name" ), c.path( "files" ).get( 0 ).path( "installedBy" ).asText() );
    assertEquals( "Vendor Licence 1.0", c.path( "files" ).get( 0 ).path( "licence" ).asText() );
    assertEquals( "cli", c.path( "files" ).get( 0 ).path( "source" ).asText() );

    assertEquals( Main.SIGNATURE, run( "--server", system.toString(), "driver", "add", "vendor",
      vendorJar( "vendordb-1.9.jar", "1.9" ).toString() ) );
    assertTrue( stderr.contains( "version 1.9 is not one the connector accepts" ), stderr );

    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "driver", "replace", "vendor",
      vendorJar( "vendordb-3.0.jar", "3.0.0" ).toString() ) );
    assertTrue( Files.exists( folder.resolve( ".staged/vendordb-3.0.jar" ) ) );
    assertEquals( Main.RESTART_NEEDED, run( "--server", system.toString(), "driver", "remove", "vendor",
      "vendordb-2.4.jar" ) );
    assertTrue( Files.notExists( folder.resolve( "vendordb-2.4.jar" ) ) );
    String history = Files.readString( system.resolve( "connector-drivers/.history.log" ) );
    assertTrue( history.contains( "connector driver added: connector=vendor file=vendordb-2.4.jar" ), history );
    assertTrue( history.contains( "connector driver refused: connector=vendor file=vendordb-1.9.jar" ), history );
    assertTrue( history.contains( "connector driver staged: connector=vendor file=vendordb-3.0.jar" ), history );
    assertTrue( history.contains( "connector driver removed: connector=vendor file=vendordb-2.4.jar" ), history );
    assertEquals( Main.ERROR, run( "--server", system.toString(), "driver", "add", "nothing",
      vendorJar( "vendordb-2.5.jar", "2.5.0" ).toString() ) );
  }
}
