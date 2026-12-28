/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;

/** The package download both catalog sources share: size limit, SHA-256 against the catalog, nothing left behind. */
final class Downloads {

  private Downloads() {
  }

  /**
   * Downloads {@code link} to {@code target} and checks it is {@code entry}'s package.
   *
   * @param from what the link is, for messages ("the package download", "the mirror")
   */
  static void fetch( HttpClient http, URI link, PluginCatalog.Entry entry, Path target, long maxBytes, String from )
    throws IOException, PackageRefusedException {
    HttpResponse<InputStream> d;
    try {
      d = http.send( HttpRequest.newBuilder( link ).timeout( Duration.ofMinutes( 10 ) ).GET().build(),
        HttpResponse.BodyHandlers.ofInputStream() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted", e );
    }
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance( "SHA-256" );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
    boolean complete = false;
    try ( InputStream in = d.body(); OutputStream out = Files.newOutputStream( target ) ) {
      if ( d.statusCode() != 200 ) {
        throw new IOException( from + " answered HTTP " + d.statusCode() + " for " + entry.pluginId() + " "
          + entry.version() );
      }
      byte[] buffer = new byte[ 65536 ];
      long total = 0;
      for ( int n; ( n = in.read( buffer ) ) > 0; ) {
        total += n;
        if ( total > maxBytes ) {
          throw new PackageRefusedException( Reason.TOO_LARGE, entry.pluginId() + " " + entry.version()
            + " is larger than " + maxBytes + " bytes" );
        }
        digest.update( buffer, 0, n );
        out.write( buffer, 0, n );
      }
      complete = true;
    } finally {
      // a partial or refused download never stays behind
      if ( !complete ) Files.deleteIfExists( target );
    }
    String sha = HexFormat.of().formatHex( digest.digest() );
    if ( !sha.equals( entry.sha256() ) ) {
      Files.deleteIfExists( target );
      throw new PackageRefusedException( Reason.BAD_CHECKSUM, "The downloaded " + entry.pluginId() + " "
        + entry.version() + " isn't the package the catalog names (SHA-256 " + sha + ", the catalog says "
        + entry.sha256() + ")" );
    }
  }
}
