# Connector plugins: the connector descriptor, version 1 (CWBA-617)

A connector lets Helix read or write one kind of data source: a database through its JDBC driver, or a source that
has no good JDBC driver (files in cloud storage, MongoDB, REST APIs) through the connector SPI. Connectors are delivered
as ordinary plugin packages ([package-format.md](package-format.md)); their drivers load in a class loader of their own,
never from `WEB-INF/lib` or `tomcat/lib`. The design is the Confluence page "Connector plugins: design" (epic CWBA-616).

Guides: [administrator guide](connector-admin-guide.md) and [connector author guide](connector-author-guide.md).

## In the package

A package carries connectors when its manifest lists them in `provides.connectors`. Each one has a folder in the
server part:

| Entry | Required | What |
|---|---|---|
| `server/connectors/<id>/connector.json` | yes | The descriptor (below). Its `id` must be the folder name. |
| `server/connectors/<id>/lib/*.jar` | for a bundled driver | The driver and the libraries it needs. Only `.jar` files, no sub-folders. |
| `server/connectors/<id>/icon.svg` | no | Shown in the console. |
| `server/connectors/<id>/licenses/` | no (expected for third-party jars) | The licence texts of the jars in `lib/`. |

Nothing else may be in a connector's folder, and every folder under `server/connectors/` must be named in
`provides.connectors` (and the other way round). The Plugin Manager refuses two installed packages that carry the same
connector id. One package may carry a family of connectors that share a driver.

## The descriptor, `connector.json`

The JSON schema is [schema/connector.schema.json](../schema/connector.schema.json); examples are in
[examples/connectors/](../examples/connectors). `ConnectorReader` refuses what the schema refuses, any field the schema
doesn't name, and, on top:

- a `{placeholder}` in `jdbc.urlTemplate` that names no property, or a stray `{` or `}`;
- a **secret** property in the URL template: secrets go to the driver as connection properties, never into a URL,
  which could end up in a log;
- a URL template that doesn't start with one of `jdbc.urlPrefixes`;
- `showWhen` or `auth[].properties` naming a property that doesn't exist (or a property showing on itself);
- a property named twice, or a `default` that doesn't fit its type or isn't one of an enum's values.

| Field | What |
|---|---|
| `descriptorVersion` | `1`. A reader refuses a version it does not know. |
| `id` | `^[a-z][a-z0-9-]{1,63}$`, unique among installed connectors; the folder name. |
| `name`, `description` | Shown in the console. |
| `category` | `database`, `warehouse`, `lakehouse`, `files`, `nosql`, `search`, `streaming`, `saas` or `api`. |
| `kind` | `jdbc` (needs `jdbc`) or `native` (needs `native`). |
| `jdbc.driverClass` | The `java.sql.Driver` class, loaded from the connector's own class loader. |
| `jdbc.urlTemplate` | `jdbc:postgresql://{host}:{port}/{database}`; the placeholders are property names. |
| `jdbc.urlPrefixes` | Prefixes, each ending with `:`, of the URLs this connector accepts. The driver is only ever given such URLs, and report rules (CWBA-298) use them. |
| `jdbc.kettleType`, `jdbc.platformDialect` | The Kettle database type and platform dialect it reuses for SQL generation, or `GENERIC`. |
| `jdbc.validationQuery` | For pools and Test connection. |
| `jdbc.handshakeTimeoutProperty` | For a driver with no sign-in timeout of its own (MySQL Connector/J: `socketTimeout`): its read-timeout property, in milliseconds. The server sets it to `limits.connectTimeoutSeconds` while signing in, so a host that takes the connection and never answers fails in time, then puts the read timeout back (to the setting's value, or none). |
| `native.factoryClass` | The class that implements the connector SPI (CWBA-626). |
| `driver.source` | `bundled` (the default: the jars are in `lib/`) or `customer`. |
| `driver.files`, `driver.accepted`, `driver.downloadUrl` | For `customer`: the file names the customer supplies (`*` for any characters), which builds load (`versions`, a version range of up to four numbers, and/or `sha256` checksums), and the vendor's page, shown to the administrator. **The server never downloads a driver.** |
| `driver.name`, `driver.className`, `driver.licence`, `driver.licenceUrl` | For `customer` (CWBA-772): the driver's name, the driver class that must be in the supplied jars (checked before the jar is kept), and its licence as the vendor publishes it, with the vendor's licence page. Name and licence are shown to the administrator and copied into the install record; the licence never decides anything. |
| `driver.nativeCode` | `true` when the driver loads a native library that holds its classes for good (DuckDB): the server keeps one copy of its class loader and reuses it when the connector loads again. |
| `properties[]` | The connection form, in order: `name`, `label`, `type` (`string`, `int`, `bool`, `enum`, `file`, `text`, `vfs-connection`, `server-choice`), `required`, `default`, `secret`, `values` (enum only), `choicesFrom` (server-choice only), `group` (`basic`, `auth`, `advanced`), `showWhen` (`property` and the values it must `equals`), `help`. A `secret` property is stored encrypted with the server's key, is write-only and is never logged; it has no default. |
| `auth[]` | Sign-in methods: `id` (`none`, `password`, `key-pair`, `oauth-client-credentials`, `oauth-user`, `iam`, `cloud-identity`, `token`, `kerberos`), `label`, and the `properties` it uses. |
| `capabilities` | Any of `read`, `write`, `replace`, `upsert`, `bulk-load`, `pushdown`, `browse`, `sql`, `test`, `transactions`, `files`; `read` or `write` is required. Helix offers only what is listed. `files` (a `jdbc` connector only): its driver class implements `org.pentaho.helix.connector.spi.FilesFolder`, so Helix lets people who may change a connection upload files into the connection's files folder (CWBA-1370). `data-folder` (a `jdbc` connector only): its driver implements `org.pentaho.helix.connector.spi.DataFolder`, so Administration shows which server folder its connections use and administrators can choose another (CWBA-1371). |
| `limits` | Defaults an administrator may lower: `connectTimeoutSeconds` (1–600), `queryTimeoutSeconds` (1–86400), `fetchSize`, `maxPoolSize` (1–1000). |
| `workersDefault` | Optional, default `true`. `false` makes a new connection of this connector start as not usable by workers (Tray and Carte workers, the pipeline designer); the console says why. Set it when a connection names something only the server reaches, such as a database file in the server's folder (DuckDB, SQLite). An administrator can still turn it on per connection; existing connections keep their setting. Servers whose reader predates this field refuse a descriptor that has it. |

## Driver licences

Only drivers whose licence allows redistribution in a commercial product are bundled. The others are `customer`
drivers. The list of which is which is part of the design and its open questions; until they are answered, no
connector package bundles a driver.

## At run time: the connector registry (CWBA-618)

`org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry` loads the installed connectors:

- `ConnectorRegistry.load(systemFolder, Options.defaults())` reads `system/<plugin>/connectors/<id>/connector.json` for
  every plugin folder (folders starting with a dot are skipped). A connector that can't be used (a refused
  descriptor, an id that isn't its folder name, no jar for a JDBC driver, the same id in two plugins, a
  customer-supplied driver that is missing or not accepted) is left out and listed in `problems()`; the others load.
- Each connector gets its own `ConnectorClassLoader` over its `lib/*.jar`: its own jars first, then only the JDK and
  the packages the server shares on purpose (`SHARED_PACKAGES`, the connector SPI). The driver can't see the server's
  classes or libraries, and the server can't see the driver's.
- A JDBC connector gets a `DriverShim`, registered with `DriverManager`, which accepts only the connector's URL
  prefixes, loads the real driver on first use and runs each call with the connector's loader as the thread's context
  class loader. Callers use `connector(id).connect(url, properties)` (or `DriverManager` with a URL); no
  `Class.forName`, no driver in `WEB-INF/lib`.
- `close()` unloads everything: the shims leave `DriverManager`, a driver that is `AutoCloseable` is closed (except a
  `nativeCode` one), drivers that registered themselves are deregistered
  from inside their own loader (`DriverCleanup`), and the loaders are closed. A test checks that the loader can then be
  garbage-collected.

The server wiring (start-up, the platform's connection pools and type list) is CWBA-619.

## Customer-supplied drivers (CWBA-623)

A connector whose `driver.source` is `customer` takes its driver from
`pentaho-solutions/system/connector-drivers/<connector-id>/`, outside the signed connector package. The administrator
puts the jar there or uploads it (the server's upload checks it the same way before it stores it).
`CustomerDrivers` decides which jars are used:

- The file name must match one of `driver.files`. `*` stands for letters, digits, `.`, `_` and `-`; paths are never
  accepted.
- The jar must be one of the accepted builds. Either its SHA-256 is in `driver.accepted.sha256`, or the version in its
  manifest (`Implementation-Version`, else `Bundle-Version`, else `Specification-Version`, read as up to four numbers)
  is in `driver.accepted.versions`. The jar is only read for this check: none of its code runs.
- A jar that is refused gets a reason for the administrator, such as "version 1.9 is not one the connector accepts
  (>=2.1.0 <3.0.0)".

The connector loads when every pattern in `driver.files` has an accepted jar. Until then it is listed in `waiting()`
(descriptor, plugin, its drivers folder and what was found) and in `problems()`. The accepted jars join the
connector's own class loader after its `lib/` jars.

The check runs every time the connectors load. A driver therefore survives a connector upgrade while the new
descriptor still accepts it; when it no longer does, the connector waits again and says why. The server never
downloads a driver: `driver.downloadUrl` is only shown to the administrator.

## Native connectors: the connector SPI (CWBA-626)

A source that has no good JDBC driver (REST, files in cloud storage, Kafka, MongoDB, SaaS apps) is a connector with
`"kind": "native"` and `"native": { "factoryClass": "..." }`. The class implements
`org.pentaho.helix.connector.spi.SourceConnector` and has a public no-argument constructor. The registry makes one
instance per loaded connector, in the connector's own class loader (`ConnectorRegistry.Connector.source()`), where
`org.pentaho.helix.connector.spi` is the only server package the connector sees. Build against `helix-plugin-core` with
`provided` scope; don't put it in `lib/`.

- `SourceConnector.open(settings, secrets, context)` gives a `ConnectorSession` for one connection. Settings are the
  descriptor's non-secret properties; secrets come from `SecretResolver` only when asked; `ConnectorContext` gives the
  timeout, a row cap and, for a connector with a `vfs-connection` property, the files of that VFS connection
  (`files()`, below).
- `server-choice` (CWBA-1061): a property holding one of the names an administrator lists in a server setting, shown
  as a dropdown. `choicesFrom` names the setting: a Java system property `helix.<connector id>.<name>`, so a connector
  reads only its own settings (the reader refuses another's). The setting is comma-separated, `name=value` or `name`,
  for example `-Dhelix.duckdb.s3Endpoints=aws,minio=http://localhost:9000`. The form gets the names only
  (`ServerChoices`), never what follows `=`; when the setting isn't set, the property's `default` is the one choice. A
  server-choice is never secret. The connector still checks the value when it connects: the dropdown only offers.
- `vfs-connection` (CWBA-652): a property holding the id of one of the server's VFS connections, picked in the form
  from those the user may use. A descriptor has at most one, only with `kind: native`, never secret and with no
  default. The host gives the connector `ConnectorContext.files()`, a `ConnectorFiles` bound to that one VFS connection
  and to the acting user (the schedule's owner for a scheduled run): `list`, `stat`, `read`, `write` and `delete`, with
  paths relative to the connection's root (`ConnectorFiles.checkedPath` is the rule hosts apply). READ and WRITE
  access are checked by the host on every call; the connector never sees a cloud credential and can't name another
  VFS connection. `files()` is empty on a host without VFS connections and, in Helix 1.1, on Tray and Carte workers
  (CWBA-1059).
- `ConnectorSession`: `test()`, `namespaces()`, `tables(namespace)`, `describe(table)`, `read(table, request)` and, for
  connectors with the `write` capability, `write(table, request, rows)`. A `WriteRequest` holds the mode (`APPEND`,
  `REPLACE` or `UPSERT`) and, for `UPSERT` only, the key columns rows are matched on; UPSERT without keys, or keys with
  another mode, is refused with reason CONFIG. The default calls the older `write(table, mode, rows)`, so connectors
  written before CWBA-727 still work, matching UPSERT on the table's own key.
- `replace` with `transactions` means an atomic replace: readers see the old rows or the new ones, and a failed replace
  leaves the old rows. Helix replaces only through connectors that list both.
- Types are a fixed set, `PortableType`: string, integer (`Long`), decimal (`BigDecimal`), double, boolean, date
  (`LocalDate`), timestamp (`LocalDateTime`), timestamp-tz (`OffsetDateTime`), binary (`byte[]`) and json (a `String`).
- `ReadRequest` holds the columns, filters (`EQ NE LT LE GT GE IN IS_NULL IS_NOT_NULL`, combined with AND) and a limit.
  Push down what the source can do; `Rows.apply` does the rest, so every connector gives the same rows.
- `RowStream` is pulled one row at a time, so a connector reads only as fast as the reader asks (back-pressure).
  `cancel()` may come from another thread; `Rows.of(schema, iterator, onClose)` runs `onClose` on cancel too, which
  is how a read blocked on the network is stopped.
- Every failure is a `ConnectorException` with a `Reason` (CONFIG, AUTH, UNREACHABLE, TIMEOUT, NOT_FOUND, UNSUPPORTED,
  DATA, CANCELLED, OTHER) and a message that is safe to show and log: no password, token or URL with credentials.

`samples/connector-csv-http` is a complete example: CSV files over HTTP(S) as tables, with a bearer token, typed
header columns (`amount:decimal`), streaming reads and cancel. Its tests load it through the registry the way the
server does.

## Testing a connector

Every connector runs the conformance kit in its own CI: see [connector-testkit.md](connector-testkit.md).
