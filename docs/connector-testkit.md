# Connector conformance kit (CWBA-629)

Every connector plugin runs the same checks in its own repository's CI before it is released. The kit has two parts:

- **`connector-testkit`**: a JUnit 5 library (artifact `org.pentaho.helix:connector-testkit`, published with
  helix-plugin-core). It installs the connector package as a server does and runs the checks.
- **`.github/workflows/connector-conformance.yml`**: a reusable workflow that builds the repository, packages it with
  `build-hpk` and runs the kit on that package. A connector repository adopts it with one workflow file.

The sample native connector (`samples/connector-csv-http`) adopts the kit exactly like a connector repository does. It
also runs as the `conformance-sample` job in this repository's CI.

## 1. Add the test

Add the kit with test scope:

```xml
<dependency>
  <groupId>org.pentaho.helix</groupId>
  <artifactId>connector-testkit</artifactId>
  <version>${helix-plugin-core.version}</version>
  <scope>test</scope>
</dependency>
```

Then write one test class:

```java
class PostgresConformanceTest extends ConnectorConformance {

  protected String connectorId() { return "postgresql"; }

  // where the test source listens; the workflow's service container gives KIT_DB_HOST and KIT_DB_PORT
  protected Endpoint endpoint() {
    return new Endpoint( System.getenv( "KIT_DB_HOST" ), Integer.parseInt( System.getenv( "KIT_DB_PORT" ) ) );
  }

  // a connection's settings, by the descriptor's property names (JDBC: host, port, database, user, password)
  protected Map<String, String> settings( Endpoint e ) {
    return Map.of( "host", e.host(), "port", "" + e.port(), "database", "kit",
      "user", "kit", "password", System.getenv( "KIT_DB_PASSWORD" ) );
  }

  // the table the kit reads (and an empty one it may write), with the portable type each column must map to
  protected Fixture fixture() { ... }
}
```

The test creates its fixture tables itself, for example in `endpoint()` or in a `@BeforeAll` of its own. Give the
fixture one row per type the source supports: strings with Unicode, decimals, dates, timestamps with and without a
zone, nulls and binary. The first column is the key, with no nulls and no repeats; the read checks filter on it.
Declare a write table only if the connector declares `write`. That table must be empty.

The package under test is the system property `helix.connector.hpk`, which the workflow sets to the package it just
built. A test may override `pluginPackage()` to build one itself when the property isn't set, as the sample does, so
a plain `mvn verify` runs the kit too.

A connector whose driver the customer installs (CWBA-772) gets the driver for the test run from the system property
`helix.connector.drivers`: jar paths separated by the path separator, copied into the test server's
`connector-drivers/<connector-id>/` for each connector of the package whose `driver.files` they match. The test build
downloads such a driver with its checksum pinned. It is never put in the package or the repository.

## 2. What the kit checks

Numbers refer to the connector design, section 9.

| # | Check | Skipped when |
|---|---|---|
| 1 | The package opens, its manifest lists the connector in `provides.connectors`, and `server/connectors/<id>/connector.json` is there | |
| 1 | `sbom.json` lists every jar in the connector's `lib/`, by SHA-256 or as `name-version.jar` | |
| 1 | The package is signed by a trusted key | `helix.connector.trustedKeys` isn't set (only the release workflow sets it) |
| 2 | The registry loads the connector in its own class loader. The driver or the SPI implementation comes from the connector's jars, never the server's copy. The SPI is shared and no other server class is visible | |
| 3 | Test connection works with good settings | |
| 3 | A bad password fails with an `SQLException` or a `ConnectorException` (native: reason `AUTH`) that has a message, within the timeout | no secret setting |
| 3 | A wrong host (a closed port) fails the same way (native: `UNREACHABLE`) | no `endpoint()` |
| 3 | A host that accepts and never answers gives up on its own (native: `TIMEOUT`, within `timeout()`; JDBC: within `limits.connectTimeoutSeconds`) | no `endpoint()`; JDBC without `limits.connectTimeoutSeconds` |
| 4 | Browsing lists the fixture table | native connectors without `browse` |
| 4 | The fixture's columns, in order, map to the expected portable types (JDBC types through `JdbcTypes`) | |
| 5 | A full read, a projection, a filter (`=` and `<>` on the key) and a limit each give exactly the expected rows. Rows come in any order, and decimals compare by value | |
| 6 | Write: append, replace and upsert round-trip every type; upsert goes through a `WriteRequest` keyed on the fixture's first column. A connector that doesn't declare `write` must refuse with `UNSUPPORTED` | JDBC upsert (dialect SQL the platform owns) |
| 7 | No secret value (four characters or more) shows on standard out or error, in java.util.logging at any level, or in any exception message, cause or suppressed exception the kit saw. Run last | |
| 8 | Unloading the connector leaves no thread with its class loader, and the loader is garbage-collected. The connector then loads again and works | Waits up to 75 s for daemon threads of the connector's own classes that end once idle, and clears soft references before it calls the loader leaked |

Point 9 of the design (a pooled `DataSource`, Mondrian, a report under `JdbcPolicy` and Kettle Table input/output on
the connector) needs a running server, so it runs in the platform's tests, not here.

### The package checks without a database (CWBA-1108)

`ConnectorConformance` needs the test database before any check runs. A connector whose database test can't run in a
build (a cloud database, a driver the customer installs) would then run no check at all, not even of its package. So
the kit also has `PackageConformance`. It runs checks 1 (package, SBOM, signature), 2 (own class loader) and 8 (unloads
and loads again, without a connection) with no database. Run it for every connector, as well as the connector's own
test.

- **As it is, from the testkit jar:** Maven failsafe's `dependenciesToScan` with
  `org.pentaho.helix:connector-testkit` and an include of `**/PackageConformance.class`. It reads these system properties:
  - `connector.id`: the connector's id;
  - `helix.connector.hpk`: the built package; without it, it builds one from `connector.manifest`, `connector.version`,
    `connector.server`, `connector.sbom` and `connector.out`, as build-hpk does;
  - `helix.connector.trustedKeys`: the trusted-keys file. With it, an unsigned package fails, because allow-unsigned is off.
- **Or extend it:** override `connectorId()` and `pluginPackage()`.

No driver the customer installs is supplied here, so a connector waiting for one has its class loader and unload checks
skipped. Its package, SBOM and signature checks still run.

## 3. Run it in CI

```yaml
# .github/workflows/conformance.yml
name: conformance
on: [push, pull_request, workflow_dispatch]
jobs:
  kit:
    uses: rmansoor/helix-plugin-core/.github/workflows/connector-conformance.yml@main
    with:
      manifest: helix-plugin.json
      server: target/server     # what mvn package assembles as the package's server/ part
      sbom: target/bom.json
      database: postgres        # none, postgres, mysql or mariadb
```

The database service is reachable at `KIT_DB_HOST`/`KIT_DB_PORT`, with database `kit`, user `kit` and password
`KIT_DB_PASSWORD`. Heavy CI runs only in public repositories.

Connectors that need a cloud account (Snowflake, BigQuery and the like) set `account: true` and pass the
`KIT_ACCOUNT_ENV` secret: `KEY=VALUE` lines whose values are masked in the log. Three rules apply:

- that run never starts for a pull request from a fork;
- without the secret it is skipped with a notice;
- the caller decides when it runs, by hand (`workflow_dispatch`) or nightly (`schedule`).
