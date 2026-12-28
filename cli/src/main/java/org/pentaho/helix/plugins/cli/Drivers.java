/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.cli;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.runtime.CustomerDrivers;
import org.pentaho.helix.plugins.connector.runtime.DriverStore;

/**
 * {@code helix-plugins --server <system> driver ...} (CWBA-772): customer-installed drivers on a server without the
 * console, for example one without internet access. The same checks as the console's upload run here; the jar is only
 * read. Changes take effect at the next start of the server. Each change is appended to
 * {@code connector-drivers/.history.log}.
 */
final class Drivers {

  static final String HISTORY = ".history.log";

  private final Path system;
  private final Clock clock;
  private final String who;

  Drivers( Path system, Clock clock, String who ) {
    this.system = system;
    this.clock = clock;
    this.who = who;
  }

  int run( List<String> words, Main.Report r ) throws IOException, Main.Refused {
    if ( words.size() < 2 ) {
      throw new IllegalArgumentException( "driver needs list, add, replace, rollback or remove" );
    }
    String sub = words.get( 1 );
    Path root = system.resolve( CustomerDrivers.FOLDER );
    DriverStore store = new DriverStore( root, clock );
    switch ( sub ) {
      case "list" -> {
        return list( store, root, r );
      }
      case "add", "replace" -> {
        ConnectorDescriptor d = connector( words, 3, "<connector-id> <driver.jar>" );
        Path jar = Path.of( words.get( 3 ) );
        if ( !Files.isRegularFile( jar ) ) {
          throw new IllegalArgumentException( jar + " is not a file" );
        }
        try {
          DriverStore.Change c = sub.equals( "add" )
            ? store.add( d, jar.getFileName().toString(), jar, who, DriverStore.Source.CLI )
            : store.replace( d, jar.getFileName().toString(), jar, who, DriverStore.Source.CLI );
          history( root, c );
          r.json.put( "change", c.line() );
          r.line( ( sub.equals( "add" ) ? "Added " : "Staged " ) + c.file() + " for " + d.id()
            + ( c.version() == null ? "" : " (version " + c.version() + ")" ) + ". It loads at the next start of the "
            + "server." );
          return Main.RESTART_NEEDED;
        } catch ( DriverStore.RefusedChange e ) {
          history( root, new DriverStore.Change( d.id(), jar.getFileName().toString(), null, null, "refused",
            "reason=\"" + e.getMessage() + "\" source=cli" ) );
          throw new Main.Refused( e.conflict() ? Main.ERROR : Main.SIGNATURE, jar.getFileName() + " is not used: "
            + e.getMessage() );
        }
      }
      case "rollback" -> {
        ConnectorDescriptor d = connector( words, 2, "<connector-id>" );
        try {
          DriverStore.Change c = store.rollback( d, who );
          history( root, c );
          r.line( "Staged: " + d.id() + " goes back to " + c.file() + " at the next start." );
          return Main.RESTART_NEEDED;
        } catch ( DriverStore.RefusedChange e ) {
          throw new Main.Refused( Main.NOTHING_TO_DO, e.getMessage() );
        }
      }
      case "remove" -> {
        ConnectorDescriptor d = connector( words, 3, "<connector-id> <file>" );
        try {
          DriverStore.Change c = store.remove( d, words.get( 3 ) );
          history( root, c );
          r.line( "Removed " + c.file() + " of " + d.id() + ". From the next start its connections show \"Driver "
            + "needed\"; they are kept." );
          return Main.RESTART_NEEDED;
        } catch ( DriverStore.RefusedChange e ) {
          throw new Main.Refused( e.conflict() ? Main.NOTHING_TO_DO : Main.ERROR, e.getMessage() );
        }
      }
      default -> throw new IllegalArgumentException( "unknown driver command " + sub
        + ": list, add, replace, rollback or remove" );
    }
  }

  private int list( DriverStore store, Path root, Main.Report r ) throws IOException {
    ArrayNode arr = r.json.putArray( "connectors" );
    List<ConnectorDescriptor> all = DriverStore.customerConnectors( system );
    if ( all.isEmpty() ) {
      r.line( "No installed connector needs a driver from you." );
      return Main.DONE;
    }
    for ( ConnectorDescriptor d : all ) {
      ConnectorDescriptor.Driver dr = d.driver();
      CustomerDrivers.Found found = CustomerDrivers.find( d, root );
      DriverStore.Record rec = store.record( d.id() );
      ObjectNode o = arr.addObject();
      o.put( "id", d.id() );
      o.put( "name", d.name() );
      o.put( "driver", dr.name() );
      o.put( "className", dr.className() );
      o.put( "licence", dr.licence() );
      o.put( "downloadUrl", dr.downloadUrl() );
      o.put( "accepted", dr.acceptedVersions() == null ? null : dr.acceptedVersions().toString() );
      o.put( "state", found.ready() ? "ready" : "driver needed" );
      o.putPOJO( "files", rec.files().stream().map( DriverStore::json ).toList() );
      o.putPOJO( "staged", store.staged( d.id() ) );
      o.putPOJO( "previous", store.previous( d.id() ) );
      r.line( d.id() + " (" + d.name() + "): " + ( found.ready() ? "ready" : "driver needed" )
        + ( dr.name() == null ? "" : ", " + dr.name() )
        + ( dr.acceptedVersions() == null ? "" : ", accepts " + dr.acceptedVersions() ) );
      for ( DriverStore.Entry e : rec.files() ) {
        r.line( "  " + e.file() + ( e.version() == null ? "" : " " + e.version() )
          + ( e.licence() == null ? "" : ", " + e.licence() ) + ", installed by " + e.installedBy() + " at "
          + e.installedAt() + " (" + e.source() + ")" );
      }
      for ( CustomerDrivers.Refused x : found.refused() ) {
        r.line( "  " + x.fileName() + " is not used: " + x.reason() );
      }
      if ( !found.ready() ) {
        r.line( "  needs " + String.join( ", ", found.missing() )
          + ( dr.downloadUrl() == null ? "" : "; get it from " + dr.downloadUrl() ) );
      }
      for ( String s : store.staged( d.id() ) ) {
        r.line( "  staged for the next start: " + s );
      }
    }
    return Main.DONE;
  }

  private ConnectorDescriptor connector( List<String> words, int need, String usage ) throws IOException {
    if ( words.size() < need + 1 ) {
      throw new IllegalArgumentException( "driver " + words.get( 1 ) + " needs " + usage );
    }
    String id = words.get( 2 );
    return DriverStore.customerConnectors( system ).stream().filter( d -> d.id().equals( id ) ).findFirst()
      .orElseThrow( () -> new IllegalArgumentException( "no installed connector " + id + " takes a driver from you; "
        + "see driver list" ) );
  }

  private void history( Path root, DriverStore.Change c ) throws IOException {
    Files.createDirectories( root );
    String line = Instant.now( clock ).truncatedTo( ChronoUnit.SECONDS ) + " " + c.line() + " by=" + who + "\n";
    Files.writeString( root.resolve( HISTORY ), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
      StandardOpenOption.APPEND );
  }
}
