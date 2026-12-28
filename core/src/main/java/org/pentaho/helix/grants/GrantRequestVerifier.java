/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.grants;

import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Checks a worker's signed call (CWBA-624d), on the server: the signature by the key the grant is bound to, a time
 * within the window of the server's clock, and a nonce not seen before within that window. It knows nothing of grants'
 * scopes or users; the server's grant service does that.
 *
 * <p>A nonce is kept until no call with it can be in the window any more, and never forgotten before: a call that
 * finds the store full of nonces still in the window is refused ({@link Refusal#FULL}), and so is a key that has as
 * many as {@link #MAX_PER_KEY} in it, so one run can't fill the store and push out another run's nonces.
 */
public final class GrantRequestVerifier {

  /** How far a call's time may be from the server's. */
  public static final Duration WINDOW = Duration.ofMinutes( 5 );
  static final int MAX_NONCES = 100_000;
  /** Nonces one key may have kept at once: about 5 calls a second over the time a nonce is kept. */
  static final int MAX_PER_KEY = 5_000;
  private static final Logger LOG = Logger.getLogger( GrantRequestVerifier.class.getName() );

  private final Clock clock;
  private final int maxNonces;
  private final int maxPerKey;
  /** Nonces seen, by key and nonce, with the second after which no call with it can be in the window. */
  private final Map<String, Long> seen = new HashMap<>();
  /** How many nonces each key has in {@link #seen}. */
  private final Map<String, Integer> perKey = new HashMap<>();
  private long sweptAt = Long.MIN_VALUE;
  private long fullLoggedAt = Long.MIN_VALUE;

  public GrantRequestVerifier() {
    this( Clock.systemUTC() );
  }

  public GrantRequestVerifier( Clock clock ) {
    this( clock, MAX_NONCES, MAX_PER_KEY );
  }

  GrantRequestVerifier( Clock clock, int maxNonces, int maxPerKey ) {
    this.clock = clock;
    this.maxNonces = maxNonces;
    this.maxPerKey = maxPerKey;
  }

  /** Why a call was refused; for the server's log, never for the caller. */
  public enum Refusal {
    NO_SIGNATURE, BAD_SIGNATURE, STALE, REPLAYED,
    /** Too many nonces still in the window, in all or for this key: refused rather than forgetting one. */
    FULL
  }

  /** Thrown when a call doesn't verify. */
  public static final class Refused extends Exception {
    private final Refusal reason;

    public Refused( Refusal reason ) {
      super( reason.name() );
      this.reason = reason;
    }

    public Refusal reason() {
      return reason;
    }
  }

  /**
   * Verifies one call.
   *
   * @param key             the key the grant is bound to
   * @param signatureHeader the {@code X-Helix-Signature} value
   * @param bodyHash        {@link GrantSignatures#bodyHash} of the body read, or {@link GrantSignatures#unsigned} for
   *                        an endpoint that streams
   */
  public void verify( PublicKey key, String method, String rawPath, String rawQuery, String signatureHeader,
                      String bodyHash ) throws Refused {
    GrantSignatures.Parsed p = GrantSignatures.parse( signatureHeader )
      .orElseThrow( () -> new Refused( Refusal.NO_SIGNATURE ) );
    long now = clock.millis() / 1000;
    if ( Math.abs( now - p.time() ) > WINDOW.toSeconds() ) {
      throw new Refused( Refusal.STALE );
    }
    String canonical = GrantSignatures.canonical( method, rawPath, rawQuery, p.time(), p.nonce(), bodyHash );
    if ( !GrantSignatures.verify( key, canonical, p.signature() ) ) {
      throw new Refused( Refusal.BAD_SIGNATURE );
    }
    String keyText = GrantSignatures.encodeKey( key );
    String k = keyText + "/" + p.nonce();
    synchronized ( seen ) {
      sweep( now );
      if ( seen.containsKey( k ) ) {
        throw new Refused( Refusal.REPLAYED );
      }
      if ( seen.size() >= maxNonces || perKey.getOrDefault( keyText, 0 ) >= maxPerKey ) {
        if ( now - fullLoggedAt >= 60 ) {
          fullLoggedAt = now;
          LOG.warning( "Run grant calls refused: " + ( seen.size() >= maxNonces ? "the nonce store is full ("
            + seen.size() + " in the window)" : "one key has " + maxPerKey + " nonces in the window" )
            + "; logged at most once a minute" );
        }
        throw new Refused( Refusal.FULL );
      }
      // kept while a call with this time can still be in the window
      seen.put( k, p.time() + WINDOW.toSeconds() );
      perKey.merge( keyText, 1, Integer::sum );
    }
  }

  /** Forgets every nonce no longer in the window, at most once a second; expiry times aren't in insertion order. */
  private void sweep( long now ) {
    if ( now == sweptAt ) {
      return;
    }
    sweptAt = now;
    Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
    while ( it.hasNext() ) {
      Map.Entry<String, Long> e = it.next();
      if ( e.getValue() < now ) {
        it.remove();
        String keyText = e.getKey().substring( 0, e.getKey().lastIndexOf( '/' ) );
        perKey.computeIfPresent( keyText, ( x, n ) -> n <= 1 ? null : n - 1 );
      }
    }
  }

  /** Nonces kept, for tests. */
  int size() {
    synchronized ( seen ) {
      return seen.size();
    }
  }
}
