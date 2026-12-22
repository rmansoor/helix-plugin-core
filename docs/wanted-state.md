# plugins.yaml: the plugins an installation must have (CWBA-566)

`plugins.yaml` lists the plugins and versions a Helix server (or a PDI installation) must have, and the folder its
packages come from. The server reads `pentaho-solutions/system/plugins.yaml`, or the file named by the
`HELIX_PLUGINS_FILE` environment variable, at every start. It stages what it takes to match the file, then applies
it in the same start. Docker images, config maps and Ansible roles can carry the file, so nobody has to click
anything.

```yaml
packages: /opt/helix/packages        # folder of .hpk files; relative paths are from this file's folder
catalog: offline                     # optional; the only value for now (the catalog comes later)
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

This shows each step (`install`, `upgrade`, `remove`, `problem`) and changes nothing. `--json` gives the steps as
JSON. Exit codes:
- 0: there are changes;
- 2: everything is in place;
- 4: at least one plugin can't be matched;
- 1: the file is invalid.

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
