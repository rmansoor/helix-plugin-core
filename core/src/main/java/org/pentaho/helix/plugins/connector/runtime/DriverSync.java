/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.pentaho.helix.grants.RunGrantClient;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;

/**
 * Brings a customer-installed driver to a Tray or Carte worker from the Helix server it is registered with (CWBA-772):
 * when a run opens a connection whose connector waits for its driver, the worker asks the server, with the run's
 * grant, which driver files that connection's connector uses, and fetches the ones it lacks. Each file must have the
 * SHA-256 the server named and pass the same checks as an upload ({@link CustomerDrivers#check}); it is recorded with
 * source {@code server}. A worker never fetches a driver from anywhere else, and only for a connection the run's grant
 * covers.
 *
 * <p>A file of the same name that is already on the worker is kept when its SHA-256 matches. A different one, put
 * there by hand, is left alone and the sync fails; one an earlier sync brought is replaced, since the connector is not
 * loaded while it waits.
 */
public final class DriverSync {

  /** {@code POST {"connector": id, "name": connection}}: the files of the connector's driver on the server. */
  public static final String LIST = RunGrantClient.API + "drivers";
  /** {@code GET ?connector=&name=&file=}: one of those files. */
  public static final String CONTENT = RunGrantClient.API + "drivers/content";

  private static final ObjectMapper JSON = new ObjectMapper();

  /** One file the server named. */
  public record Remote( String file, String sha256, String version ) { }

  private final RunGrantClient client;
  private final DriverStore store;
  private final Path root;

  public DriverSync( RunGrantClient client, Path driversRoot, Clock clock ) {
    this.client = client;
    this.root = driversRoot;
    this.store = new DriverStore( driversRoot, clock );
  }

  /** The driver files of connection {@code connection}'s connector {@code d} on the server. */
  public List<Remote> list( ConnectorDescriptor d, String connection ) throws IOException {
    Map<String, String> body = new LinkedHashMap<>();
    body.put( "connector", d.id() );
    body.put( "name", connection );
    HttpResponse<String> res = client.post( LIST, JSON.writeValueAsBytes( body ) );
    RunGrantClient.check( res );
    JsonNode json = JSON.readTree( res.body() );
    List<Remote> out = new ArrayList<>();
    for ( JsonNode f : json.path( "files" ) ) {
      String file = f.path( "file" ).asText( "" );
      String sha = f.path( "sha256" ).asText( "" );
      if ( !CustomerDrivers.expected( d.driver(), file ) || !sha.matches( "[0-9a-f]{64}" ) ) {
        throw new IOException( "the server named a driver file the connector " + d.id() + " doesn't use" );
      }
      out.add( new Remote( file, sha, f.path( "version" ).asText( null ) ) );
    }
    if ( out.isEmpty() ) {
      throw new IOException( "the server has no driver for the connector " + d.id() );
    }
    return out;
  }

  /**
   * Fetches what the worker lacks of connector {@code d}'s driver, for a run's connection {@code connection}.
   *
   * @return what changed, for the worker's log (empty when the worker had every file)
   * @throws DriverStore.RefusedChange when a file fails the checks, or a different file of that name was put here by
   *                                   hand
   */
  public List<DriverStore.Change> fetch( ConnectorDescriptor d, String connection )
    throws IOException, DriverStore.RefusedChange {
    List<DriverStore.Change> changes = new ArrayList<>();
    Path dir = CustomerDrivers.folder( root, d.id() );
    for ( Remote r : list( d, connection ) ) {
      Path here = dir.resolve( r.file() );
      if ( Files.isRegularFile( here, LinkOption.NOFOLLOW_LINKS ) ) {
        if ( CustomerDrivers.sha256( here ).equals( r.sha256() ) ) {
          continue;
        }
        Optional<DriverStore.Entry> e = store.record( d.id() ).entry( r.file() );
        if ( e.isEmpty() || !"server".equals( e.get().source() ) ) {
          throw new DriverStore.RefusedChange( "a different " + r.file() + " was put on this worker by hand; remove it"
            + " to use the server's", true );
        }
        store.remove( d, r.file() );
      }
      Files.createDirectories( dir );
      Path tmp = Files.createTempFile( dir, ".download-", ".part" );
      try {
        client.download( CONTENT + "?connector=" + q( d.id() ) + "&name=" + q( connection ) + "&file="
          + q( r.file() ), tmp, CustomerDrivers.MAX_BYTES );
        String sha = CustomerDrivers.sha256( tmp );
        if ( !sha.equals( r.sha256() ) ) {
          throw new DriverStore.RefusedChange( r.file() + " from the server doesn't have the SHA-256 the server named",
            false );
        }
        changes.add( store.add( d, r.file(), tmp, "server " + client.server().getHost(), DriverStore.Source.SERVER ) );
      } finally {
        Files.deleteIfExists( tmp );
      }
    }
    return changes;
  }

  private static String q( String s ) {
    return URLEncoder.encode( s, StandardCharsets.UTF_8 );
  }
}
