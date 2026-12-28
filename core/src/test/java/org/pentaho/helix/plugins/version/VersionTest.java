/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class VersionTest {

  @Test
  void ordersAsSemverDoes() {
    List<String> ordered = List.of( "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2",
      "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.0.1", "1.1.0", "2.0.0", "11.1.0.0-SNAPSHOT", "11.1.0.0" );
    for ( int i = 1; i < ordered.size(); i++ ) {
      assertTrue( Version.parse( ordered.get( i - 1 ) ).compareTo( Version.parse( ordered.get( i ) ) ) < 0,
        ordered.get( i - 1 ) + " < " + ordered.get( i ) );
    }
    assertEquals( Version.parse( "1.2.0" ), Version.parse( "1.2.0.0" ) );
    assertEquals( Version.parse( "1.2.0" ).hashCode(), Version.parse( "1.2.0.0" ).hashCode() );
    assertEquals( Version.parse( "1.2.0" ), Version.parse( "1.2.0+build.5" ) );
  }

  @Test
  void refusesWhatIsNotAVersion() {
    for ( String bad : List.of( "", "v1.0.0", "1.0.0.0.0", "01.0.0", "1.0.0-", "latest" ) ) {
      assertThrows( IllegalArgumentException.class, () -> Version.parse( bad ), bad );
    }
    assertTrue( Version.isSemver( "1.2.3-rc.1" ) );
    assertFalse( Version.isSemver( "11.1.0.0" ) );
    assertFalse( Version.isSemver( "1.2" ) );
  }

  @ParameterizedTest
  @CsvSource( {
    "*, 0.0.1, true",
    "1.2.3, 1.2.3, true",
    "=1.2.3, 1.2.4, false",
    ">=1.0.0 <2.0.0, 1.9.9, true",
    ">=1.0.0 <2.0.0, 2.0.0, false",
    ">=1.0.0 <2.0.0, 0.9.0, false",
    ">=1.0.0 <2.0.0, 2.0.0-rc.1, false",
    ">=1.0.0 <2.0.0, 1.5.0-beta, false",
    ">=1.5.0-beta <2.0.0, 1.5.0-beta.2, true",
    "^0.2.0, 0.2.9, true",
    "^0.2.0, 0.3.0, false",
    "^1.2.0, 1.9.0, true",
    "^1.2.0, 2.0.0, false",
    "^0.0.3, 0.0.4, false",
    "~1.2.0, 1.2.7, true",
    "~1.2.0, 1.3.0, false",
    ">=11.1.0.0, 11.1.0.0, true",
    ">=11.1.0.0, 11.0.9.9, false",
    ">1.0.0, 1.0.0, false",
    "<=1.0.0, 1.0.0, true"
  } )
  void rangesContain( String range, String version, boolean expected ) {
    assertEquals( expected, VersionRange.parse( range ).contains( version ), range + " contains " + version );
  }

  // CWBA-1224: every connector needs Helix ">=1.0.0-0 <2.0.0"; a server on 1.1.0-SNAPSHOT is a build of 1.1.0
  @ParameterizedTest
  @CsvSource( {
    "1.1.0-SNAPSHOT, true",
    "1.0.0-SNAPSHOT, true",
    "1.9.9-rc.1, true",
    "1.1.0, true",
    "2.0.0-SNAPSHOT, false",
    "2.0.0, false",
    "0.9.0-SNAPSHOT, false"
  } )
  void aDevelopmentBuildCountsAsItsRelease( String version, boolean expected ) {
    assertEquals( expected, VersionRange.parse( ">=1.0.0-0 <2.0.0" ).acceptsBuild( Version.parse( version ) ), version );
  }

  @Test
  void containsKeepsTheNpmRuleForPreReleases() {
    assertFalse( VersionRange.parse( ">=1.0.0-0 <2.0.0" ).contains( "1.1.0-SNAPSHOT" ) );
    assertTrue( VersionRange.parse( ">=1.0.0-0 <2.0.0" ).contains( "1.0.0-SNAPSHOT" ) );
    assertFalse( VersionRange.parse( ">=1.0.0 <2.0.0" ).contains( "2.0.0-rc.1" ) );
  }

  @Test
  void refusesWhatIsNotARange() {
    for ( String bad : List.of( "", "latest", ">=x", "1.0.0 || 2.0.0" ) ) {
      assertThrows( IllegalArgumentException.class, () -> VersionRange.parse( bad ), bad );
    }
  }
}
