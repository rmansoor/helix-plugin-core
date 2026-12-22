# Staging and applying plugin changes (CWBA-558, CWDI-361)

The Plugin Manager never changes a plugin a running process has loaded. A change is **staged** while the server or
PDI runs (or while it is stopped, from the command line) and **applied** at the next start, before plugins load. The
code is `org.pentaho.helix.plugins.stage`; the Helix server (start-up listener, CWBA-558), Kettle
(`KettleEnvironment.init`, CWDI-361) and the `helix-plugins` / `pdi-plugins` command lines all call it.

## Where

| | Helix server | PDI |
|---|---|---|
| `Layout` | `Layout.server(system)` | `Layout.pdi(pluginsFolder)` |
| Base | `pentaho-solutions/system` | a Kettle plugins folder, such as `data-integration/plugins` |
| A plugin lives in | `system/<id>/` | `plugins/<pdi.folder or id>/` |
| Package part installed | `server/` | `pdi/` |

Under the base, in `.plugin-manager/` (the same file system, so every move is an atomic rename):

| Path | What | Written by |
|---|---|---|
| `pending/<id>/` | the staged package part, unpacked and checked | `Stager` |
| `pending/<id>.json` | the staged change; **written last**, it is the commit marker: nothing is applied without it | `Stager` |
| `previous/<id>/`, `previous/<id>.json` | the kept previous version and its manifest (none for a built-in plugin) | `Applier` |
| `installed/<id>/helix-plugin.json` | the manifest of the installed version | `Applier` |
| `state.json` | `plugins` (what is installed, from where, by whom, checksum, signer) and `history` (append-only) | both |
| `journal.json` | the apply in progress (only while one runs, or after a crash) | `Applier` |
| `lock` | held while a process stages or applies | both |
| `failed/<id>-<applyId>/` | a change that could not be applied, kept for an administrator | `Applier` |
| `work/` | scratch space of a roll back | `Applier` |
| `.kettle-ignore` | PDI only: Kettle's plugin scan skips the folder (`PluginFolder.findJarFiles`) | `Layout` |

This is the layout of Lane Q's CWBA-557 staging in the platform (`PluginManagerFolders`, `PluginStager`): the same
paths and the same `pending/<id>.json` fields. Added here: `journal.json`, `lock`, `failed/`, `work/`, actions
`rollback` and `remove` (with `removeData`), and the `.kettle-ignore` file for PDI.

### `pending/<id>.json`

```json
{ "version": 1, "action": "install|upgrade|rollback|remove", "id": "cdc-plugin", "pluginVersion": "1.2.0",
  "source": "file:cdc-plugin-1.2.0.hpk", "stagedBy": "admin", "stagedAt": "2026-12-22T10:00:00Z",
  "sha256": "<package file>", "signedBy": "<trusted key id>", "manifest": { "...": "the package's manifest" },
  "removeData": false }
```

`sha256`, `signedBy` and `manifest` are there for install and upgrade; `removeData` for remove.

## API

```java
Layout layout = Layout.server(systemFolder);            // or Layout.pdi(pluginsFolder).withKettleHome(dotKettle)

// staging (any time)
try (PluginPackage pkg = PluginPackage.open(file, uploadedName, limits)) {
  SignatureVerifier.Verified v = SignatureVerifier.verify(pkg, trustedKeys, allowUnsigned);   // the caller's
  Resolver.Result r = Resolver.check(pkg.manifest(), target);                                // checks first
  new Stager(layout, clock).stage(pkg, v, Action.UPGRADE, user, "upload:" + uploadedName);
}
stager.stageRollback(id, user);
stager.stageRemove(id, removeData, user);
stager.cancel(id, user);
stager.pending();          // the waiting changes
stager.installed();        // manifests of what the manager installed

// applying (once at start, before plugins load)
List<Applier.Result> results = new Applier(layout, clock).applyAll();   // throws PluginLock.Busy after the wait
```

`Stager` checks what the folders tell: installed or not, a change already waiting, and installed plugins that need one
being removed. An upgrade must be newer than the installed version: an older version is refused, signed or not, even
when it is the kept previous version; only `stageRollback` goes back. An upgrade is also refused when the installed
version's manifest is there but can't be read (a plugin without one, such as a built-in plugin, can be upgraded). The caller checks the signature and
the requirements first (`stage` takes the `Verified` result as proof). Refusals are `PackageRefusedException`s with the
same `Refusal` reasons as the rest of the library.

## Kettle (CWDI-361)

Kettle calls `KettleStartup.applyPdi(pluginsFolder, dotKettle)` by reflection, for each of its plugin base folders,
in `KettleClientEnvironment.init` before the plugin scan. It passes plain strings and gets back log lines starting
with `INFO ` or `ERROR `, and it never sees an exception, so Kettle has no build dependency on this library. The PDI
build puts the helix-plugin-core jar in `data-integration/lib`; Kettle 9.4 and 10.1 there already have Jackson 2.18.
Without the jar, Kettle logs that staged changes were not applied and starts as before. A folder without
`.plugin-manager` costs one directory check.

## How an apply runs

Each staged change becomes a plan of steps. The plan is written to `journal.json` before the first step, and the
journal records each step done. Every step can be run again: a rename whose source is gone and whose target is there
already happened; deletes and copies are repeated. A start after a crash, at any point, finishes the plan from the
first step not recorded. The history event of an apply carries an `applyId`, so finishing never records it twice.

| Change | Steps |
|---|---|
| install | move `pending/<id>` to the live folder; carry settings and plugin data from `previous/<id>` if a removed copy is kept there; write `installed/<id>`; record |
| upgrade | delete the older `previous/<id>`; move the live folder to `previous/<id>` and its manifest to `previous/<id>.json`; move `pending/<id>` in; carry the files the new manifest names in `settings` and the `data` folders with root `plugin` from `previous/<id>`; write `installed/<id>`; record |
| rollback | swap the live folder and `previous/<id>` (through `work/`), and their manifests; the version put back keeps its own settings |
| remove | delete the older `previous/<id>`; move the live folder to `previous/<id>` (so it can be rolled back); with `removeData`, delete the manifest's data folders (root `plugin` inside the kept copy, `system` on a server, `kettle-home` when the layout has one; `repository` on a server is written to `repository-cleanup.json` for the server to delete once its repository is up); record |

"Record" sets `plugins.<id>` in `state.json` (or removes it), appends the history event and deletes
`pending/<id>.json`, in that order.

When a step fails (not a crash: an error such as a folder in the way), the renames already done are put back, newest
first, the change moves to `failed/<id>-<applyId>/`, an `apply-failed` event with the reason is recorded, and the
other changes are still applied. The start goes on.

An install expects no folder of that name: a folder copied in by hand after staging is in the way, and the install
fails without touching it.

## Locking

`PluginLock` takes an operating-system lock on `.plugin-manager/lock` (threads of one process queue first). Staging
and applying both hold it, so two processes started at once (two Cartes, Spoon and Pan, the server and the command
line) take turns, and the second finds nothing left to apply. A process that dies releases it. `Applier.lockWait`
(default 2 minutes) and `Stager.lockWait` (30 seconds) bound the wait; past it, `PluginLock.Busy` is thrown and the
caller starts without applying.

## Tests

`StageTest` covers each change on a server and in a PDI plugins folder, the refusals, cancel, a failed change while
another applies, an unreadable change file, and leftovers. `CrashTest` stops the apply after every step, both before
and after the journal records it, for install, upgrade, roll back, remove and remove with data. After each stop the
next start must end with the same files and state as a run without a crash. It also kills a second JVM for real during
an upgrade, makes a process wait on a lock another process holds (and continue once that process is killed), and races
two processes and four threads, checking that the change is applied once.
