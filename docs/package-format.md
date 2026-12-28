# Helix plugin package format, version 1 (CWBA-551)

One file per plugin version: `<id>-<version>.hpk`, a zip. The Helix server, the `helix-plugins` and `pdi-plugins`
command lines, the PDI designer and Tray all read the same file.

## Layout

| Entry | Required | What |
|---|---|---|
| `helix-plugin.json` | yes | The manifest (below). |
| `server/` | kind `server`, `both`; may be in `library` | The contents of `pentaho-solutions/system/<id>/`. |
| `pdi/` | kind `pdi`, `both`; may be in `library` | The contents of the Kettle plugin folder `plugins/<pdi.folder or id>/`. |
| `SHA256SUMS` | yes | One line per other file in the package except `SHA256SUMS.sig`: `<sha256 hex>  <path>`, sorted by path, `\n` line ends. |
| `sbom.json` | yes | A CycloneDX software bill of materials for what the package ships. |
| `SHA256SUMS.sig` | yes (H0.4) | A detached signature over the bytes of `SHA256SUMS`. Because `SHA256SUMS` covers every other file, the signature covers the whole package. Signing is described in CWBA-553. |

Nothing else may be at the top level. Every entry must:

- use forward slashes, with no leading `/`, no drive letter, no `.` or `..` segment and no backslash;
- be a plain file or a folder (no links, no devices);
- be listed in `SHA256SUMS` with its checksum (folders aren't listed).

The file name's `<id>` and `<version>` must equal the manifest's. Readers also enforce size limits (the whole
package, each file and the number of entries) so a package can't fill a disk when unpacked; the limits are settings of
the reader, not part of the format.

### Installed checksums

When a package is installed, the plugin manager writes `.helix-files.sha256` into the plugin's folder: the lines of
`SHA256SUMS` for the installed part (`server/` or `pdi/`), with that prefix removed, in the same format. It moves with
the folder on upgrade, rollback and removal. A worker that loads a server's connectors from the server's folder (the
bundled Tray worker, CWBA-799) loads a connector only when its `connector.json` and `lib/*.jar` match these lines,
with no jar missing or extra. A package may not carry a file of that name.

## The manifest, `helix-plugin.json`

The JSON schema is [schema/helix-plugin.schema.json](../schema/helix-plugin.schema.json) (`manifestVersion` 1). A
reader refuses a manifest whose `manifestVersion` it does not know, and any field the schema doesn't name. Examples
for each kind are in [examples/](../examples).

| Field | What |
|---|---|
| `manifestVersion` | `1`. |
| `id` | `^[a-z][a-z0-9-]{1,63}$`. It is also the folder name: `system/<id>/` on the server. |
| `name`, `vendor`, `description` | Shown on the Plugins page. |
| `version` | Semantic version (`0.1.0`, `1.2.0-rc.1`). |
| `kind` | `server`, `pdi`, `both` (a server part and a PDI part) or `library` (shared code). A library with no part for the installation (studio-common has none) installs nothing: the plugins that use it carry their own copy and list it in `provides.bundles`, not in `requires.plugins`, so they install on their own. |
| `license` | The license id that unlocks the plugin (`helix.studio-reporting`, `plugin.cdc`) or `none`. |
| `requires.helix` | Helix versions it runs on, a range. Required for `server` and `both`. |
| `requires.kettle` | Kettle lines its PDI part is built for (`["10.1", "11.1"]`). Required for `pdi` and `both`. |
| `requires.java` | Lowest Java feature version. |
| `requires.libraries` | Server libraries it needs, checked against the server's `provides.json` (CWBA-554): `name`, a `version` range and optionally the `sha256` of accepted builds (the patched libraries keep one SNAPSHOT version, so the version alone can't tell a patched jar from a stock one). |
| `requires.plugins` | Other plugins that must be installed: `id`, a `version` range, and `permissions`: permissions that plugin declares and this one's guards use (see [Permissions of a required plugin](#permissions-of-a-required-plugin)). |
| `provides` | `contentTypes`, `menus`, `adminTabs`, `newItems`, `scheduleTypes`, `restPaths`, `steps`, `jobEntries`, `connectors`: what it adds, so the manager can refuse two plugins that claim the same thing. An entry of the first six may be an object naming the permissions that guard it (see [Permissions and guards](#permissions-and-guards)). `connectors` names the connectors in `server/connectors/<id>/` ([connector-format.md](connector-format.md)). `designerOverlays` lists the Pipeline Designer overlays it ships for its own `steps` and `jobEntries`, as `{"kind": "step" or "entry", "id": ...}`; each must be in a jar of `pdi/` ([designer-overlays.md](designer-overlays.md)). `bundles`: libraries it carries its own copy of (`studio-common`), so the manager can warn when installed plugins carry different versions. |
| `permissions` | Permissions it offers: `id`, `name` and `description` (English), `labels` and `descriptions` (de, es, fr, zh-CN), `defaultRoles` (given the permission when the server first sees it; empty: administrators only, also on upgrade), `keepAccess` and `keepAccessFrom` (see below). See [Permissions and guards](#permissions-and-guards). |
| `settings` | Files in its own folder that hold an administrator's settings. They are carried over on upgrade and roll back. |
| `data` | Folders that hold user data or secrets (`root`: `system`, `plugin`, `kettle-home` or `repository`; `path`; `secret`). `repository` is the server's repository, with `path` below `etc/` (`etc/datasets/secure/vfs-connections.json`); the apply step can't reach it, so it writes the path to `.plugin-manager/repository-cleanup.json` and the server deletes it once its repository is up (CWBA-573). An install of the same plugin before that cancels it. Removing the plugin never deletes them unless "Remove data too" is chosen. |
| `pdi.folder` | Folder name under the Kettle plugins folder, when it isn't the id. |
| `replaces` | Ids the plugin had before it was renamed. What the server keeps for an old id passes to the plugin: its permissions stay reserved for it, with their role assignments. Without it, a renamed plugin is refused when it declares a permission kept for its old id. |
| `safety` | `sign-in`: the plugin takes part in signing in, so it is disabled, removed or upgraded only after a local administrator sign-in without it is shown to work (CWBA-562). |

### Version ranges

Space-separated comparators that must all hold: `>=1.0.0 <2.0.0`, `^0.2.0` (same major; for `0.x`, same minor),
`~1.2.0` (same minor), `1.2.3` or `=1.2.3`, and `*`. Versions with four parts (`11.1.0.0`, the platform's numbering)
are allowed in ranges for `requires.libraries`. A development build counts as its release when the manager checks
requirements: a server at Helix `1.0.0-SNAPSHOT`, a library at `11.1.0.0-SNAPSHOT` and a needed plugin at `0.2.1-SNAPSHOT`
meet `>=1.0.0`, `>=11.1.0.0` and `^0.2.0`.

### What `menus` lists

Only ids the plugin owns. Some overlay ids are shared on purpose: every Studio plugin adds to the overlay `launch`.
Shared ids are left out, or every such plugin would clash with the others.

### Permissions and guards

A plugin offers permissions, and says which of its items each one guards (CWBA-1112). The server lists the permissions
on the Roles screen in the user's language, gives them to `defaultRoles` the first time the plugin is installed (never
again: an administrator who takes one away keeps it away; with `defaultRoles` empty no role gets it, on install or
upgrade, and only administrators hold it), and enforces the guards itself: an item the user may not
see is hidden, and a REST call they may not make is refused with 403. No plugin code is needed for that.

An entry of `contentTypes`, `menus`, `adminTabs`, `newItems`, `scheduleTypes` or `restPaths` is either a string (open
to everyone, as before) or an object with its id (`path` for a REST path) and `guards`, the permission each action
needs:

| Kind | `view` | `run` | `edit` |
| --- | --- | --- | --- |
| `contentTypes` | listed in browse and search, opened read-only | run, schedule, export | create, edit, save, publish |
| `menus`, `adminTabs` | shown | | |
| `newItems` (the overlay item's `helix-item` id) | | | shown |
| `scheduleTypes` (schedules that aren't a file) | | offered | |
| `restPaths` | by `methods` | by `methods` | by `methods` |

- An action the item doesn't name takes the next weaker one it names: `edit` from `run`, `run` from `view`.
- Every action also needs `view`'s permission, so a user who may edit but not view sees nothing.
- A REST path's `methods` maps HTTP methods to actions: `{"POST": "run"}` for a path where a POST starts a run. A
  method it doesn't name needs `view` for GET, HEAD and OPTIONS, and `edit` for the others. Part of a path that needs
  other permissions is another entry with the longer path: the longest match decides.

```json
"provides": {
  "contentTypes": [{ "id": "ktr", "guards": { "view": "pipelines.use", "edit": "pipelines.design" } }],
  "restPaths": [
    { "path": "/api/pipeline-runs", "guards": { "view": "pipelines.use", "run": "pipelines.use" }, "methods": { "POST": "run" } }
  ]
},
"permissions": [
  { "id": "pipelines.use", "name": "Use pipelines", "labels": { "de": "Pipelines verwenden", "es": "…", "fr": "…", "zh-CN": "…" },
    "defaultRoles": ["Data Engineer"] }
]
```

The manager refuses at staging: a guard naming a permission the plugin doesn't declare, an action the kind doesn't
have, a `methods` entry that isn't an HTTP method or whose action nothing guards, a label in another language or longer
than 80 characters, and a permission declared twice. `examples/permission-test-plugin.json` has one guarded item of each
kind. The server also refuses a permission id that is one of its own, that another plugin declares, or that it keeps
for a removed plugin's role assignments (unless the plugin `replaces` that plugin).

A plugin's own code checks a permission with `PermissionService` (`com.crosswalkdata.helix.permissions`), found with
`PentahoSystem.get( PermissionService.class )`: `isAllowed`, `require` (throws `PermissionDeniedException`, HTTP 403)
and `isAllowed( item, action )` for an item's guards. A permission no installed plugin declares is never held, also by
administrators. A `null` service is an older server: treat every permission as not held.

**Who gets a new permission.** When the server first sees a permission, it gives it to the permission's
`defaultRoles` (none: administrators only). Set `keepAccess: true` on a permission that guards content people could
already use: then, where the plugin was on the server before the permission existed (an upgrade, or a plugin that
ships with the server), every role that holds Read Content or Execute Schedules gets it as well as `defaultRoles`,
so nobody loses access. Leave it out for anything an administrator should hand out, such as an administration or code
permission: then only `defaultRoles` get it, also on an upgrade. A fresh install through the Plugin Manager always
gives `defaultRoles`.

`keepAccessFrom` (with `keepAccess: true`) names other server permissions whose holders keep access, in place of Read
Content and Execute Schedules. An administration page used today by everyone with Administer Security declares, for
example, `"keepAccess": true, "keepAccessFrom": ["org.pentaho.security.administerSecurity"], "defaultRoles": []`: on
an upgrade the roles with Administer Security get it, and nobody else. Only the server's own permissions may be named
(`org.pentaho.repository.read`, `.create`, `.execute`, `.use-shared-connections`, `org.pentaho.scheduler.execute`,
`.manage`, `org.pentaho.security.administerSecurity`, `.publish`, `org.pentaho.helix.plugins.manage`,
`org.pentaho.platform.dataaccess.datasource.security.manage`, `org.pentaho.platform.dataaccess.dataset.security.certify`);
another plugin's permission or an unknown name is refused.

Older Plugin Managers refuse a manifest that uses guards, `newItems`, `scheduleTypes` or permission labels (unknown
key), so such a plugin states the Helix version that reads them in `requires.helix`.

#### Permissions of a required plugin

One product can be two plugins: a runtime that opens a file type and a designer that adds a New item and its own file
type. Both should follow the same permissions (CWBA-1116). A guard may therefore name a permission of a plugin this one
requires, when that `requires.plugins` entry lists it in `permissions`:

```json
"requires": {
  "plugins": [{ "id": "reporting", "version": ">=1.0.0", "permissions": ["reporting.use", "reporting.design"] }]
},
"provides": {
  "contentTypes": [{ "id": "xtable", "guards": { "view": "reporting.use", "edit": "reporting.design" } }]
}
```

- The permission stays the declaring plugin's. Only that plugin seeds it and names its default roles, and its labels
  come from that plugin's manifest. The requiring plugin may not declare it too; the reader refuses that.
- The reader refuses a guard naming a permission that the plugin neither declares nor lists under `requires.plugins`.
- At staging, the manager refuses a plugin whose required plugin is missing or doesn't declare a listed permission.
  It also refuses an upgrade of the required plugin that drops a permission another plugin lists.
- If the declaring plugin is removed or turned off, its permission is undefined, so every guard that names it
  refuses, also for administrators. The requiring plugin's items stay closed until the declaring plugin is back.

## Today's plugins, described

Checked against the plugins as installed on a Helix server and in their repositories (2026-12-21). The ids are the
`system/` folder names they have today, so no plugin is renamed by the move to packages.

| Plugin | Kind | requires | provides | settings / data |
|---|---|---|---|---|
| studio-reporting | server | helix; classic-core, classic-extensions-olap4j | content type `xtable`; bundles studio-common | data `system/studio-secrets` (secret) |
| analytics-studio | server | helix; mondrian (to confirm in CWBA-569) | content type `xview`; bundles studio-common | data `system/studio-secrets` (secret) |
| studio-dashboards | server | helix | content type `xboard`; bundles studio-common | settings `settings.xml`; data `system/studio-dashboards-settings` |
| studio-models | server | helix; pentaho-metadata, mondrian (to confirm in CWBA-569) | menus; bundles studio-common | data `system/studio-secrets` (secret) |
| studio-pipelines | both | helix; kettle 11.1 | content types `ktr`, `kjb`; bundles studio-common | data `system/studio-secrets` (secret) |
| studio-common | library | helix | (bundled by the five above) | |
| helix-sso | server, `safety: sign-in` | helix | admin tab `sso`, REST `/plugin/helix-sso/api` | settings `sso.properties` |
| helix-tray | both (Carte worker plugin) | helix; kettle 10.1, 11.1 | admin tab `tray` | settings `tray.properties` |
| cdc-plugin | pdi | kettle line(s) | step `CdcInput` | |
| parquet-plugin | pdi | kettle line(s) | its steps | |
| data-masking-plugin | pdi | kettle line(s) | its steps | |
| data-profiling-plugin | pdi | kettle line(s) | its steps | |
| data-quality-plugin | pdi | kettle line(s) | its steps | |
| rest-api-plugin | pdi | kettle line(s) | its steps | |
| secrets-manager-plugin | pdi | kettle line(s) | its steps | data in `kettle-home` if it keeps a local store |

The PDI plugins get one package per Kettle line where their jars differ (CWDI-359); their step ids are filled in when
each repository writes its manifest. Each plugin's `license` is its entitlement id (the PDI plugins already use
`plugin.<name>`, for example `plugin.cdc`).

## Building a package (CWDI-359)

`PackageWriter` in the library builds a package; release workflows call it through the composite action
[`.github/actions/build-hpk`](../.github/actions/build-hpk/action.yml), then sign the result with `sign-hpk`:

```yaml
- uses: actions/setup-java@v5           # Java 17 or later
  with: { distribution: temurin, java-version: '21' }
- id: hpk
  uses: rmansoor/helix-plugin-core/.github/actions/build-hpk@main
  with:
    manifest: helix-plugin.json          # kept in the plugin's repository
    version: ${{ steps.version.outputs.version }}   # written into the manifest; the file in the repository keeps 0.0.0
    pdi: target/hpk/pdi                  # the contents of plugins/<id>/ (or server: for system/<id>/)
    sbom: target/bom.json                # CycloneDX, for example from cyclonedx-maven-plugin
    out: dist
# then sign-hpk with package: ${{ steps.hpk.outputs.package }}
```

The writer:

- takes every plain file under the part folders (a link or special file is refused; empty folders are not kept);
- writes the manifest in one fixed layout, with the version given, and refuses a manifest the reader would refuse;
- writes `SHA256SUMS` sorted by path;
- stores entries sorted by path, all with the time 1980-01-01 12:00 and no extended-time field, so the same input
  built with the same Java gives the same bytes in any time zone;
- reads the package back with `PluginPackage.open` before it replaces an existing file of the same name.

Unix file modes are not stored: a package carries no executable files.
