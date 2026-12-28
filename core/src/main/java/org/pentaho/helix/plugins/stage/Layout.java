/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.pentaho.helix.plugins.manifest.Manifest;
import org.pentaho.helix.plugins.pkg.PluginPackage;

/**
 * Where the Plugin Manager keeps its files next to the plugins it manages (docs/staging.md).
 *
 * <ul>
 *   <li>A Helix server: the base is {@code pentaho-solutions/system}, a plugin lives in {@code system/<id>/}, and
 *   packages give their {@code server/} part.</li>
 *   <li>A PDI installation: the base is a Kettle plugins folder ({@code data-integration/plugins}), a plugin lives in
 *   {@code plugins/<pdi.folder or id>/}, and packages give their {@code pdi/} part.</li>
 * </ul>
 *
 * Everything else is under {@code <base>/.plugin-manager/}, on the same file system as the plugins, so every move is
 * an atomic rename.
 */
public final class Layout {

  public static final String ROOT = ".plugin-manager";
  /** Kettle does not look for plugin jars below a folder holding this file. */
  public static final String KETTLE_IGNORE = ".kettle-ignore";

  /** What the base folder is. */
  public enum Kind {
    SERVER( PluginPackage.SERVER ), PDI( PluginPackage.PDI );

    private final String part;

    Kind( String part ) {
      this.part = part;
    }

    /** The package part installed here: {@code server} or {@code pdi}. */
    public String part() {
      return part;
    }
  }

  private final Kind kind;
  private final Path base;
  private final Path kettleHome;

  private Layout( Kind kind, Path base, Path kettleHome ) {
    this.kind = kind;
    this.base = base.toAbsolutePath().normalize();
    this.kettleHome = kettleHome == null ? null : kettleHome.toAbsolutePath().normalize();
  }

  /** A Helix server's {@code pentaho-solutions/system} folder. */
  public static Layout server( Path systemFolder ) {
    return new Layout( Kind.SERVER, systemFolder, null );
  }

  /** A Kettle plugins folder, such as {@code data-integration/plugins}. */
  public static Layout pdi( Path pluginsFolder ) {
    return new Layout( Kind.PDI, pluginsFolder, null );
  }

  /**
   * The folder that data root {@code kettle-home} means: the {@code .kettle} folder ({@code KETTLE_HOME/.kettle}).
   * "Remove data too" may delete data folders there. Without it, those data folders are always kept.
   */
  public Layout withKettleHome( Path home ) {
    return new Layout( kind, base, home );
  }

  public Kind kind() {
    return kind;
  }

  /** {@code system/} or the Kettle plugins folder. */
  public Path base() {
    return base;
  }

  public Optional<Path> kettleHome() {
    return Optional.ofNullable( kettleHome );
  }

  /** {@code <base>/.plugin-manager}. */
  public Path root() {
    return base.resolve( ROOT );
  }

  /** Changes waiting for the next start. */
  public Path pending() {
    return root().resolve( "pending" );
  }

  /** The unpacked part of a staged package: {@code pending/<id>/}. */
  public Path pending( String id ) {
    return pending().resolve( id );
  }

  /** The staged change, written last when staging: {@code pending/<id>.json}. */
  public Path action( String id ) {
    return pending().resolve( id + ".json" );
  }

  /** The kept previous version of each plugin. */
  public Path previous() {
    return root().resolve( "previous" );
  }

  /** {@code previous/<id>/}. */
  public Path previous( String id ) {
    return previous().resolve( id );
  }

  /** The manifest of the kept previous version: {@code previous/<id>.json}. */
  public Path previousManifest( String id ) {
    return previous().resolve( id + ".json" );
  }

  /** The manifest of the installed version: {@code installed/<id>/helix-plugin.json}. */
  public Path installedManifest( String id ) {
    return root().resolve( "installed" ).resolve( id ).resolve( PluginPackage.MANIFEST );
  }

  /** Changes that could not be applied, kept for an administrator to look at: {@code failed/<id>...}. */
  public Path failed() {
    return root().resolve( "failed" );
  }

  /** Scratch space for the apply step, on the same file system. */
  Path work() {
    return root().resolve( "work" );
  }

  /** What is installed, and the append-only history: {@code state.json}. */
  public Path state() {
    return root().resolve( "state.json" );
  }

  /** The apply in progress, so a start after a crash finishes it: {@code journal.json}. */
  public Path journal() {
    return root().resolve( "journal.json" );
  }

  /**
   * Repository paths a removed plugin's "Remove data too" still has to delete, once the server's repository is up:
   * {@code repository-cleanup.json} ({@link RepositoryCleanup}).
   */
  public Path repositoryCleanup() {
    return root().resolve( "repository-cleanup.json" );
  }

  /** Held while a process stages or applies: {@code lock}. */
  public Path lockFile() {
    return root().resolve( "lock" );
  }

  /** The folder name a plugin has under the base: the id on a server, {@code pdi.folder} or the id in PDI. */
  public String folderName( Manifest m ) {
    return kind == Kind.PDI ? m.pdiFolderName().orElse( m.id() ) : m.id();
  }

  /** {@code <base>/<folder name>}. */
  public Path live( String folderName ) {
    return base.resolve( folderName );
  }

  /** Makes the folders; in a Kettle plugins folder also the file that keeps Kettle's plugin scan out. */
  void prepare() throws IOException {
    Files.createDirectories( root() );
    if ( kind == Kind.PDI && !Files.exists( root().resolve( KETTLE_IGNORE ) ) ) {
      Files.writeString( root().resolve( KETTLE_IGNORE ),
        "Kettle skips this folder when it looks for plugins: it holds the Plugin Manager's staged and previous copies.\n" );
    }
  }

  /** {@code base}-relative text of a path inside the base, with forward slashes (as kept in the journal). */
  String relative( Path p ) {
    return base.relativize( p ).toString().replace( p.getFileSystem().getSeparator(), "/" );
  }

  /** The path a {@link #relative} text names; refused unless it stays inside the base. */
  Path resolve( String relative ) throws IOException {
    Path p = base.resolve( relative ).normalize();
    if ( !p.startsWith( base ) || p.equals( base ) ) {
      throw new IOException( relative + " is outside " + base );
    }
    return p;
  }
}
