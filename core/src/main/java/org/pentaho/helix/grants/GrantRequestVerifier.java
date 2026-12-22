package org.pentaho.helix.grants;

import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Checks a worker's signed call (CWBA-624d), on the server: the signature by the key the grant is bound to, a time
 * within the window of the server's clock, and a nonce not seen before within that window. It knows nothing of grants'
 * scopes or users; the server's grant service does that.
 */
public final class GrantRequestVerifier {

  /** How far a call's time may be from the server's. */
  public static final Duration WINDOW = Duration.ofMinutes( 5 );
  static final int MAX_NONCES = 100_000;

  private final Clock clock;
  /** Nonces seen, with the time they stop mattering; oldest first. */
  private final Map<String, Long> seen = new LinkedHashMap<>();

  public GrantRequestVerifier() {
    this( Clock.systemUTC() );
  }

  public GrantRequestVerifier( Clock clock ) {
    this.clock = clock;
  }

  /** Why a call was refused; for the server's log, never for the caller. */
  public enum Refusal { NO_SIGNATURE, BAD_SIGNATURE, STALE, REPLAYED }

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
    synchronized ( seen ) {
      forget( now );
      String k = GrantSignatures.encodeKey( key ) + "/" + p.nonce();
      if ( seen.containsKey( k ) ) {
        throw new Refused( Refusal.REPLAYED );
      }
      seen.put( k, p.time() + 2 * WINDOW.toSeconds() );
    }
  }

  private void forget( long now ) {
    Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
    while ( it.hasNext() ) {
      Map.Entry<String, Long> e = it.next();
      if ( e.getValue() < now || seen.size() > MAX_NONCES ) {
        it.remove();
      } else {
        break;
      }
    }
  }
}
