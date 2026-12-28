/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.pentaho.helix.plugins.PackageRefusedException;
import org.pentaho.helix.plugins.pkg.Limits;
import org.pentaho.helix.plugins.pkg.PluginPackage;
import org.pentaho.helix.plugins.resolve.Resolver;
import org.pentaho.helix.plugins.sign.SignatureVerifier;
import org.pentaho.helix.plugins.sign.TrustedKeys;

/**
 * The checks every install and upgrade goes through before it is staged: the package is read with its checksums
 * ({@link PluginPackage#open}), its signature is checked against the installation's trusted keys
 * ({@link SignatureVerifier#verify}), and its requirements against the installation ({@link Resolver#check}). The
 * command line ({@code install}, {@code upgrade}, {@code verify}, {@code plan}, bundles) and plugins.yaml on PDI and
 * Carte (CWDI-362) use this one method, so there is no path with fewer checks.
 */
public final class PackageCheck {

  /**
   * What a package is checked against (the installed plugins other than itself). It is called after the checksums
   * and the signature are checked and before the requirements, so an installation can run its own checks of the
   * package there, in that order, by throwing {@link PackageRefusedException} (the server checks the parts and the
   * action, CWBA-716).
   */
  @FunctionalInterface
  public interface TargetFor {
    Resolver.Target target( PluginPackage pkg ) throws IOException, PackageRefusedException;
  }

  /** A package that passed every check; close it when done. */
  public record Checked( PluginPackage pkg, SignatureVerifier.Verified verified, List<String> warnings )
    implements Closeable {
    @Override
    public void close() throws IOException {
      pkg.close();
    }
  }

  private PackageCheck() {
  }

  /**
   * Opens and checks a package.
   *
   * @param file          the {@code .hpk}
   * @param fileName      the name it was given (an upload's name, or the file's)
   * @param trusted       the installation's trusted keys
   * @param allowUnsigned the installation's allow-unsigned setting (never lets a bad signature through)
   * @param targetFor     what its requirements are checked against
   * @throws PackageRefusedException for a bad checksum or signature, an unsigned package, or a requirement not met
   */
  public static Checked check( Path file, String fileName, TrustedKeys trusted, boolean allowUnsigned,
                               TargetFor targetFor ) throws PackageRefusedException, IOException {
    PluginPackage pkg = PluginPackage.open( file, fileName, Limits.DEFAULT );
    try {
      SignatureVerifier.Verified verified = SignatureVerifier.verify( pkg, trusted, allowUnsigned );
      List<String> warnings = new ArrayList<>( pkg.overlayWarnings() );
      Resolver.Result res = Resolver.check( pkg.manifest(), targetFor.target( pkg ) );
      warnings.addAll( res.warnings() );
      if ( !res.ok() ) {
        throw new PackageRefusedException( res.refusals() );
      }
      return new Checked( pkg, verified, List.copyOf( warnings ) );
    } catch ( PackageRefusedException | IOException | RuntimeException e ) {
      pkg.close();
      throw e;
    }
  }
}
