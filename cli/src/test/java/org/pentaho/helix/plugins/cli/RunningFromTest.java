/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** CWBA-756: the command, and the script and shell that started it, don't count as a process running from the server. */
class RunningFromTest {

  @TempDir
  Path dir;

  @Test
  void onlyAJavaProcessNamingTheFolderCountsAndTheCommandsOwnProcessesAreLeftOut() {
    Path home = dir.resolve( "pentaho-server" );
    String h = home.toAbsolutePath().normalize().toString();
    ProcessHandle wrapper = new Fake( 10, "/bin/bash", "/bin/bash " + h + "/helix-plugins.sh apply" );
    ProcessHandle self = new Fake( 11, "/opt/jdk/bin/java", "/opt/jdk/bin/java -jar " + h + "/plugin-manager/lib/helix-plugins.jar --server "
      + h + "/pentaho-solutions/system apply" );
    ProcessHandle editor = new Fake( 12, "/usr/bin/vim", "/usr/bin/vim " + h + "/start-pentaho.sh" );
    ProcessHandle elsewhere = new Fake( 13, "/opt/jdk/bin/java", "/opt/jdk/bin/java -Dcatalina.base=/srv/other/tomcat" );
    ProcessHandle tomcat = new Fake( 14, "/opt/jdk/bin/java", "/opt/jdk/bin/java -Dcatalina.base=" + h + "/tomcat org.apache.catalina.startup.Bootstrap start" );

    assertEquals( Optional.empty(), Main.runningFrom( home, Stream.of( wrapper, self, editor, elsewhere ), Set.of( 10L, 11L ) ) );
    // the java check alone leaves out the wrapper, even if it weren't an ancestor
    assertEquals( Optional.empty(), Main.runningFrom( home, Stream.of( wrapper, editor ), Set.of() ) );
    assertEquals( Optional.of( "process 14, java" ), Main.runningFrom( home, Stream.of( wrapper, self, tomcat ), Set.of( 10L, 11L ) ) );
    assertEquals( Optional.of( "process 15, java.exe" ), Main.runningFrom( home, Stream.of(
      new Fake( 15, "C:\\jdk\\bin\\java.exe", "C:\\jdk\\bin\\java.exe -Dcatalina.base=" + h + "\\tomcat" ) ), Set.of() ) );
  }

  @Test
  void theAncestorsAreTheCurrentProcessAndThoseThatStartedIt() {
    Set<Long> pids = Main.selfAndAncestors( ProcessHandle.current() );
    assertTrue( pids.contains( ProcessHandle.current().pid() ) );
    ProcessHandle.current().parent().ifPresent( p -> assertTrue( pids.contains( p.pid() ) ) );
  }

  /** The real processes: run through a shell whose command line names the folder, as helix-plugins.sh does. */
  @Test
  @DisabledOnOs( OS.WINDOWS )
  void runThroughAWrapperScriptItFindsOnlyAServerThatRuns() throws Exception {
    Path home = Files.createDirectories( dir.resolve( "server home" ) );
    assertEquals( "none", probe( home ) );

    Path sleeper = dir.resolve( "Sleeper.java" );
    Files.writeString( sleeper, "public class Sleeper { public static void main( String[] a ) throws Exception { Thread.sleep( 120000 ); } }" );
    Process server = new ProcessBuilder( java(), "-Dcatalina.base=" + home.toAbsolutePath().normalize() + "/tomcat", sleeper.toString() )
      .redirectErrorStream( true ).start();
    try {
      String found = "none";
      Instant until = Instant.now().plus( Duration.ofSeconds( 30 ) );
      while ( "none".equals( found ) && Instant.now().isBefore( until ) ) {
        found = probe( home );
      }
      assertEquals( "process " + server.pid() + ", java", found );
    } finally {
      server.destroyForcibly();
      server.waitFor( 30, TimeUnit.SECONDS );
    }
    assertEquals( "none", probe( home ) );
  }

  /** Runs the probe from a shell that stays its parent (the "; true" keeps sh from exec-ing java). */
  private String probe( Path home ) throws IOException, InterruptedException {
    String h = home.toAbsolutePath().normalize().toString();
    String script = "\"$0\" -cp \"$1\" org.pentaho.helix.plugins.cli.RunningFromProbe \"$2\"; true";
    Process p = new ProcessBuilder( "/bin/sh", "-c", script, java(), System.getProperty( "java.class.path" ), h ).redirectErrorStream( false )
      .start();
    CompletableFuture<byte[]> out = CompletableFuture.supplyAsync( () -> {
      try {
        return p.getInputStream().readAllBytes();
      } catch ( IOException e ) {
        throw new IllegalStateException( e );
      }
    } );
    assertTrue( p.waitFor( 60, TimeUnit.SECONDS ), "the probe finished" );
    List<String> lines = new String( out.join(), StandardCharsets.UTF_8 ).lines().toList();
    assertFalse( lines.isEmpty(), "the probe printed" );
    return lines.get( lines.size() - 1 ).trim();
  }

  private static String java() {
    return ProcessHandle.current().info().command().orElse( Path.of( System.getProperty( "java.home" ), "bin", "java" ).toString() );
  }

  /** A process as runningFrom sees it. */
  private static final class Fake implements ProcessHandle {
    private final long pid;
    private final String command;
    private final String commandLine;

    Fake( long pid, String command, String commandLine ) {
      this.pid = pid;
      this.command = command;
      this.commandLine = commandLine;
    }

    @Override
    public long pid() {
      return pid;
    }

    @Override
    public Optional<ProcessHandle> parent() {
      return Optional.empty();
    }

    @Override
    public Stream<ProcessHandle> children() {
      return Stream.empty();
    }

    @Override
    public Stream<ProcessHandle> descendants() {
      return Stream.empty();
    }

    @Override
    public Info info() {
      return new Info() {
        @Override
        public Optional<String> command() {
          return Optional.of( command );
        }

        @Override
        public Optional<String> commandLine() {
          return Optional.of( commandLine );
        }

        @Override
        public Optional<String[]> arguments() {
          return Optional.empty();
        }

        @Override
        public Optional<Instant> startInstant() {
          return Optional.empty();
        }

        @Override
        public Optional<Duration> totalCpuDuration() {
          return Optional.empty();
        }

        @Override
        public Optional<String> user() {
          return Optional.empty();
        }
      };
    }

    @Override
    public CompletableFuture<ProcessHandle> onExit() {
      return new CompletableFuture<>();
    }

    @Override
    public boolean supportsNormalTermination() {
      return false;
    }

    @Override
    public boolean destroy() {
      return false;
    }

    @Override
    public boolean destroyForcibly() {
      return false;
    }

    @Override
    public boolean isAlive() {
      return true;
    }

    @Override
    public int compareTo( ProcessHandle other ) {
      return Long.compare( pid, other.pid() );
    }
  }
}
