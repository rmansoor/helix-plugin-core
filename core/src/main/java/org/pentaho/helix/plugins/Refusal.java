/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins;

/**
 * Why a package can't be installed. {@link #message()} is the text the Plugins page and the command line show, the
 * same everywhere; {@link #reason()} is for programs (and picks the command line's exit code).
 */
public record Refusal( Reason reason, String message ) {

  /** The kinds of refusal, with the command line's exit code for each (CWBA-564). */
  public enum Reason {
    /** The file isn't a readable package. */
    NOT_A_PACKAGE( 4 ),
    /** The manifest is missing or breaks the format. */
    BAD_MANIFEST( 4 ),
    /** A file's checksum differs from SHA256SUMS, or a file is missing from it or extra. */
    BAD_CHECKSUM( 5 ),
    /** An entry would land outside its folder, or isn't a plain file. */
    UNSAFE_PATH( 5 ),
    /** The package, a file in it, or the number of files is over the limit. */
    TOO_LARGE( 4 ),
    /** The file name, the manifest id and the version don't agree. */
    WRONG_ID( 4 ),
    /** The Helix version is outside the plugin's range. */
    HELIX_VERSION( 4 ),
    /** The Kettle line isn't one the plugin is built for. */
    KETTLE_LINE( 4 ),
    /** Java is older than the plugin needs. */
    JAVA_VERSION( 4 ),
    /** A server library is missing, too old or not an accepted build. */
    LIBRARY( 4 ),
    /** A plugin it needs is missing or the wrong version. */
    MISSING_PLUGIN( 4 ),
    /** It claims something another installed plugin already provides. */
    CLASH( 4 ),
    /** It has no signature, and unsigned packages aren't allowed. */
    UNSIGNED( 5 ),
    /** Its signature doesn't check against any trusted key. */
    SIGNATURE( 5 );

    private final int exitCode;

    Reason( int exitCode ) {
      this.exitCode = exitCode;
    }

    public int exitCode() {
      return exitCode;
    }
  }

  @Override
  public String toString() {
    return reason + ": " + message;
  }
}
