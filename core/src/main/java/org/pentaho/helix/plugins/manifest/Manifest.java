/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.manifest;

import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
  List<String> safety,
  List<String> replaces ) {

  /**
   * Without {@code replaces}: manifests read before it existed (CWBA-1113). {@code replaces} names the ids this plugin
   * had before a rename; the permissions kept for those ids pass to it.
   */
  public Manifest( int manifestVersion, String id, String name, Version version, String vendor, String description,
                   Kind kind, String license, Requires requires, Provides provides, List<Permission> permissions,
                   List<String> settings, List<DataFolder> data, String pdiFolder, List<String> safety ) {
    this( manifestVersion, id, name, version, vendor, description, kind, license, requires, provides, permissions,
      settings, data, pdiFolder, safety, List.of() );
  }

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

  /**
   * Another plugin this one needs. {@code permissions} are permissions that plugin declares and this one's guards use
   * (CWBA-1116): they stay that plugin's, which seeds them and names their default roles.
   */
  public record PluginRequirement( String id, VersionRange version, List<String> permissions ) {

    public PluginRequirement {
      permissions = permissions == null ? List.of() : List.copyOf( permissions );
    }

    public PluginRequirement( String id, VersionRange version ) {
      this( id, version, List.of() );
    }
  }

  /**
   * What the plugin adds. The lists hold the items' ids (for a REST path, the path), whether the manifest wrote them as
   * a string or as an object; {@link #guarded()} holds the guards of those written as objects (CWBA-1113).
   */
  public record Provides( List<String> contentTypes, List<String> menus, List<String> adminTabs,
                          List<String> restPaths, List<String> steps, List<String> jobEntries,
                          List<Bundle> bundles, List<String> connectors, List<String> newItems,
                          List<String> scheduleTypes, List<Guarded> guarded,
                          List<DesignerOverlay> designerOverlays ) {
    public static final Provides NOTHING =
      new Provides( List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of() );

    /** Without New items, schedule types and guards: manifests written before CWBA-1113. */
    public Provides( List<String> contentTypes, List<String> menus, List<String> adminTabs, List<String> restPaths,
                     List<String> steps, List<String> jobEntries, List<Bundle> bundles, List<String> connectors ) {
      this( contentTypes, menus, adminTabs, restPaths, steps, jobEntries, bundles, connectors, List.of(), List.of(),
        List.of() );
    }

    /** Without designer overlays: manifests written before CWDI-507. */
    public Provides( List<String> contentTypes, List<String> menus, List<String> adminTabs, List<String> restPaths,
                     List<String> steps, List<String> jobEntries, List<Bundle> bundles, List<String> connectors,
                     List<String> newItems, List<String> scheduleTypes, List<Guarded> guarded ) {
      this( contentTypes, menus, adminTabs, restPaths, steps, jobEntries, bundles, connectors, newItems, scheduleTypes,
        guarded, List.of() );
    }

    /** The guards of one item, if the manifest gave it any. */
    public Optional<Guarded> guard( ItemKind kind, String id ) {
      return guarded.stream().filter( g -> g.kind() == kind && g.id().equals( id ) ).findFirst();
    }
  }

  public record Bundle( String id, Version version ) { }

  /**
   * A Pipeline Designer overlay the plugin ships for one of its own steps or job entries (CWDI-507), at
   * {@link com.crosswalkdata.helix.plugins.designer.OverlayFormat#path} in a jar of its {@code pdi/} part.
   */
  public record DesignerOverlay( com.crosswalkdata.helix.plugins.designer.OverlayFormat.Kind kind, String id ) {
    /** Where it sits in its jar. */
    public String path() {
      return com.crosswalkdata.helix.plugins.designer.OverlayFormat.path( kind, id );
    }
  }

  /** The languages a permission's label and description may be given in, besides English ({@code name}). */
  public static final Set<String> LANGUAGES = Set.of( "de", "es", "fr", "zh-CN" );

  /**
   * A permission the plugin offers (CWBA-1112). {@code name} and {@code description} are English; {@code labels} and
   * {@code descriptions} hold the other {@link #LANGUAGES}. {@code defaultRoles} get it on its first install only.
   */
  /**
   * A permission the plugin offers.
   *
   * @param keepAccess on a server where the plugin's content was usable before this permission existed (an upgrade, or
   *                   a plugin that ships with the server), whether the roles that could use content get it, so nobody
   *                   loses what they could do. False (the default): only {@code defaultRoles} get it, also then; for
   *                   anything an administrator should hand out (CWBA-1116).
   * @param keepAccessFrom with keepAccess: the server's own permissions whose holders keep access that way, as
   *                   written in the manifest (empty: {@link #CONTENT_USE}). Only ids in {@link #SYSTEM_PERMISSIONS}
   *                   (CWBA-1191).
   */
  public record Permission( String id, String name, List<String> defaultRoles, String description,
                            Map<String, String> labels, Map<String, String> descriptions, boolean keepAccess,
                            List<String> keepAccessFrom ) {

    /** Read Content and Schedule Content: whose holders keep access when a permission names no keepAccessFrom. */
    public static final List<String> CONTENT_USE = List.of( "org.pentaho.repository.read",
      "org.pentaho.scheduler.execute" );

    /** The server's own permissions (not a plugin's), the only ones keepAccessFrom may name. */
    public static final java.util.Set<String> SYSTEM_PERMISSIONS = java.util.Set.of(
      "org.pentaho.repository.read", "org.pentaho.repository.create", "org.pentaho.repository.execute",
      "org.pentaho.repository.use-shared-connections", "org.pentaho.scheduler.execute",
      "org.pentaho.scheduler.manage", "org.pentaho.security.administerSecurity", "org.pentaho.security.publish",
      "org.pentaho.helix.plugins.manage", "org.pentaho.platform.dataaccess.datasource.security.manage",
      "org.pentaho.platform.dataaccess.dataset.security.certify" );

    public Permission {
      keepAccessFrom = keepAccessFrom == null ? List.of() : List.copyOf( keepAccessFrom );
    }

    public Permission( String id, String name, List<String> defaultRoles ) {
      this( id, name, defaultRoles, null, Map.of(), Map.of(), false, List.of() );
    }

    public Permission( String id, String name, List<String> defaultRoles, String description,
                       Map<String, String> labels, Map<String, String> descriptions ) {
      this( id, name, defaultRoles, description, labels, descriptions, false, List.of() );
    }

    public Permission( String id, String name, List<String> defaultRoles, String description,
                       Map<String, String> labels, Map<String, String> descriptions, boolean keepAccess ) {
      this( id, name, defaultRoles, description, labels, descriptions, keepAccess, List.of() );
    }

    /**
     * The server permissions whose holders keep access on an upgrade or for a built-in plugin: none without
     * keepAccess, else keepAccessFrom, or Read Content and Schedule Content when it names none.
     */
    public List<String> keptFrom() {
      return !keepAccess ? List.of() : keepAccessFrom.isEmpty() ? CONTENT_USE : keepAccessFrom;
    }

    /** The label in the locale's language, else English. */
    public String label( Locale locale ) {
      return pick( labels, locale, name );
    }

    /** The description in the locale's language, else English (may be null). */
    public String description( Locale locale ) {
      return pick( descriptions, locale, description );
    }

    private static String pick( Map<String, String> texts, Locale locale, String english ) {
      if ( locale == null ) {
        return english;
      }
      String tag = locale.getLanguage() + ( locale.getCountry().isEmpty() ? "" : "-" + locale.getCountry() );
      String text = texts.get( tag );
      if ( text == null && "zh".equals( locale.getLanguage() ) ) {
        text = texts.get( "zh-CN" );
      }
      if ( text == null ) {
        text = texts.get( locale.getLanguage() );
      }
      return text != null ? text : english;
    }
  }

  /** The kinds of provided item a permission can guard, by their key in {@code provides}. */
  public enum ItemKind {
    CONTENT_TYPE( "contentTypes", Set.of( Action.VIEW, Action.RUN, Action.EDIT ) ),
    MENU( "menus", Set.of( Action.VIEW ) ),
    ADMIN_TAB( "adminTabs", Set.of( Action.VIEW ) ),
    NEW_ITEM( "newItems", Set.of( Action.EDIT ) ),
    SCHEDULE_TYPE( "scheduleTypes", Set.of( Action.RUN ) ),
    REST_PATH( "restPaths", Set.of( Action.VIEW, Action.RUN, Action.EDIT ) );

    private final String key;
    private final Set<Action> actions;

    ItemKind( String key, Set<Action> actions ) {
      this.key = key;
      this.actions = actions;
    }

    /** Its key in {@code provides}. */
    public String key() {
      return key;
    }

    /** The actions an item of this kind can be guarded for. */
    public Set<Action> actions() {
      return actions;
    }
  }

  /** What is done with an item, weakest first. Each action also needs {@link #VIEW}. */
  public enum Action {
    VIEW, RUN, EDIT;

    public String json() {
      return name().toLowerCase( Locale.ROOT );
    }
  }

  /** The HTTP methods that only read: by default they need {@link Action#VIEW} on a REST path, the rest EDIT. */
  public static final Set<String> SAFE_METHODS = Set.of( "GET", "HEAD", "OPTIONS" );

  /** The HTTP methods a REST path's {@code methods} may name. */
  public static final Set<String> HTTP_METHODS = Set.of( "GET", "HEAD", "OPTIONS", "POST", "PUT", "PATCH", "DELETE" );

  /**
   * A provided item and the permissions guarding it (CWBA-1112).
   *
   * @param guards the permission each action needs; an action not named takes the next weaker one named (edit from
   *               run, run from view)
   * @param methods for a REST path: the action each HTTP method needs; a method not named takes the default (GET, HEAD
   *                and OPTIONS view, the others edit)
   */
  public record Guarded( ItemKind kind, String id, Map<Action, String> guards, Map<String, Action> methods ) {

    public Guarded {
      guards = guards.isEmpty() ? Map.of() : Map.copyOf( new EnumMap<>( guards ) );
      methods = Map.copyOf( methods );
    }

    /** The permission the action needs on its own, after inheriting; empty when nothing guards it. */
    public Optional<String> permissionFor( Action action ) {
      for ( int i = action.ordinal(); i >= 0; i-- ) {
        String permission = guards.get( Action.values()[ i ] );
        if ( permission != null ) {
          return Optional.of( permission );
        }
      }
      return Optional.empty();
    }

    /** Every permission the action needs: its own and view's. Empty when the item is open for it. */
    public Set<String> required( Action action ) {
      Set<String> all = new LinkedHashSet<>();
      permissionFor( Action.VIEW ).ifPresent( all::add );
      permissionFor( action ).ifPresent( all::add );
      return Set.copyOf( all );
    }

    /** The action an HTTP method needs on this REST path. */
    public Action actionFor( String httpMethod ) {
      String method = httpMethod == null ? "" : httpMethod.toUpperCase( Locale.ROOT );
      Action declared = methods.get( method );
      if ( declared != null ) {
        return declared;
      }
      return SAFE_METHODS.contains( method ) ? Action.VIEW : Action.EDIT;
    }
  }

  public record DataFolder( String root, String path, boolean secret ) { }

  /** The permission with this id, if the plugin declares it. */
  public Optional<Permission> permission( String permissionId ) {
    return permissions.stream().filter( p -> p.id().equals( permissionId ) ).findFirst();
  }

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
