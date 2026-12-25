# plugins.yaml: the plugins an installation must have (CWBA-566)

`plugins.yaml` lists the plugins and versions a Helix server (or a PDI or Carte machine, see below) must have, and the folder its
packages come from. The server reads `pentaho-solutions/system/plugins.yaml`, or the file named by the
`HELIX_PLUGINS_FILE` environment variable, at every start. It stages what it takes to match the file, then applies
it in the same start. Docker images, config maps and Ansible roles can carry the file, so nobody has to click
anything.

```yaml
packages: /opt/helix/packages        # folder of .hpk files; relative paths are from this file's folder
catalog: offline                     # optional: offline (the default) or a catalog mirror, see below
plugins:
  studio-reporting: 1.1.x            # 1.1.x, 1.x, ^1.2.0, ~1.2.0, ">=1.0.0 <2.0.0", "1.2.3" or "*"
  helix-tray: "1.1.2"
  cdc-plugin: ^1.2.0
  old-reports: { version: ^3.0.0, keep-installed: true }
remove-others: false                 # the default
```

## What it does

- **Missing plugins:** a wanted plugin that isn't installed is installed from the newest package in its range.
- **Upgrades:** a plugin installed outside its range is upgraded to the newest package in range. A plugin already in
  range is left as it is, even when a newer package in range exists. To move to it, narrow the range.
- **No downgrades:** going back is a roll back, which plugins.yaml doesn't do. An installed version above the range
  is reported.
- **`remove-others: true`:** Plugin Manager plugins that aren't listed are removed, and their data is kept. It is off
  by default. Built-in plugins are never touched.
- **Sign-in plugins:** plugins that take part in signing in (such as SSO) are installed when missing, but never
  upgraded or removed this way. That needs the local administrator check on the Plugins page.
- **Waiting changes:** a plugin with a change already waiting (staged from the Plugins page or the command line) is
  left alone.
- **`keep-installed: true`:** when no package matches the range, the installed version stays and it doesn't count as
  a problem.
- **Package checks:** every package is checked as for any other install: signature, checksums and requirements.

## Packages from a catalog mirror (CWBA-568)

`catalog: https://intranet.example/helix-mirror` names an internal mirror of the portal's plugin catalog, written by
`helix-plugins mirror --out <folder>` (see [command-line.md](command-line.md#an-internal-mirror-of-the-catalog-cwba-568)).
Wanted versions are then chosen from the mirror's catalog as well as from `packages:`:

- The mirror's catalog is checked with the installation's `catalog-keys.json`. Withdrawn versions aren't used.
- Only the packages that an install or upgrade picks are downloaded. Each is checked against the catalog's SHA-256 and
  then like any other package. The downloads are deleted afterwards.
- When the same version is in both, the package in `packages:` is used.
- If the mirror can't be read, the plugins only it could supply are problems, and each says why. The rest goes ahead,
  and the server still starts.
- A bundle (`bundle --for`) is for a site without a mirror, so its plugins.yaml says `catalog: offline`.

## When something can't be done

Each plugin that can't be matched is reported, and the rest goes ahead.
- **The server always starts:** a bad file, a missing package or a refused package never stops it. It starts with
  what it has, logs why, and shows the problems on the Plugins page.
- **Every start tries again:** it reads the file each time, so a fixed file or an added package is picked up at the
  next start.

## Checking a file first

```
helix-plugins --server <pentaho-solutions/system> plan plugins.yaml
```

This shows each step (`install`, `upgrade`, `remove`, `problem`) and changes nothing. Every package an install or
upgrade would use is checked first, as for an install: a package that is unsigned, signed by a key the installation
doesn't trust, or changed after signing (a checksum doesn't match) is shown as a `problem` with the reason. `--json` gives the steps as
JSON. Exit codes:
- 0: there are changes;
- 2: everything is in place;
- 4: at least one plugin can't be matched, or its package is refused;
- 1: the file is invalid.

## PDI and Carte machines (CWDI-362)

A PDI or Carte machine uses the same file format, the same steps and the same package checks as the server: the
signature against the installation's trusted keys (`plugins/.plugin-manager/trusted-keys.json`), the checksums, and
the requirements (the installation's Kettle line). There is no weaker path: `allow-unsigned` in
`plugins/.plugin-manager/plugin-manager.properties` lets unsigned packages through, as on a server, and never a bad
signature or a changed package.

- **At Kettle's start:** Spoon, Pan, Kitchen and Carte read `data-integration/plugins.yaml`, or the file
  `HELIX_PLUGINS_FILE` names, when the installation's `plugins/.plugin-manager` folder exists (it holds the trusted
  keys). They stage what it takes to match the file, then apply it before the plugins load. Each refused package is an
  error line in Kettle's log; Kettle starts with what it has. The file applies only to `data-integration/plugins`,
  never to `~/.kettle/plugins`.
- **From a start-up script:** while nothing runs from the installation,

  ```
  pdi-plugins --pdi data-integration/plugins apply plugins.yaml      # Linux and macOS
  pdi-plugins.cmd --pdi data-integration\plugins apply plugins.yaml  # Windows
  ```

  stages and applies in one step. It refuses while Spoon, Carte or another Kettle process runs from that folder
  (exit 6). The exit code is 4 when a plugin can't be matched or its package is refused; the rest is applied.
- **Checking first:** `pdi-plugins --pdi data-integration/plugins plan plugins.yaml` (as above; changes nothing).
- **Sign-in plugins** don't exist on PDI, so every listed plugin can be upgraded or removed this way.

## The file is checked strictly

- Unknown keys are refused, so a typo never quietly does nothing.
- Versions are text. Write `"1.2"` in quotes, since YAML would read 1.2 as a number.
- The file may be at most 256 KB.
- Duplicate keys and recursive aliases are refused.

## Offline bundles (CWBA-567)

For a site without internet, make a bundle where the packages are, and copy one file across:

```
helix-plugins bundle --for plugins.yaml --out bundle.zip                       # where the packages are
helix-plugins --server <pentaho-solutions/system> install --bundle bundle.zip --yes   # on the server
```

- **Contents:** `bundle` puts the newest package in range of every listed plugin into the zip, with the file itself
  (its `packages:` pointing into the bundle) and `bundle.json` (each package's SHA-256). If a plugin has no package,
  no bundle is written (exit 4).
- **Installing:** `install --bundle` checks every package against `bundle.json` before anything is staged.
  - Changed, unlisted or missing packages, and entries outside the bundle, are refused (exit 5).
  - It then stages the installs and upgrades the bundle's `plugins.yaml` needs.
  - Each package's signature is checked as for any other install, against this installation's trusted keys.
  - It doesn't remove plugins; `remove-others` applies through the server's own `plugins.yaml`.
- **For a server that should match the bundle at every start:** unzip the bundle next to the server and point
  `HELIX_PLUGINS_FILE` at its `plugins.yaml`.
