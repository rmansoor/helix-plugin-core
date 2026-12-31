/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Pattern;
import org.pentaho.helix.plugins.PackageRefusedException;

/**
 * An internal mirror of the portal's plugin catalog (CWBA-568): a plain web folder, for companies whose servers can't
 * reach the portal but can reach an internal web server. {@code helix-plugins mirror} writes it from a linked
 * installation:
 * <pre>
 * &lt;mirror&gt;/catalog.json        the portal's catalog, byte for byte
 * &lt;mirror&gt;/catalog.json.sig    its signature, as the portal sent it
 * &lt;mirror&gt;/packages/&lt;file&gt;     each version's package, by the catalog's "file"
 * </pre>
 * The signature is the portal's, so the catalog is checked with the same catalog keys as one read from the portal, and
 * every package against the catalog's SHA-256. No token is sent, and redirects aren't followed.
 */
public final class MirrorClient implements CatalogSource {
  public static final String CATALOG = "catalog.json";
  public static final String SIGNATURE = "catalog.json.sig";
  public static final String PACKAGES = "packages";
  /** A package's name in the mirror: one plain file name, as the portal names release assets. */
  public static final Pattern FILE = Pattern.compile( "[A-Za-z0-9][A-Za-z0-9._+-]{0,199}\\.hpk" );
  private static final int MAX_SIGNATURE_BYTES = 16 * 1024;

  private final URI mirror;
  private final HttpClient http;

  /** @param mirror a mirror address, checked with {@link CatalogFiles#mirrorUri} */
  public MirrorClient( URI mirror ) {
    this( mirror, HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 15 ) )
      .followRedirects( HttpClient.Redirect.NEVER ).build() );
  }

  MirrorClient( URI mirror, HttpClient http ) {
    this.mirror = mirror;
    this.http = http;
  }

  @Override
  public String kind() {
    return "mirror";
  }

  @Override
  public URI address() {
    return mirror;
  }

  @Override
  public PortalClient.Fetched catalog() throws IOException {
    byte[] json = get( CATALOG, PluginCatalog.MAX_BYTES );
    byte[] sig = get( SIGNATURE, MAX_SIGNATURE_BYTES );
    return new PortalClient.Fetched( json, new String( sig, StandardCharsets.US_ASCII ).trim()
      .getBytes( StandardCharsets.US_ASCII ) );
  }

  @Override
  public void download( PluginCatalog.Entry entry, Path target, long maxBytes ) throws IOException,
    PackageRefusedException {
    if ( entry.withdrawn() ) {
      throw new IOException( entry.pluginId() + " " + entry.version() + " has been withdrawn" );
    }
    String file = fileOf( entry );
    Downloads.fetch( http, resolve( PACKAGES + "/" + file ), entry, target, maxBytes, "The mirror " + mirror );
  }

  /** The entry's package name in a mirror; refused when the catalog names none, or not a plain file name. */
  static String fileOf( PluginCatalog.Entry entry ) throws IOException {
    String file = entry.file();
    if ( file == null || !FILE.matcher( file ).matches() ) {
      throw new IOException( entry.pluginId() + " " + entry.version() + " has no package file name in the catalog"
        + " that a mirror can serve" );
    }
    return file;
  }

  private URI resolve( String path ) {
    return URI.create( mirror + "/" + path );
  }

  /** What a failed connection means, in words: the exception's own message only when there is no better one. */
  static String why( IOException e ) {
    if ( e instanceof java.net.http.HttpConnectTimeoutException || e instanceof java.net.http.HttpTimeoutException ) {
      return "it didn't answer in time";
    }
    if ( e instanceof java.net.ConnectException ) {
      return "nothing answers at that address";
    }
    if ( e instanceof java.net.UnknownHostException ) {
      return "its host name isn't known";
    }
    if ( e instanceof javax.net.ssl.SSLException ) {
      return "its certificate or TLS connection was refused (" + e.getMessage() + ")";
    }
    return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
  }

  /** One file of the mirror, at most {@code max} bytes. */
  private byte[] get( String path, int max ) throws IOException {
    URI u = resolve( path );
    HttpResponse<InputStream> r;
    try {
      r = http.send( HttpRequest.newBuilder( u ).timeout( Duration.ofSeconds( 60 ) ).GET().build(),
        HttpResponse.BodyHandlers.ofInputStream() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted", e );
    } catch ( IOException e ) {
      // CWBA-1432: a failed connection often has no message at all; say which mirror, and what happened, in words
      throw new IOException( "The catalog mirror " + mirror + " can't be reached: " + why( e ), e );
    }
    try ( InputStream in = r.body() ) {
      if ( r.statusCode() != 200 ) {
        throw new IOException( "The mirror " + mirror + " answered HTTP " + r.statusCode() + " for " + path
          + ( r.statusCode() == 404 ? ": is it a copy made with helix-plugins mirror?" : "" ) );
      }
      byte[] b = in.readNBytes( max + 1 );
      if ( b.length > max ) {
        throw new IOException( "The mirror's " + path + " is larger than " + max + " bytes" );
      }
      return b;
    }
  }
}
