# Connector plugins: connector author guide (CWBA-634)

This guide is for the people who build connector plugins: a JDBC driver wrapped as a connector, or a native connector
for a source with no good JDBC driver. It ties together the reference documents:

- [connector-format.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-format.md): the descriptor, the registry, customer-supplied drivers and the SPI;
- [connector-testkit.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-testkit.md): the conformance kit and its workflow;
- [plugin-author-guide.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/plugin-author-guide.md): manifests, building, signing and versions for every plugin.

Administrators read the
[connector administrator guide](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-admin-guide.md).
The design is the Confluence page "Connector plugins: design" (epic CWBA-616).

## The short version

1. Start from the sample, [samples/connector-csv-http](https://github.com/rmansoor/helix-plugin-core/tree/main/samples/connector-csv-http)
   (native), or from a JDBC descriptor in [examples/connectors/](https://github.com/rmansoor/helix-plugin-core/tree/main/examples/connectors).
2. Write `helix-plugin.json` with `"kind": "server"` and the connector ids in `provides.connectors`.
3. Write one `connector.json` per connector: settings, sign-in methods, capabilities, limits, and where the driver
   comes from.
4. Lay out `server/connectors/<id>/` with the descriptor and `lib/` (the driver or your SPI jar and what it needs).
5. Add one conformance test class and the conformance workflow. Make it pass.
6. Release with `build-hpk` and `sign-hpk`, like every plugin.

## 1. The package

A connector plugin is an ordinary plugin package; there is no special package kind.

```
helix-plugin.json                               "kind": "server", "provides": { "connectors": ["postgresql", "cockroachdb"] }
sbom.json                                       lists every jar in every lib/
server/plugin.xml                               <plugin name="connectors-postgresql" title="PostgreSQL connectors"/>
server/connectors/postgresql/connector.json
server/connectors/postgresql/lib/postgresql-42.7.4.jar
server/connectors/postgresql/icon.svg           optional
server/connectors/postgresql/licenses/          the licence texts of the jars in lib/
server/connectors/cockroachdb/...
```

- Every folder under `server/connectors/` is named in `provides.connectors`, and the other way round. A connector's
  folder holds only those four entries; `lib/` holds only `.jar` files.
- A connector id is unique across everything installed: the Plugin Manager refuses a second package that carries the
  same id. Pick ids after the data source (`snowflake`), not after your company or the driver.
- A family that shares one driver (PostgreSQL, CockroachDB, AlloyDB, Greenplum) goes in one package, with one
  descriptor per connector. Each connector folder needs its own copy of the jars: each connector has its own class
  loader.
- `icon.svg` is served as a picture only (no scripts, no outside requests); keep it under 256 KB.
- A Kettle part (`kind: both` with a `pdi/` part) comes with the Kettle bridge (CWBA-624). Until then, ship
  `kind: server`.

## 2. The descriptor

The full field list and the reader's rules are in
[connector-format.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-format.md); the schema is
[schema/connector.schema.json](https://github.com/rmansoor/helix-plugin-core/blob/main/schema/connector.schema.json). What to get right:

- **Settings drive the console form.** List them in the order an administrator fills them in, grouped `basic`,
  `auth` and `advanced`. Use `showWhen` for settings that only matter for some values of another (a CA certificate
  only for `verify-ca` and `verify-full`). Give `help` for anything that isn't obvious.
- **Mark every secret `"secret": true`:** passwords, tokens, private keys, key files. A secret has no default. The
  reader refuses a secret inside `jdbc.urlTemplate`: secrets reach the driver as connection properties only.
- **`auth`** lists the sign-in methods and the settings each one uses; the form shows only the chosen method's.
- **`capabilities`** is a promise: Helix offers only what you list, and the conformance kit checks reads, and writes
  when you declare `write`. Don't list `write` for a read-only source.
- **`jdbc.urlPrefixes`** are the only URLs your driver will ever be given, and the server's report rules (CWBA-298,
  CWBA-625) use them to tell your connector's URLs from others. Be exact (`jdbc:postgresql:`, not `jdbc:`).
- **`jdbc.kettleType` / `jdbc.platformDialect`**: reuse an existing dialect when the database speaks one (CockroachDB
  speaks `POSTGRESQL`); otherwise `GENERIC`.
- **`limits`**: give `connectTimeoutSeconds` (the kit's timeout check needs it for JDBC) and sensible pool and fetch
  sizes. Administrators may lower them, never raise them.
- **`descriptorVersion`: 1.** A reader refuses a version it doesn't know.

Check a descriptor without a server: the kit reads it the same way the server does, and `helix-plugins verify` checks
the whole package.

## 3. The class loader rules

Each connector runs in its own `ConnectorClassLoader` over its `lib/*.jar` (plus a customer-supplied driver, if any):

- **Your jars come first.** Classes are looked up in the connector's jars before the JDK, so your own Netty, Jackson,
  Guava or Arrow version is the one you get.
- **`java.*` and the connector SPI come from the server.** The only server package a connector sees is
  `org.pentaho.helix.connector.spi`. Build against `helix-plugin-core` with `provided` scope, and never put
  helix-plugin-core, the SPI or any server library in `lib/`.
- **Nothing else from the server is visible.** No Spring, no platform API, no Kettle, no libraries from `WEB-INF/lib`
  or `tomcat/lib`. If your code needs one of them, ship it in `lib/`.
- **No `Class.forName` from the server's side.** JDBC drivers are reached through a `DriverShim` that the registry
  registers with `DriverManager`. It accepts only your URL prefixes, loads the real driver on first use, and runs each
  call with your loader as the thread's context class loader, so `ServiceLoader` lookups inside the driver find your
  jars.
- **Unload cleanly.** A new connector can be loaded while the server runs (CWBA-633), but it is only unloaded at
  shutdown; upgrades and removals still wait for a restart. At shutdown the shim leaves `DriverManager`, drivers that registered themselves are deregistered from inside your loader, and the
  loader is closed. It must then be garbage-collected. So: stop every thread you start (or make them daemons that end
  when the session closes), close pools and clients in `ConnectorSession.close()`, and don't park objects in static
  fields of server classes or in `ThreadLocal`s on threads you don't own. A JDBC driver class (or your wrapper of it)
  that keeps threads or an HTTP client can implement `AutoCloseable`: the registry closes it, with your loader as the
  context class loader, before it lets go of the loader (not for `nativeCode` drivers, which are kept). The kit's check
  8 fails a connector that leaves a thread or keeps its loader alive. It allows two things that end by themselves: a
  daemon thread of your own classes that stops after a while idle (it waits up to 75 seconds; Okio's watchdog inside
  OkHttp takes a minute), and soft references (the JDK's caches, Jackson's per-thread buffers), which it clears by
  making memory run short once, as the JVM would.

## 4. Native connectors: the SPI

A source with no good JDBC driver is `"kind": "native"` with `"native": { "factoryClass": "..." }`. The class
implements `org.pentaho.helix.connector.spi.SourceConnector` and has a public no-argument constructor. The SPI is
described in [connector-format.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-format.md#native-connectors-the-connector-spi-cwba-626);
the points that matter most when you write one:

- `open(settings, secrets, context)` gives one `ConnectorSession` per connection. Read non-secret settings with
  `settings.required(name)` / `get(name)`; ask `SecretResolver` for a secret only when you need it, and keep it no
  longer than that.
- A connector that reads and writes files in cloud storage takes a `vfs-connection` property and uses
  `context.files()` (`ConnectorFiles`, CWBA-652) instead of its own storage client and credentials. Check paths you
  build with `ConnectorFiles.checkedPath`, keep temporary copies in a folder of the session's own, and test with the
  kit's `LocalFiles` (override `files()` in your kit test).
- Respect `context.timeout()` on every call to the source, and `context.maxRows()` on reads. A call that runs out of
  time stops with reason `TIMEOUT`.
- Map the source's types to the ten `PortableType`s. When a value doesn't fit, prefer the wider type (`decimal` over
  `double` for money, `timestamp-tz` when the source keeps the zone).
- Push down what the source does well (columns, filters, limit) and leave the rest to `Rows.apply`, so every
  connector gives the same rows for the same request.
- Return rows as a `RowStream` that pulls from the source as it is read. Make `cancel()` stop a blocked read (for
  example by closing the HTTP response): `Rows.of(schema, iterator, onClose)` runs `onClose` on cancel too.
- `write(table, request, rows)` only when the descriptor lists `write` (and `replace`/`upsert` for those modes);
  otherwise throw `ConnectorException` with reason `UNSUPPORTED`. The request (`WriteRequest`) holds the mode and, for
  `UPSERT`, the key columns to match rows on; check them with `request.checkAgainst(schema)`. Its default calls the
  older `write(table, mode, rows)`, so a connector written before CWBA-727 keeps working, but only the new form gets
  the keys.
- List `replace` together with `transactions` only when a replace is atomic: anyone reading the table sees the old
  rows or the new ones, never an empty or half-written table, and a failed replace leaves the old rows (a delete and
  insert in one transaction, or loading a new table and swapping it in). Helix offers REPLACE only to connectors that
  list both. A connector that can only truncate and then load should list `replace` without `transactions`, and
  Helix will append instead.
- List `files` (a JDBC connector only) when a connection reads and writes files in a folder on the server, such as
  DuckDB's files folder. The driver class implements `FilesFolder`: given a connection's settings, it returns the
  folder, checked by the connector's own rules (inside its folder, no link leading outside), or empty when the settings
  name none. Helix then lets people who may change the connection upload, replace, list and delete files there; the
  server does the file work and never leaves the folder. The package checks fail a connector that lists `files`
  without implementing it.
- List `data-folder` (a JDBC connector only) when the connector keeps its connections' files under one folder on the
  server, such as DuckDB and SQLite. The driver implements `DataFolder`: it says which folder a new connection uses
  and where that comes from. Look in this order, the first one set wins: your system property, your environment
  variable, `DataFolders.chosen(id)` (the folder an administrator chose in Administration, read on every connect so a
  change needs no restart), your default. Outside a Helix server nothing is chosen. Only the server calls
  `DataFolders.use`; a connector that tries gets a `SecurityException`.

## 5. Secrets and messages

- Every failure is a `ConnectorException` with a `Reason` (`CONFIG`, `AUTH`, `UNREACHABLE`, `TIMEOUT`, `NOT_FOUND`,
  `UNSUPPORTED`, `DATA`, `CANCELLED`, `OTHER`). Its message is shown to administrators and logged, so it must never
  contain a secret, a token, a URL with credentials or a stack of driver internals. Wrap the source's error; don't
  pass its text on unchecked.
- Never log a setting marked secret, at any level. Never put one in a URL, a query string you log, an exception or a
  `toString()`.
- Use the right reason: the console tells a wrong password (`AUTH`) from a host it can't reach (`UNREACHABLE`).
- The kit's check 7 runs last and fails the connector if any secret value of four characters or more shows up on
  standard out or error, in `java.util.logging` at any level, or in an exception it saw.

## 6. Driver licences

A connector package is redistributed to customers, so every jar in `lib/` must have a licence that allows that in a
commercial product.

- **Bundle** a driver only when its licence clearly allows commercial redistribution (for example Apache 2.0, MIT,
  BSD). Ship it unmodified, put its licence text (and `NOTICE`, if there is one) in `licenses/`, and list it in
  `sbom.json`.
- **Everything else is customer-supplied:** set `"driver": { "source": "customer", ... }` with the file names the
  customer supplies (`*` matches letters, digits, `.`, `_` and `-`), the accepted builds (`versions`, a range of up to
  four numbers, and/or `sha256` checksums) and the vendor's `downloadUrl`. Also give the driver's `name`, its `className` (the server checks it is in the
  jar) and its `licence` and `licenceUrl` as the vendor publishes them, for the administrator. The administrator uploads
  the jar, or adds it with `helix-plugins driver add`; the server checks it against your list before it loads, and
  never downloads it. Keep the accepted range to the builds you have tested.
- Which drivers are bundled and which are customer-supplied is decided per driver, with the open licence questions
  in the design. Until a driver's question is answered, treat it as customer-supplied.

## 7. Test with the conformance kit

Every connector runs the kit in its own repository's CI before it is released. Follow
[connector-testkit.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-testkit.md): add
`connector-testkit` with test scope, write one class that extends `ConnectorConformance` (connector id, endpoint,
settings, fixture), and add the workflow:

```yaml
jobs:
  kit:
    uses: rmansoor/helix-plugin-core/.github/workflows/connector-conformance.yml@main
    with:
      manifest: helix-plugin.json
      server: target/server
      sbom: target/sbom.json
      database: postgres        # none, postgres, mysql or mariadb
```

- Give the fixture one row per type the source supports, Unicode strings, nulls, decimals, dates and timestamps with
  and without a zone.
- Sources that need a cloud account set `account: true`; that run never starts for a pull request from a fork, and is
  skipped with a notice when the account secret isn't there.
- Heavy CI runs only in public repositories.
- What the kit can't check without a running server (a pooled `DataSource`, Mondrian, a report, Kettle) is covered by
  the platform's connector end-to-end test (CWBA-711). Run your connector there before its first release.

## 8. Release

Build and sign the package as every plugin does
([plugin-author-guide.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/plugin-author-guide.md#building-and-signing-in-ci)),
with `build-hpk` (`server: target/server`) and then `sign-hpk`. Before a release:

- the kit passes against the package you are about to sign;
- `helix-plugins verify` exits 0 on each Helix version you claim in `requires.helix`;
- an upgrade from your last release keeps saved connections working (connections refer to the connector id, and the
  settings they store must still be valid: don't rename or retype a property; add new ones with defaults);
- a customer-supplied driver that the last release accepted is still accepted, or the release notes say which build
  administrators must upload.

Use semantic versions. Raise the major version when a property is removed or changes meaning.
