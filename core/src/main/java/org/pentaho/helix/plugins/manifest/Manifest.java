package org.pentaho.helix.plugins.manifest;

import java.util.List;
import java.util.Optional;
import org.pentaho.helix.plugins.version.Version;
import org.pentaho.helix.plugins.version.VersionRange;

/**
 * A plugin's manifest, {@code helix-plugin.json} (format: docs/package-format.md, schema:
 * schema/helix-plugin.schema.json). Read with {@link ManifestReader}, which checks it first.
 */
public record Manifest(
  int manifestVersion,
  String id,
  String name,
  Version version,
  String vendor,
  String description,
  Kind kind,
  String license,
  Requires requires,
  Provides provides,
  List<Permission> permissions,
  List<String> settings,
  List<DataFolder> data,
  String pdiFolder,
  List<String> safety ) {

  public enum Kind {
    SERVER, PDI, BOTH, LIBRARY;

    public boolean hasServerPart() {
      return this == SERVER || this == BOTH;
    }

    public boolean hasPdiPart() {
      return this == PDI || this == BOTH;
    }

    public String json() {
      return name().toLowerCase( java.util.Locale.ROOT );
    }
  }

  public record Requires( VersionRange helix, List<String> kettle, Integer java, List<LibraryRequirement> libraries,
                          List<PluginRequirement> plugins ) {
    public static final Requires NONE = new Requires( null, List.of(), null, List.of(), List.of() );
  }

  public record LibraryRequirement( String name, VersionRange version, List<String> sha256 ) { }

  public record PluginRequirement( String id, VersionRange version ) { }

  public record Provides( List<String> contentTypes, List<String> menus, List<String> adminTabs,
                          List<String> restPaths, List<String> steps, List<String> jobEntries,
                          List<Bundle> bundles, List<String> connectors ) {
    public static final Provides NOTHING =
      new Provides( List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of() );
  }

  public record Bundle( String id, Version version ) { }

  public record Permission( String id, String name, List<String> defaultRoles ) { }

  public record DataFolder( String root, String path, boolean secret ) { }

  /** True when no license is needed. */
  public boolean licenseFree() {
    return "none".equals( license );
  }

  /** The Kettle plugin folder name of the PDI part. */
  public Optional<String> pdiFolderName() {
    return kind.hasPdiPart() ? Optional.of( pdiFolder != null ? pdiFolder : id ) : Optional.empty();
  }

  /** True when the sign-in safety rule applies (CWBA-562). */
  public boolean takesPartInSignIn() {
    return safety.contains( "sign-in" );
  }

  /** The package file name this manifest belongs in: {@code <id>-<version>.hpk}. */
  public String packageFileName() {
    return id + "-" + version + ".hpk";
  }
}
