/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins;

import java.util.List;
import java.util.stream.Collectors;

/** A package that can't be read or installed, with every reason found. */
public class PackageRefusedException extends Exception {

  private final List<Refusal> refusals;

  public PackageRefusedException( List<Refusal> refusals ) {
    super( refusals.stream().map( Refusal::message ).collect( Collectors.joining( "; " ) ) );
    this.refusals = List.copyOf( refusals );
  }

  public PackageRefusedException( Refusal.Reason reason, String message ) {
    this( List.of( new Refusal( reason, message ) ) );
  }

  public List<Refusal> refusals() {
    return refusals;
  }
}
