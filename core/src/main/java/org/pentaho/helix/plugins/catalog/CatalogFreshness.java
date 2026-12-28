/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.Refusal.Reason;
import org.pentaho.helix.plugins.stage.Layout;

/**
 * Old catalogs (CWBA-568). A mirror, or anyone between the installation and the portal, could serve an older catalog
 * that is still correctly signed, and so hide a withdrawal. Each installation remembers the newest catalog it accepted
 * ({@value #FILE}: its signed {@code generatedAt} and a SHA-256 of its plugins) and refuses one generated earlier,
 * unless its plugins are the same (two portal servers may sign the same content at different times).
 *
 * <p>The portal signs the catalog again when its content changes, so {@code generatedAt} is when the catalog last
 * changed. A catalog older than {@link #OLD} gets a warning, not a refusal.
 */
public final class CatalogFreshness {
  public static final String FILE = "catalog-seen.json";
  /** Older than this, a catalog gets a warning. */
  public static final Duration OLD = Duration.ofDays( 7 );
  private static final ObjectMapper JSON = new ObjectMapper();

  /**
   * How old the catalog is.
   *
   * @param days whole days since it was generated, 0 when it is newer than this computer's clock
   */
  public record Age( Instant generatedAt, long days, boolean old ) {
    /** The warning to show for an old catalog. */
    public String warning() {
      return "The plugin catalog was generated " + days + " days ago (" + generatedAt + "). Withdrawals made since"
        + " then aren't in it. If it comes from a mirror, update the mirror (helix-plugins mirror --out <folder>).";
    }
  }

  /** The newest catalog an installation has accepted. */
  public record Seen( Instant generatedAt, String contentSha256 ) { }

  private CatalogFreshness() {
  }

  /** The newest catalog this installation accepted; empty when none, or when the file can't be read. */
  public static Optional<Seen> seen( Layout layout ) {
    Path f = layout.root().resolve( FILE );
    if ( !Files.isRegularFile( f ) ) return Optional.empty();
    try {
      JsonNode n = JSON.readTree( Files.readAllBytes( f ) );
      return Optional.of( new Seen( Instant.parse( n.path( "generatedAt" ).asText() ),
        n.path( "contentSha256" ).asText( "" ) ) );
    } catch ( IOException | DateTimeParseException e ) {
      return Optional.empty();
    }
  }

  /**
   * Refuses {@code catalog} when it is older than the newest this installation accepted and its plugins differ;
   * otherwise remembers it when it is the newest, and answers its age.
   */
  public static Age check( Layout layout, PluginCatalog catalog, Instant now ) throws IOException,
    PackageRefusedException {
    Instant generated = generatedAt( catalog );
    Optional<Seen> seen = seen( layout );
    if ( seen.isPresent() && generated.isBefore( seen.get().generatedAt() )
      && !seen.get().contentSha256().equals( catalog.contentSha256() ) ) {
      throw new PackageRefusedException( Reason.SIGNATURE, "This plugin catalog was generated at " + generated
        + ", before the one this installation already read (" + seen.get().generatedAt() + "). An old copy could hide"
        + " a withdrawn version, so it is refused. If it comes from a mirror, update the mirror (helix-plugins mirror"
        + " --out <folder>)." );
    }
    if ( seen.isEmpty() || generated.isAfter( seen.get().generatedAt() ) ) {
      remember( layout, new Seen( generated, catalog.contentSha256() ) );
    }
    long days = Math.max( 0, Duration.between( generated, now ).toDays() );
    return new Age( generated, days, Duration.between( generated, now ).compareTo( OLD ) > 0 );
  }

  private static Instant generatedAt( PluginCatalog catalog ) throws PackageRefusedException {
    try {
      return Instant.parse( catalog.generatedAt() == null ? "" : catalog.generatedAt() );
    } catch ( DateTimeParseException e ) {
      throw new PackageRefusedException( Reason.BAD_MANIFEST, "The plugin catalog has no generatedAt time, so its age"
        + " can't be checked" );
    }
  }

  private static void remember( Layout layout, Seen s ) throws IOException {
    ObjectNode n = JSON.createObjectNode();
    n.put( "generatedAt", s.generatedAt().toString() );
    n.put( "contentSha256", s.contentSha256() );
    Files.createDirectories( layout.root() );
    Path tmp = layout.root().resolve( FILE + ".tmp" );
    Files.write( tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes( n ) );
    Files.move( tmp, layout.root().resolve( FILE ), StandardCopyOption.REPLACE_EXISTING,
      StandardCopyOption.ATOMIC_MOVE );
  }
}
