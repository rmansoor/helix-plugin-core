# helix-plugin-core

The shared core of the Helix Plugin Manager: one Java library used by the Helix server, the `helix-plugins` and
`pdi-plugins` command lines, the PDI designer and Tray workers. Jira epic CWBA-535 (Helix) and CWDI-348 (PDI).

What it does, story by story:

| Part | Story | State |
|---|---|---|
| Plugin package format: the `.hpk` file and its `helix-plugin.json` manifest | CWBA-551 | planned |
| Read, check and resolve packages: checksums, safe unpacking, requirements, clashes | CWBA-552 | planned |
| Verify package signatures offline against a list of trusted keys; CI signing action | CWBA-553 | [docs/signing.md](docs/signing.md) |
| Build packages reproducibly; CI action `build-hpk` | CWDI-359 | [docs/package-format.md](docs/package-format.md#building-a-package-cwdi-359) |
| Stage changes and apply them at the next start: journal, lock, finish after a crash (server and PDI) | CWBA-558, CWDI-361 | [docs/staging.md](docs/staging.md) |
| `helix-plugins` / `pdi-plugins` command line (offline mode) | CWBA-564, CWDI-360 | [docs/command-line.md](docs/command-line.md) |
| Read the license portal's signed plugin catalog: link, available plugins and updates this installation can run, withdrawn versions, install from the portal (`org.pentaho.helix.plugins.catalog`) | CWBA-588 | [docs/command-line.md](docs/command-line.md#the-portals-catalog-cwba-588) |
| Read the catalog from an internal mirror: `mirror --out <folder>`, `catalog-mirror` in the settings file, `catalog:` in plugins.yaml | CWBA-568 | [docs/command-line.md](docs/command-line.md#an-internal-mirror-of-the-catalog-cwba-568) |

Engine service interfaces: the Reporting engine's `ReportingService` (`org.pentaho.helix.engines.reporting`, CWBA-875) and the Pipelines engine's `PipelineService` (`org.pentaho.helix.engines.pipelines`, CWBA-883), JDK types only: [docs/engine-services.md](docs/engine-services.md).

Guides (CWBA-592): [administrator guide](docs/admin-guide.md) (install, upgrade, remove and roll back plugins on
the Plugins page, the command line, plugins.yaml and bundles; every command and exit code) and
[plugin-author guide](docs/plugin-author-guide.md) (writing a manifest, building and signing a package).

Connector plugins (CWBA-634): [administrator guide](docs/connector-admin-guide.md)
([Deutsch](docs/connector-admin-guide.de.md)) (install connectors, make connections, supply drivers, secrets) and
[connector author guide](docs/connector-author-guide.md) (descriptor, class loader rules, SPI, licences, conformance kit).

Java 17, no dependency on the Pentaho platform or Kettle. Each push to `main` publishes the SNAPSHOT to this repository's GitHub Packages registry (`org.pentaho.helix:helix-plugin-core`).

## Build

```
mvn verify
```

## Keys and signatures

This repository is public. It holds the code that **verifies** signatures, never a key: no private or public keys,
key ids, key-service names or tokens. Tests make their keys at run time. `scripts/check-no-keys.sh` runs in CI and
before every push.

## Versions and releases

`VERSION` is the single source of truth (semantic versioning); `scripts/version.sh` copies it into the poms. Each
push to `main` replaces the rolling `snapshot` pre-release; releases are cut by hand with the `release` workflow.
See [RELEASING.md](RELEASING.md).

## License

Apache License 2.0, see [LICENSE](LICENSE).

<!-- CWBA-1318 probe: docs-only change, do not merge -->
