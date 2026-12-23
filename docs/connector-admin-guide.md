# Connector plugins: administrator guide (CWBA-634)

This guide is for administrators of a Helix server. It covers how to add connector plugins, make connections with
them, supply drivers that Helix can't ship, and keep the secrets of connections safe. A German version is
[connector-admin-guide.de.md](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-admin-guide.de.md).
Plugins in general (install, upgrade, remove, roll back, plugins.yaml, offline bundles) are in the
[Plugin Manager administrator guide](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/admin-guide.md).
Connector authors read the
[connector author guide](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/connector-author-guide.md).

## What a connector is

A **connector** lets Helix reach one kind of data source: a database through its JDBC driver, or a source with no
good JDBC driver (files in cloud storage, REST APIs, MongoDB) through Helix's own connector interface.

- **Connectors come in plugins.** A connector plugin is an ordinary signed plugin package (`.hpk`) that you install
  with the Plugin Manager. One plugin may carry a family of connectors that share a driver, for example PostgreSQL,
  CockroachDB and Greenplum.
- **No jars in `WEB-INF/lib` or `tomcat/lib`.** Each connector's driver loads in a class loader of its own. The driver
  can't clash with the server's libraries, and you never copy a driver into the web application. Drivers that the
  server needs for its own databases (repository, scheduler, audit) stay where they are; they aren't connectors.
- **One connection, used everywhere.** A connection made with a connector works in datasets, Studio Models, Studio
  Reports, Dashboards and Analytics Studio, like any other database connection. Helix offers only what the connector
  says it can do: read, write, browse tables, run SQL, test the connection, and so on.

## Who may do what

| Task | Needs |
|---|---|
| Install, upgrade, turn off, remove or roll back a connector plugin | **Manage Plugins** (administrators have it) |
| Upload or remove a customer-supplied driver | **Manage Plugins** |
| Create, change, test and delete connections | both **Manage Data Sources** and **Create Content** |
| Use a connection in a report, model or dataset | the usual data source permissions |

## Install a connector

1. Get the connector plugin's package, for example `connectors-postgresql-1.1.0.hpk`.
2. Open **Administration > Plugins**, choose **Install or upgrade…** and pick the package. The page shows what will
   change, who signed the package and what it requires. Confirm.
3. A new plugin that only brings connectors is usable at once; see [Without a restart](#without-a-restart). Any other
   plugin needs a **restart of the server**: connectors load at start-up, right after the Plugin Manager has applied
   waiting changes and before the rest of the server starts. Until the restart the Plugins page says "Restart needed".

You can also install with the command line (`helix-plugins --server <pentaho-solutions/system> install <file.hpk>`)
or list the plugin in `plugins.yaml`; see the
[Plugin Manager administrator guide](https://github.com/rmansoor/helix-plugin-core/blob/main/docs/admin-guide.md).

Once the connector is loaded, its types appear in **Data Sources > New database connection**, in the group
**Connector plugins**.

The Plugin Manager refuses a package whose connector id is already carried by another installed plugin.

### Without a restart

A **new** connector plugin installed from **Administration > Plugins** (or the Plugin Manager's REST API) is put in
place and loaded as soon as you confirm, with no restart (CWBA-633). Its connection types are offered at once, and the
Plugins page shows it as Running. Nothing else on the server changes: connectors already loaded and the connections
using them are not touched.

This applies only when all of these hold; otherwise the install waits for the next start as usual, and the page says
"Restart needed":

- it is a first install, not an upgrade, a roll back or a removal;
- the plugin brings only connectors: no pages, menus, REST services, PDI steps, permissions, settings or data
  folders, and its `plugin.xml` is a bare `<plugin name="..."/>`;
- none of its connector ids is already on the server;
- no other change is half applied (after a crash, the next start finishes it first);
- `live-connectors=false` is not set in `pentaho-solutions/system/.plugin-manager/plugin-manager.properties`. Set it
  if you want every install to wait for a planned restart.

Installs from the command line or `plugins.yaml` always apply at the next start, because the server may not be
running. A connector whose driver you supply is added at once too, but stays "Waiting for its driver" until the
driver is complete and the server restarts.

Upgrading, rolling back, turning off and removing a connector keep needing a restart, because connection pools may be
using the loaded driver.

## Make a connection

1. Open **Data Sources** and choose **New database connection**.
2. Pick the connector under **Connector plugins**. The form is built from the connector itself: its basic settings
   first, then **Sign-in** (choose a method if it offers several, such as user and password or a key pair), then
   **Advanced settings**. A setting with a condition, such as a CA certificate for a strict SSL mode, appears only when
   it applies. The line "Can: …" says what the connector can do.
3. Choose **Test connection**. The test uses the values as you typed them, gives up after the connector's time limit
   and answers "ok" or a short reason. It never saves anything.
4. Save.

A connection keeps the connector's id with it. Reports, models and schedules then use it by name as before.

### When a connection's connector is missing

If the plugin of a connection's connector is turned off or removed, the connection stays, with all its settings. It
says "This connection's connector isn't installed on the server" and fails closed: nothing can test, change or use it
until the plugin is back.

## Secrets

Settings a connector marks as secret (passwords, tokens, private keys, key files) are handled the same way as the
secrets of cloud storage connections:

- **Encrypted with the server's key.** They are stored with AES-256-GCM, bound to the connection and the setting, so
  a repository export or a backup holds only ciphertext. The key is a file on the server,
  `pentaho-solutions/system/data-access/secrets.key` unless the system property `pentaho.datasets.secretKeyFile`
  names another one. It is made on first use and readable only by the server's account where the file system allows.
- **Back up the key file with the server, and keep it apart from repository backups.** Without it the stored secrets
  can't be read and must be typed again.
- **Write-only.** The form shows "Saved. Leave blank to keep it." A saved secret is never sent back to the browser,
  never written to a log, an error message, an audit line or an export.
- **Tied to the place.** If you change a connection's host, account or endpoint (or the user), type the secret again.
  A saved password is never sent to a new host.
- **Never in a URL.** Secrets go to the driver as connection properties, not inside the JDBC URL, so a URL in a log
  can't carry them.

## Drivers that you supply

Some drivers may not be shipped with Helix because of their licence (for example drivers from database vendors).
Their connectors say "the customer supplies the driver". The server **never downloads a driver by itself**.

1. Open **Administration > Plugins**. The card **Connector drivers** lists every connector that uses a driver you
   supply, with the files it expects ("Expects: …"), the builds it accepts (a version range or known builds) and a
   link to the vendor's download page.
2. Download the driver from the vendor and choose **Upload driver**. The server checks the file before it keeps it:
   - its name must match one of the expected names;
   - it must be one of the accepted builds: either its SHA-256 is one the connector lists, or the version in its
     manifest is in the accepted range. The check only reads the jar; none of its code runs;
   - it may be up to 256 MB;
   - a file of that name must not already be there (remove the old one first).

   A file that fails is not kept, and you see why, for example "version 1.9 is not one the connector accepts".
3. When every expected file is there, the card says "The driver is complete. The connector loads at the next start of
   the server." **Restart the server.**

Instead of uploading, you can put the jar into `pentaho-solutions/system/connector-drivers/<connector-id>/` yourself.
The same check runs at every start, and a jar that fails it is not used.

- A driver is kept outside the signed connector package, so it survives an upgrade of the connector, and of Helix,
  as long as the new version still accepts it. If it doesn't, the connector waits again and says why.
- **Replace driver** stages a new build; it takes the place of the old one at the next start, and the old one is kept
  for one **Roll back**. **Remove** works while the connector is loaded; the connector waits again after the next
  start.
- On a server without the console, the same steps are `helix-plugins --server <system> driver list | add | replace |
  rollback | remove` (see the command-line guide). Every change is recorded in `connector-drivers/.history.log` and in
  the audit log `org.pentaho.helix.audit.connectors`.
- Until its driver is complete, the connection type is listed as "Driver needed", with the vendor's download link, and
  can't be chosen for a new connection; saved connections of it are kept and work again once the driver is installed.

### On Tray and Carte workers

A worker gets a customer-installed driver from **the Helix server it is registered with**, never from the internet.
When a run opens a connection whose connector waits for its driver on the worker, the worker asks the server, with
the run's grant, for the driver of that connection's connector. The server gives it only for a connection the run's
grant covers and that is usable by workers. The worker checks the file's SHA-256 against the one the server named and
runs the same checks as an upload, keeps it in its `connector-drivers/<connector-id>/` folder (recorded with source
`server`) and loads the connector; later runs use it without asking again. A jar someone put on a worker by hand is
never overwritten: if it differs from the server's, the run fails and says so.

The server writes an audit line for each driver it sends (`connector driver sent to a worker`), and the worker's log
names each driver it fetched.

Helix copies the driver only between the machines of the customer who installed it. Check that the vendor's licence
covers the number of machines you run the driver on.

## Upgrade, turn off, remove

| Action | What happens |
|---|---|
| **Upgrade** | Install the newer package. At the next start the new version loads; existing connections keep working, because they refer to the connector by id. One previous version is kept for a roll back. |
| **Turn off** | The plugin stays installed but doesn't load from the next start. Its connections stay and show "connector isn't installed" until you turn it back on. |
| **Remove** | Refused while a saved connection uses one of the plugin's connectors; the refusal names the connections you may see and counts the others. Delete those connections or switch them to another connector first. Removing a plugin never deletes connections. |
| **Roll back** | Puts the kept previous version back at the next start. |

When `plugins.yaml` asks to remove a connector plugin, the check runs during the start, after the server can read
all connections. The plugin is removed at the following start only if no connection uses it; otherwise it stays and
the reason is logged.

## When something goes wrong

- **The connection type isn't offered after a restart.** Look at Administration > Plugins: the plugin may be Failed
  (with the reason) or turned off. A connector with a customer-supplied driver may be "Waiting for its driver". The
  server log names each connector that couldn't load and why (for example a refused descriptor, or the same connector
  id in two plugins); the other connectors load anyway.
- **"connector isn't installed".** Install or turn on the plugin that carries the connector, and restart.
- **Test connection fails.** The reason is short on purpose, so no secret or URL with credentials is shown. Check
  host, port, network rules and the sign-in method. A wrong password and an unreachable host give different reasons.
- **Driver refused on upload.** The reason names what doesn't match. Get the build the card lists, from the vendor's
  page.

Plugin Manager actions are logged on the logger `org.pentaho.helix.audit.plugins`, which the shipped `log4j2.xml`
keeps at INFO.
