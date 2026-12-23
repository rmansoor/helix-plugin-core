# The `helix-plugins` and `pdi-plugins` command line (CWBA-564, CWDI-360, CWBA-565)

One tool for a Helix server and a PDI installation. It works on the installation's folders, so the server or PDI can
be stopped, and it needs no network. Changes are staged and applied at the next start (docs/staging.md), or with
`apply` while nothing runs from the installation. `helix-plugins` also has an online mode, for a running server you
reach over the network: see [Online mode](#online-mode).

```
helix-plugins --server <pentaho-solutions/system> <command> [options]
pdi-plugins   [--pdi <data-integration/plugins>]   <command> [options]
```

`pdi-plugins` is `helix-plugins --pdi`. Without `--pdi` it uses `$PDI_HOME/plugins`, or `./plugins` when run from
`data-integration`. The build makes `cli/target/helix-plugins-<version>.zip`, with `bin/helix-plugins`,
`bin/pdi-plugins` (and `.cmd` for Windows) and `lib/helix-plugins.jar`. It needs Java 17 or later (`JAVA_HOME`, else
`java` on the PATH). Putting it into the server and PDI zips is part of the server and pdi-build work.

The Maven artifact `org.pentaho.helix:helix-plugins-cli` is the thin jar (the command line's classes only); the runnable
jar with helix-plugin-core and Jackson inside is attached as `helix-plugins-cli-<version>-all.jar` and is what the zip
holds. A PDI installation puts the thin jar and helix-plugin-core in `data-integration/lib`, next to its own Jackson
(CWDI-360).

## Commands

| Command | What | Exit code |
|---|---|---|
| `list` | the plugin folders, with id and version for those the manager installed, and waiting changes | 0 |
| `status` | waiting changes, an apply cut off by a crash, changes that failed | 0, or 2 when nothing is waiting |
| `plan` | what the next start will apply | 0, or 2 |
| `verify <file.hpk>` | checks a package as `install` would: checksums, signature, requirements, the right part | 0, 4, 5 |
| `install <file.hpk>` (or `--file`) | stages an install | 3 |
| `upgrade <file.hpk>` | stages an upgrade to a newer version; an older one is refused (use `rollback`) | 3 |
| `remove <id> [--remove-data]` | stages taking a plugin out; its data folders are kept unless `--remove-data` | 3 |
| `rollback <id>` | stages putting the kept previous version back | 3 |
| `cancel <id>` | drops a waiting change | 0, or 2 |
| `apply` | applies waiting changes now; refused (6) while a process runs from the installation | 0, 1 if one failed, 2 |

`install <id>@<version>` needs the catalog and is refused offline.

### Customer-installed drivers (CWBA-772)

For connectors whose driver the customer installs (GPL, LGPL or vendor-licensed drivers), on a server, offline or
without the console. Each command runs the same checks as the console's upload: an expected file name, an accepted
build (version range or checksum), the driver class present, no classes of packages Helix provides (`java`, `javax`,
`jakarta`, `org.pentaho`, `org.springframework`, `org.slf4j`, `org.apache.logging`), a signed jar's signature intact,
and at most 256 MB. The jar is only read; none of its code runs. Changes take effect at the next start.

| Command | What | Exit code |
|---|---|---|
| `driver list` | each connector that needs a driver from you: ready or "driver needed", the files with version, licence, who installed them, when and how; what is staged; what it needs and where to get it | 0 |
| `driver add <connector-id> <file.jar>` | checks the jar and copies it into `connector-drivers/<connector-id>/` | 3; 5 when a check fails; 1 when a file of that name is there |
| `driver replace <connector-id> <file.jar>` | checks the jar and stages it; at the next start it takes the place of the file it matches, which is kept for one roll back | 3, 5 |
| `driver rollback <connector-id>` | stages the files the last replacement took out | 3, or 2 when there is none |
| `driver remove <connector-id> <file>` | takes the file out; from the next start the connector's connections show "Driver needed" and are kept | 3, or 2 when it isn't there |

Every change, refusals included, is appended to `connector-drivers/.history.log` with the operating-system user. The
folder `connector-drivers/<connector-id>/` also holds the install record (`.installed.json`), a staged replacement
(`.staged/`), the files kept for a roll back (`.previous/`) and jars put there by hand that failed the checks
(`.refused/`, each with `<file>.reason.txt`). Copying a jar into the folder by hand still works: the server checks it at
the next start, records it as installed by "file system", or moves it to `.refused/`.

On a server, a package's `server/` part goes into `pentaho-solutions/system/` and its `pdi/` part into the server's
Kettle plugins folder, `pentaho-solutions/system/kettle/plugins/`, the same two places the server uses (CWBA-589,
CWBA-710). Every command covers both: `install` and `upgrade` stage each part the package has and take the first back if
the second is refused, `upgrade` decides install or upgrade per part, `remove`, `rollback` and `cancel` act on every
part, and `list` shows the manager's plugins in `kettle/plugins` (with `parts` in `--json`) but not Kettle's own.

`plan <plugins.yaml>` shows what it takes to match a wanted-state file (docs/wanted-state.md) and changes nothing:
exit 0 changes, 2 everything in place, 4 something can't be matched. Every package it would use gets the checks of an
install (signature, checksums, requirements); a refused one is a `problem` (exit 4).

`apply <plugins.yaml>` (pdi-plugins only) stages and applies what it takes to match the file, while nothing runs from
the installation, for a PDI or Carte start-up script (docs/wanted-state.md, CWDI-362). Exit 4 when something can't be
matched or is refused; the rest is applied.

`bundle --for plugins.yaml --out bundle.zip` and `install --bundle bundle.zip`: offline bundles, see docs/wanted-state.md.

## Exit codes

0 done, 1 error (bad arguments, an unanswered question, an apply that failed), 2 nothing to do, 3 restart needed,
4 requirement not met, 5 signature or checksum failed, 6 refused by a safety rule. Codes 4 and 5 come from
`Refusal.Reason.exitCode()`, so the command line and the server give the same reason for the same package.

## Options

- `--json`: one JSON object on standard output: `command`, `installation`, `kind`, what the command found (`plugins`,
  `pending`, `results`, `id`, `version`, `sha256`, `signedBy`), `warnings`, `refusals` (`reason`, `message`),
  `error`, `exitCode`.
- `--yes`: no questions. Without a terminal (or with `--json`), `remove`, `rollback`, `install` and `upgrade` need
  `--yes`. They ask nothing and change nothing otherwise. With `--remove-data` on a terminal, the plugin id must be typed.
- `--kettle-line <X.Y>` (PDI): the Kettle line, when it can't be read from `lib/kettle-core-*.jar`. It is read from the
  jar's `Implementation-Upstream` (the crosswalk builds: `kettle-core-2.1.0.jar` is 10.1), else from the jar name
  (`kettle-core-9.4.0.0-343.jar` is 9.4).

## Online mode

```
helix-plugins --url https://helix.example.com/pentaho --account deploy-bot --token-file ~/.helix/deploy-bot.token <command>
```

Online mode stages the same changes through the server's Plugin Manager API, so the server keeps running and nothing
on its disk is touched by hand. Changes still apply at the server's next start; `apply` is offline only.

- **Token:** an administrator makes a token in Administration > Plugins > Tokens for scripts, for a *script account*
  (a name such as `deploy-bot`, not a user). It is shown once. It signs in to the Plugin Manager API only: not to
  other parts of the server, and it can't make tokens or run the local administrator check. Revoke it on the same
  page. Audit lines name the account as `script:<account>`.
- **Where the token goes:** `--token-file <file>` or the `HELIX_PLUGINS_TOKEN` environment variable. There is no
  `--token` option, since other users of the computer can see command lines. Like an ssh key, the file must be
  yours only (`chmod 600`); a file that group or others can use is refused. On Windows, the file's access list is up to you.
- **HTTPS:** plain `http://` is refused, since it would send the token unencrypted, except to this computer
  (`localhost`). `--allow-http` allows it on a network you trust.
- **Commands:** `list`, `status`/`plan`, `verify`, `install`, `upgrade`, `remove`, `rollback` and `cancel`, with the
  same exit codes and `--yes`/`--json` rules as offline. The server's refusals map to the same codes:
  - checksum and signature refusals give 5;
  - the sign-in rule gives 6. Plugins that take part in signing in change only from the Plugins page, after the
    local administrator check;
  - other refusals give 4.
- **Errors:** a wrong, expired or revoked token gives 1. After 10 failures for one account from one address in
  15 minutes, the server refuses that account for a while.
- **CSRF:** each change first fetches a CSRF token from `/api/csrf/token`, as the browser does, and sends it with
  the session cookie.

## What it checks

- **Signature**: against `.plugin-manager/trusted-keys.json` of the installation, the same file the server reads.
  An unsigned package is accepted only when `.plugin-manager/plugin-manager.properties` has `allow-unsigned=true`
  (development). No option can change either.
- **Requirements** (`Resolver`): on a server, against `.plugin-manager/provides.json` (CWBA-554). A server without
  that file refuses installs and upgrades (exit 4), because the Helix version and the server libraries can't be
  checked. In PDI, against the Kettle line. Both are checked against the other plugins the manager installed.
- **Safety rules** (exit 6): a plugin that takes part in signing in (`safety: sign-in`, helix-sso) is not upgraded,
  removed or rolled back offline. That needs the Plugins page of a running server, after a local administrator
  sign-in without it is shown to work (CWBA-562). `apply` is refused while a process whose command line names the
  installation folder runs: Tomcat for the server, Spoon, Pan, Kitchen or Carte for PDI. Processes of other users
  may hide their command line, so this guards against mistakes; it is not a guarantee.
- **Who**: changes are recorded as `os:<user name>`.
