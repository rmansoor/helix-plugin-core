# Plugin Manager: plugin-author guide (CWBA-592)

This guide is for the people who build our own plugins: Studio, Helix server, and PDI step plugins. It covers how to
turn a plugin into a package the Plugin Manager installs. The format itself is in
[package-format.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/package-format.md), and the manifest schema is
[schema/helix-plugin.schema.json](https://github.com/rmansoor/helix-plugin-core/blob/main/schema/helix-plugin.schema.json). [examples/](https://github.com/rmansoor/helix-plugin-core/tree/main/examples) has one manifest per
kind. Connector plugins have their own
[connector author guide](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-author-guide.md).

## The short version

1. Add a `helix-plugin.json` manifest to the plugin's repository. Its `version` is `0.0.0`; the build fills in the
   real version.
2. Make the build lay out the plugin's files:
   - the server part as it goes into `pentaho-solutions/system/<id>/`;
   - the PDI part as it goes into a Kettle `plugins/<folder>/`.
3. In the release workflow, call the `build-hpk` action, then `sign-hpk`.
4. Test the package with `helix-plugins verify` and an install on a scratch server or PDI.

## Choosing the id and kind

- **`id`:** lower-case letters, digits and `-`, starting with a letter, 2 to 64 characters. It is the plugin's folder
  in `system/` on the server, so keep the folder name the plugin has today. Changing the id makes it a different
  plugin to the manager.
- **`kind`:**

| kind | When | Parts |
|---|---|---|
| `server` | the plugin runs only in the Helix server | `server/` |
| `pdi` | the plugin adds steps or job entries to Kettle only | `pdi/` |
| `both` | server pages and Kettle steps, released together (Studio Pipelines, helix-tray) | `server/` and `pdi/` |
| `library` | shared code that plugins carry their own copy of (studio-common) | none needed |

  On a Helix server, the `pdi/` part of a `pdi` or `both` package is also installed into the server's Kettle plugins
  folder, so pipelines run with the same steps on the server as on the workers (CWBA-589).
- **`pdi.folder`:** the folder name under the Kettle plugins folder, when it isn't the id. Two plugins can't use one
  folder.

## Writing the manifest

```json
{
  "manifestVersion": 1,
  "id": "studio-pipelines",
  "name": "Studio Pipelines",
  "version": "0.0.0",
  "vendor": "Helix",
  "description": "Design and run PDI pipelines in the browser.",
  "kind": "both",
  "license": "helix.studio-pipelines",
  "requires": { "helix": ">=1.0.0 <2.0.0", "kettle": ["11.1"], "java": 17 },
  "provides": { "contentTypes": ["ktr", "kjb"], "restPaths": ["/plugin/studio-pipelines/api"],
                "bundles": [{ "id": "studio-common", "version": "0.2.0" }] },
  "data": [{ "root": "system", "path": "studio-secrets", "secret": true }],
  "pdi": { "folder": "studio-pipelines-steps" }
}
```

The reader is strict: an unknown field, a missing required field or a bad value refuses the whole package. Check
yours with `helix-plugins verify` (below) before a release.

### requires: what it needs

- **`helix`:** the Helix versions it runs on, as a range. Required for `server` and `both`. Use an upper bound at the
  next major version: `>=1.0.0 <2.0.0`.
- **`kettle`:** the Kettle lines its PDI part is built for, such as `["10.1", "11.1"]`. Required for `pdi` and
  `both`. If the jars differ between lines, build one package per line.
- **`java`:** the lowest Java feature version, such as `17`.
- **`libraries`:** server libraries it needs, checked against the server's `provides.json`. Give a `name`, a `version`
  range, and, for a patched library, the `sha256` of each accepted build. A patched jar keeps the stock version
  number, so the version alone can't tell them apart.
- **`plugins`:** other plugins that must be installed, with a version range. A plugin that others need can't be
  removed while they are installed.

Ranges: `>=1.0.0 <2.0.0`, `^0.2.0`, `~1.2.0`, `1.2.3`, `*`. A `-SNAPSHOT` build counts as its release when the
requirements are checked.

### provides: what it adds

- **What to list:** content types, menu ids, admin tabs, REST paths, steps, job entries and connectors.
  - The manager refuses a second plugin that claims the same thing, so list only ids your plugin owns.
  - Leave out shared overlay ids, such as `launch`.
- **`bundles`:** libraries the plugin carries its own copy of, such as studio-common. The manager warns when installed
  plugins carry different versions of one library.

### settings and data: what must survive

- **`settings`:** files in the plugin's own folder that hold an administrator's settings, such as `settings.xml`.
  They are carried over on upgrade and roll back. Anything not listed is replaced by the new version's files.
- **`data`:** folders that hold user data or secrets. Each entry has:
  - `root`: `system`, `plugin`, `kettle-home` or `repository` (the server's repository, a path below `etc/`, deleted by the server at its next start);
  - `path`;
  - `secret: true` for secrets.

  Removing the plugin keeps them unless the administrator asks for "Remove data too". Data with root `plugin` is
  carried over on upgrade. List every folder that a user would hate to lose.

### license

The license id that unlocks the plugin, such as `helix.studio-reporting` or `plugin.cdc`. Use `none` only for plugins
that need no license. The id must match the entitlement the license service issues. Don't invent a new one; ask the
licensing owner.

### safety

`"safety": "sign-in"` marks a plugin that takes part in signing in, such as SSO. The manager then changes it only after
a local administrator shows they can sign in without it. Use it for anything that can lock users out.

## Permissions

Give the plugin's items permissions in `helix-plugin.json`: declare them in `permissions`, and name them in the
`guards` of the items they protect (file types, menus, New items, admin tabs, schedule types, REST paths). The server
hides what a user may not use and refuses their REST calls with 403; no plugin code is needed for that. The format and
the rules are in [package-format.md, Permissions and guards](package-format.md#permissions-and-guards).

- **Default roles** get a permission when the plugin is first installed. A plugin that ships inside the server instead
  gives each new permission to the roles that could already use content, so nobody loses access on upgrade.
- **Administrators only**: leave `defaultRoles` empty (`[]`). The permission then goes to no role, on first install
  and on every upgrade, also for a plugin that ships inside the server; administrators hold every permission anyway.
  Use it for actions that need an administrator's choice of who may do them, such as Studio Pipelines' "Run code steps
  on workers" (`pipelines.code`). The server records the decision as `admins-only`. An administrator gives it to roles
  on the Roles screen.
- **Use a permission of a plugin you require** (a designer following its runtime's permissions): list it under that
  plugin's `requires.plugins` entry, in `permissions`, and name it in your guards. Don't declare it yourself. It stays
  the other plugin's, and your guarded items stay closed while that plugin is missing or off. See
  [Permissions of a required plugin](package-format.md#permissions-of-a-required-plugin).
- **Check in code** what a path can't express with `PermissionService`.

## Platform hooks a plugin can use

- **Account changes:** to hear when a user's password, roles or single sign-on account change, or a user is removed
  or created, publish an `IUserAccountListener`. The platform's developer guide explains what fires, when, the rules
  for a listener and how to catch changes made while your plugin wasn't running:
  [Plugin developer guide: hearing about account changes](https://github.com/rmansoor/pentaho-platform/blob/helix-rebrand/docs/plugin-account-changes.md)
  (CWBA-836).

## Laying out the parts

- **`server/`** is exactly what goes into `pentaho-solutions/system/<id>/`: `plugin.xml`, `lib/`, `resources/`, and
  the rest. Build it the way the plugin's assembly builds that folder today.
- **`pdi/`** is exactly what goes into `plugins/<folder>/`: the plugin jar and its `lib/`.
- **Only plain files.** Links and special files are refused. Empty folders aren't kept, and no file is executable.
- **Don't ship server libraries.** Put the server's own libraries in `requires.libraries`, not in `server/lib`.
- **The SBOM** (`sbom.json`, CycloneDX) lists what the package ships. `cyclonedx-maven-plugin` makes one.

## Building and signing in CI

```yaml
- uses: actions/setup-java@v5
  with: { distribution: temurin, java-version: '21' }
- id: hpk
  uses: rmansoor/helix-plugin-core/.github/actions/build-hpk@main
  with:
    manifest: helix-plugin.json
    version: ${{ steps.version.outputs.version }}
    server: target/hpk/server          # and/or  pdi: target/hpk/pdi
    sbom: target/bom.json
    out: dist
- uses: rmansoor/helix-plugin-core/.github/actions/sign-hpk@main
  with:
    package: ${{ steps.hpk.outputs.package }}
    key: ${{ secrets.HELIX_PLUGIN_SIGNING_KEY }}
```

- **The writer checks as it builds.** It refuses a manifest the reader would refuse, and reads the package back
  before it writes it.
- **Builds repeat.** The same input gives the same bytes, so you can compare two builds.
- **Signing:** packages are signed with cosign and the company key in the key service. The action signs, checks the
  signature and adds `SHA256SUMS.sig`. Nothing about the key goes into any repository; the workflow uses the secret
  only. See [signing.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/signing.md).
- **Unsigned builds** are for development. Until a release is signed, test with `allow-unsigned=true` on a scratch
  installation only.

## Testing a package

```
helix-plugins --server <scratch>/pentaho-solutions/system verify dist/my-plugin-1.0.0.hpk
helix-plugins --server <scratch>/pentaho-solutions/system install dist/my-plugin-1.0.0.hpk --yes
# start the scratch server; the Plugins page should say Running
pdi-plugins --pdi <scratch>/data-integration/plugins --kettle-line 11.1 install dist/my-steps-1.0.0.hpk --yes
```

On a server, `helix-plugins --server` stages a `pdi` or `both` package's steps into `system/kettle/plugins/` too.

Before a release, check:
- `verify` exits 0 on a server or PDI of each version and Kettle line you claim, and 4 on one you don't claim.
- An upgrade from the last release keeps the files in `settings` and the folders in `data`.
- A roll back after the upgrade gives the old version back, working.
- Remove, then install again, finds the data again.
- On a Helix server, a `pdi` or `both` package puts its steps into `system/kettle/plugins/`, and a pipeline that uses
  them runs on the server.

## Versions

- **Use semantic versions.** An upgrade must be newer than what is installed. The manager never installs an older
  version, except through a roll back.
- **When `requires` changes,** raise the version: requirements are checked against the version's manifest.
- **Don't rename `id` or `pdi.folder`** between versions.

## Designer overlays

A step or job entry plugin can give its settings titles, widgets and tabs in the Pipeline Designer by shipping an
overlay in its jar, without a Studio Pipelines release. See [designer-overlays.md](designer-overlays.md).
