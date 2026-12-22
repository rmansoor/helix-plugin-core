# Plugin Manager: administrator guide (CWBA-592)

This guide is for administrators of a Helix server or a PDI installation. It covers how to install, upgrade, remove,
turn off and roll back plugins: on the Plugins page, with the `helix-plugins` and `pdi-plugins` command line, with a
`plugins.yaml` file, and with offline bundles. The reference documents next to it give the details:
[command-line.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/command-line.md), [wanted-state.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/wanted-state.md), [staging.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/staging.md),
[package-format.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/package-format.md) and [signing.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/signing.md).

## What to know first

- **A plugin is one file.** Each plugin version is a package, `<id>-<version>.hpk`. It holds a manifest that says what
  the plugin needs and adds, the plugin's files, and a signature over all of it.
- **Changes apply at the next start.** The Plugin Manager never changes a plugin that a running server or PDI has
  loaded. You *stage* a change (install, upgrade, remove, roll back, turn off or on), and it is applied at the next
  start, before any plugin loads. Until then the Plugins page says "Restart needed", and you can cancel the change.
- **Only signed packages install.** A package must be signed by a key in the installation's trusted-keys list.
  Unsigned packages install only on a development installation (see [Settings](#settings)).
- **Requirements are checked first.** These are the Helix version, the Kettle line, Java, the server libraries, and
  other plugins it needs. A package that doesn't fit is refused with the reason, and nothing changes.
- **One previous version is kept.** An upgrade or a removal keeps the version before it, so you can roll back to it.
- **Data is kept.** Removing a plugin keeps the data folders its manifest names (settings, secrets, user data), unless
  you ask for "Remove data too" and type the plugin id to confirm.
- **The server always starts.** A change that can't be applied is kept aside and recorded, and the server starts
  without it.

### Where plugins go

| Installation | Package part | Folder |
|---|---|---|
| Helix server | `server/` | `pentaho-solutions/system/<id>/` |
| Helix server, the steps of PDI plugins (CWBA-589) | `pdi/` | `pentaho-solutions/system/kettle/plugins/<folder>/` |
| PDI (Spoon, Pan, Kitchen, Carte) | `pdi/` | `data-integration/plugins/<folder>/` |

A package's `kind` says which parts it has:
- `server`: a server part only.
- `pdi`: PDI steps only.
- `both`: both parts. Studio Pipelines is one: it has server pages and steps.
- `library`: shared code that other plugins carry their own copy of. It is never installed on its own.

On a Helix server, a `pdi` or `both` package also puts its steps into the server's own Kettle plugins folder. A
pipeline then has the same steps on the server as on the workers. Remove, roll back and cancel cover both parts.

The Plugin Manager keeps its own files in a `.plugin-manager` folder in each of these places: waiting changes, the
kept previous versions, what is installed and the history. Kettle doesn't look for plugins in that folder.

## Who may do what

- **The Plugins page and the API** need the **Manage Plugins** permission. Administrators have it.
- **Scripts** use a token for a *script account*, made on the Tokens for scripts page (see
  [Scripts and CI](#scripts-and-ci)). A token works for the Plugin Manager API only.
- **The command line on the installation's folders** needs write access to those folders. Its changes are recorded
  as `os:<user name>`.
- **Plugins that take part in signing in** have `safety: sign-in` in their manifest; helix-sso is one. They are
  upgraded, removed, rolled back or turned off only from the Plugins page. First you show that a local administrator
  can sign in without them: the page asks for that account's password, and the ticket is good for ten minutes. This
  keeps a bad change from locking everyone out. The command line and plugins.yaml refuse these changes (exit code 6).
  plugins.yaml may still install such a plugin when it is missing.

## On the Plugins page

Administration > Plugins lists every plugin on the server:
- **Name and version.**
- **Where it came from:** "Plugin Manager" with who installed it, when, and the package checksum, or "Built in" for
  plugins that came with the server.
- **Status:** Running, Failed (with the reason from the last start), Turned off, or Restart needed.

Plugins that only add PDI steps are labelled "PDI steps, in the server's Kettle plugins". Kettle loads them when it
starts.

- **Install or upgrade:** choose **Install or upgrade…** and pick the `.hpk`. The page first checks the package and shows
  what would change:
  - the action (install, or upgrade from which version) and the version;
  - the checksum and who signed it;
  - what it requires, and which data folders it keeps;
  - any warnings.

  Nothing is staged until you confirm. A package that fails a check is refused with the reason.
- **Turn off / Turn on:** the plugin stays installed with its files and data, but doesn't load from the next start.
  This is not offered for plugins with only PDI steps.
- **Roll back:** shown when a previous version is kept. It puts that version back at the next start, with its own
  settings.
- **Remove:** takes the plugin out at the next start. Its folder becomes the kept previous version, so a removal can
  be rolled back too.
  - Its data folders are kept unless you tick "Remove data too" and type the plugin id.
  - It is refused while another installed plugin needs it.
  - For a connector plugin, it is refused while a saved connection uses its connectors. Connector plugins have their own
    [administrator guide](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-admin-guide.md).
- **Waiting changes:** a banner lists what the next start will do. Each waiting change can be cancelled.

After a restart, each plugin the start put in place is checked: did it load? One that didn't is marked Failed, and
an entry is recorded. With `auto-rollback=true` in the settings, a failed upgrade is rolled back by itself at the
following start.

## The command line

`helix-plugins` works on a Helix server and `pdi-plugins` on a PDI installation. They are the same tool. It works on
the installation's folders, so it needs no network, and the installation may be stopped. It needs Java 17 or later.

```
helix-plugins --server <pentaho-solutions/system> <command> [options]
pdi-plugins   [--pdi <data-integration/plugins>]   <command> [options]
helix-plugins --url <https://host/pentaho> --account <script account> --token-file <file> <command>   # online
```

### Commands

| Command | What it does | Exit codes |
|---|---|---|
| `list` | the plugin folders, with id and version for those the manager installed, and waiting changes | 0 |
| `status` | waiting changes, an apply cut off by a crash, changes that failed | 0; 2 when nothing waits |
| `plan` | what the next start will apply | 0; 2 when nothing waits |
| `plan <plugins.yaml>` | what it takes to match a plugins.yaml, every package checked as for an install; changes nothing | 0 changes; 2 all in place; 4 something can't be matched or is refused; 1 bad file |
| `apply <plugins.yaml>` | pdi-plugins only: stages and applies what it takes to match a plugins.yaml, while nothing runs (start-up scripts) | 0; 2; 4 something can't be matched or is refused; 6 something runs |
| `verify <file.hpk>` | checks a package as `install` would, and stages nothing | 0; 4; 5 |
| `install <file.hpk>` (or `--file <file.hpk>`) | stages an install | 3; refused: 4, 5 or 6 |
| `install --bundle <bundle.zip>` | stages the installs and upgrades an offline bundle's plugins.yaml needs | 3; 2; refused: 4 or 5 |
| `upgrade <file.hpk>` | stages an upgrade to a newer version; an older one is refused (use `rollback`) | 3; refused: 4, 5 or 6 |
| `remove <id> [--remove-data]` | stages taking a plugin out; its data is kept unless `--remove-data` | 3; refused: 4 or 6 |
| `rollback <id>` | stages putting the kept previous version back | 3; refused: 4 or 6 |
| `cancel <id>` | drops a waiting change | 0; 2 when none waited |
| `apply` | applies waiting changes now; only while nothing runs from the installation | 0; 1 if one failed; 2; 6 while it runs |
| `bundle --for <plugins.yaml> --out <bundle.zip>` | collects the packages a plugins.yaml needs, for a site without internet; needs no installation | 0; 4 when a package is missing |

`install <id>@<version>` needs the online catalog, which comes later. It is refused offline.

### Exit codes

| Code | Meaning |
|---|---|
| 0 | Done. |
| 1 | Error: bad arguments, a question that couldn't be answered, an apply that failed, or (online) a wrong, expired or revoked token. |
| 2 | Nothing to do. |
| 3 | Done, and a restart is needed for it to apply. |
| 4 | A requirement is not met: Helix version, Kettle line, Java, a library or another plugin, or a clash with what is installed. |
| 5 | The signature or a checksum failed, or the package is unsigned. |
| 6 | Refused by a safety rule: a sign-in plugin, or `apply` while the installation runs. |

The server and the command line give the same reason for the same package.

### Options

- `--yes` (`-y`): no questions. Without a terminal, or with `--json`, these commands need it: `install`, `upgrade`,
  `remove` and `rollback`. Without it they change nothing. With `--remove-data` on a terminal, you type the plugin id.
- `--json`: one JSON object on standard output, for scripts: `command`, `installation`, `kind`, what was found,
  `warnings`, `refusals` (each with a `reason` and a `message`), `error` and `exitCode`.
- `--kettle-line <9.4|10.1|11.1>` (PDI): the Kettle line, when it can't be read from `lib/kettle-core-*.jar`.

### The server's PDI steps

On a server, the command line works on both places a package can go, as the server's own Plugin Manager does. A
package's `server/` part is staged into `pentaho-solutions/system/`, and its `pdi/` part into the server's Kettle
plugins folder, `pentaho-solutions/system/kettle/plugins/`. So `helix-plugins --server` installs `server`, `pdi` and
`both` packages whole. If one part is refused, the other part is taken back and nothing waits.

- `remove`, `rollback` and `cancel` act on every part the plugin has.
- `upgrade` decides per part: a new version may add a part the installed one did not have.
- `list` shows the plugins the manager put into `kettle/plugins` (with `parts` in `--json`), but not Kettle's own
  plugins there.
- `status`, `plan` and `apply` cover both places. Don't use `apply` while the server runs. Let the next start apply it.

### Examples

```
helix-plugins --server /opt/pentaho-server/pentaho-solutions/system list
helix-plugins --server /opt/pentaho-server/pentaho-solutions/system verify studio-reporting-1.1.0.hpk
helix-plugins --server /opt/pentaho-server/pentaho-solutions/system upgrade studio-reporting-1.1.0.hpk --yes
helix-plugins --server /opt/pentaho-server/pentaho-solutions/system plan
pdi-plugins install cdc-plugin-1.2.0.hpk --yes                  # $PDI_HOME/plugins, or ./plugins in data-integration
pdi-plugins apply                                               # with Spoon, Pan, Kitchen and Carte stopped
```

## plugins.yaml: the plugins a server must have

A `plugins.yaml` file lists the plugins and versions an installation must have, and where their packages are. The
server reads `pentaho-solutions/system/plugins.yaml`, or the file named by `HELIX_PLUGINS_FILE`, at every start. It
stages what is needed to match the file, and applies it in the same start. A Docker image, a config map or an Ansible
role can carry the file.

```yaml
packages: /opt/helix/packages        # folder of .hpk files; relative paths are from this file's folder
plugins:
  studio-reporting: 1.1.x
  cdc-plugin: ^1.2.0
  old-reports: { version: ^3.0.0, keep-installed: true }
remove-others: false                 # the default; true removes Plugin Manager plugins that aren't listed
```

- **Missing plugins** are installed from the newest package in range.
- **Out-of-range plugins** are upgraded. A plugin already in range is left alone.
- **No downgrades:** plugins.yaml never goes back to an older version.
- **Built-in plugins** are never removed. Sign-in plugins are installed when missing, but never changed this way.
- **Problems don't stop the start.** Anything that can't be matched is reported on the Plugins page and in the log,
  the rest goes ahead, and every start tries again.

PDI and Carte machines use the same file (`data-integration/plugins.yaml`, or `HELIX_PLUGINS_FILE`) with the same
checks: Kettle applies it at its start, or a start-up script runs `pdi-plugins --pdi data-integration/plugins apply
plugins.yaml`.

Check a file before you use it: `helix-plugins --server <system> plan plugins.yaml`. All the rules are in
[wanted-state.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/wanted-state.md).

## Sites without internet: offline bundles

Make the bundle where the packages are, then copy the one file across:

```
helix-plugins bundle --for plugins.yaml --out bundle.zip
helix-plugins --server <pentaho-solutions/system> install --bundle bundle.zip --yes
```

- Every package is checked against the bundle's own list of checksums, and then signed as for any install.
- A bundle with a missing or changed package is refused as a whole (exit code 5).
- To have the server match the bundle at every start, unzip it next to the server and point `HELIX_PLUGINS_FILE` at
  its plugins.yaml.

## Scripts and CI

Use the online mode, so the server keeps running and nobody touches its folders by hand:

1. On Administration > Plugins > Tokens for scripts, make a token for a script account (a name such as
   `deploy-bot`, not a person). It is shown once.
2. Save it in a file only you can read (`chmod 600`), or in the `HELIX_PLUGINS_TOKEN` environment variable. There is
   no option that takes the token on the command line, where other users could see it.
3. Run the command line with `--url`, `--account` and `--token-file`. Use HTTPS. Plain HTTP is refused, except to
   the same computer, unless you pass `--allow-http` for a network you trust.

Online mode has `list`, `status`/`plan`, `verify`, `install`, `upgrade`, `remove`, `rollback` and `cancel`, with the
same exit codes. `apply` is offline only.
- Revoke a token on the same page; it stops working at once.
- Audit lines name the account as `script:<account>`.
- After 10 failed sign-ins for one account from one address within 15 minutes, the account is refused for a while.

The API itself is `/pentaho/api/plugin-manager/v1`. Its OpenAPI description is at `/pentaho/api/openapi.json`
(administrators only) and in the platform repository at
[docs/api/plugin-manager-v1.openapi.yaml](https://github.com/rmansoor/pentaho-platform/blob/helix-rebrand/docs/api/plugin-manager-v1.openapi.yaml).

## Settings

`.plugin-manager/plugin-manager.properties` in the installation (`pentaho-solutions/system/.plugin-manager/` on a
server):

| Setting | Default | What |
|---|---|---|
| `allow-unsigned` | `false` | `true` accepts unsigned packages. For development only. No page or API can turn it on, and it never lets a bad signature through. |
| `auto-rollback` | `false` | `true` rolls back, at the following start, an upgrade that did not load. |

`.plugin-manager/trusted-keys.json` lists the public keys that packages may be signed with. It ships with the
product. When a key is replaced, one release trusts both keys first, so packages keep installing.

## Licenses and previews

Every package names the license that unlocks it in its manifest (`license`, for example `helix.studio-reporting`,
`plugin.cdc`, or `none`). The Plugin Manager installs a plugin whether or not a license is there: licensing decides
what the plugin lets you do once it runs.

The plan for Helix 1.0 is that no plugin is free and each has three levels:
- **Preview:** basic work without a license, for example one draft. What a preview allows differs per plugin.
- **Trial:** everything, for 30 days.
- **Licensed.**

The license checks are separate work, and this section will describe them when they ship. Until then, a plugin
behaves as it did before it was packaged.

## When something goes wrong

- **A change failed at start-up:** the server started without it. The Plugins page and the log say why. The change
  is kept in `.plugin-manager/failed/` for you to look at. Fix the cause and stage the change again.
- **The server crashed during a start:** the next start finishes the change that was cut off, from the step where it
  stopped. `status` shows such an apply.
- **A plugin is Failed after an upgrade:** roll it back on the Plugins page, or with
  `helix-plugins --server <system> rollback <id> --yes`. Turn on `auto-rollback` to have this done by itself.
- **"already has a change waiting":** each plugin has one waiting change at a time. Cancel it, or restart first.
- **A refusal you don't understand:** run `verify <file.hpk>`. It gives the same checks and reasons, and changes
  nothing.

Every action is logged on its own logger, `org.pentaho.helix.audit.plugins`, which the shipped `log4j2.xml` keeps at
INFO. Each line has the action, the plugin, the version and who did it.
