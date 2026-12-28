/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.grants;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The nonce store never forgets a nonce still in the window: a flood is refused, and a replay after it still is. */
class GrantRequestVerifierTest {

  static final String PATH = "/p/api/grants/v1/connections/resolve";
  static final String HASH = GrantSignatures.bodyHash( "{}".getBytes( StandardCharsets.UTF_8 ) );

  final AtomicLong seconds = new AtomicLong( Instant.parse( "2026-12-22T20:00:00Z" ).getEpochSecond() );
  final Clock clock = new Clock() {
    @Override
    public ZoneId getZone() {
      return ZoneId.of( "UTC" );
    }

    @Override
    public Clock withZone( ZoneId zone ) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochSecond( seconds.get() );
    }
  };

  static KeyPair key() throws Exception {
    return KeyPairGenerator.getInstance( "Ed25519" ).generateKeyPair();
  }

  static String header( KeyPair key, long t, String nonce ) throws Exception {
    return GrantSignatures.header( t, nonce, GrantSignatures.sign( key.getPrivate(),
      GrantSignatures.canonical( "POST", PATH, null, t, nonce, HASH ) ) );
  }

  static String nonce( String prefix, int i ) {
    return prefix + String.format( "%016d", i );
  }

  static GrantRequestVerifier.Refusal refusal( GrantRequestVerifier v, KeyPair key, String header ) {
    return assertThrows( GrantRequestVerifier.Refused.class,
      () -> v.verify( key.getPublic(), "POST", PATH, null, header, HASH ) ).reason();
  }

  @Test
  void aFloodIsRefusedRatherThanPushingOutAnotherRunsNonces() throws Exception {
    GrantRequestVerifier v = new GrantRequestVerifier( clock, 50, 30 );
    KeyPair victim = key();
    long now = seconds.get();
    String captured = header( victim, now, nonce( "victim", 1 ) );
    v.verify( victim.getPublic(), "POST", PATH, null, captured, HASH );
    // many attackers' own valid grants, each within its per-key cap, fill the store
    int sent = 0;
    for ( int a = 0; a < 2; a++ ) {
      KeyPair attacker = key();
      for ( int i = 0; i < 30 && sent < 49; i++, sent++ ) {
        v.verify( attacker.getPublic(), "POST", PATH, null, header( attacker, now, nonce( "flood" + a, i ) ), HASH );
      }
    }
    assertEquals( 50, v.size() );
    KeyPair third = key();
    assertEquals( GrantRequestVerifier.Refusal.FULL, refusal( v, third, header( third, now, nonce( "more", 1 ) ) ),
      "a full store refuses" );
    assertEquals( 50, v.size(), "and forgets nothing" );
    // replay after the flood: the victim's nonce is still there
    assertEquals( GrantRequestVerifier.Refusal.REPLAYED, refusal( v, victim, captured ) );
    // a minute later it is still in the window, and still known
    seconds.addAndGet( 60 );
    assertEquals( GrantRequestVerifier.Refusal.REPLAYED, refusal( v, victim, captured ) );
    // once out of the window, the old nonces go, and calls are taken again; the old call is now stale
    seconds.addAndGet( GrantRequestVerifier.WINDOW.toSeconds() );
    long later = seconds.get();
    v.verify( third.getPublic(), "POST", PATH, null, header( third, later, nonce( "more", 2 ) ), HASH );
    assertEquals( 1, v.size() );
    assertEquals( GrantRequestVerifier.Refusal.STALE, refusal( v, victim, captured ) );
  }

  @Test
  void oneKeyCantTakeMoreThanItsShare() throws Exception {
    GrantRequestVerifier v = new GrantRequestVerifier( clock, 1000, 10 );
    KeyPair flooder = key();
    long now = seconds.get();
    for ( int i = 0; i < 10; i++ ) {
      v.verify( flooder.getPublic(), "POST", PATH, null, header( flooder, now, nonce( "f", i ) ), HASH );
    }
    assertEquals( GrantRequestVerifier.Refusal.FULL, refusal( v, flooder, header( flooder, now, nonce( "f", 10 ) ) ) );
    KeyPair other = key();
    v.verify( other.getPublic(), "POST", PATH, null, header( other, now, nonce( "o", 1 ) ), HASH );
    assertEquals( 11, v.size() );
  }

  @Test
  void expiryIsNotInArrivalOrder() throws Exception {
    GrantRequestVerifier v = new GrantRequestVerifier( clock, 1000, 1000 );
    KeyPair k = key();
    long now = seconds.get();
    long window = GrantRequestVerifier.WINDOW.toSeconds();
    // first a call stamped late in the window (kept long), then one stamped early (kept short)
    v.verify( k.getPublic(), "POST", PATH, null, header( k, now + window, nonce( "late", 1 ) ), HASH );
    String early = header( k, now - window, nonce( "early", 1 ) );
    v.verify( k.getPublic(), "POST", PATH, null, early, HASH );
    assertEquals( 2, v.size() );
    seconds.addAndGet( 1 );
    v.verify( k.getPublic(), "POST", PATH, null, header( k, now + 1, nonce( "now", 1 ) ), HASH );
    assertEquals( 2, v.size(), "the early one went though a longer-lived one came before it" );
  }
}
