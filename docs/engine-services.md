# Engine service interfaces

Helix has three engines: Reporting (the classic report engine), Pipelines (the Kettle engine) and Analysis (Mondrian
and olap4j). Each is being split into plugins: a runtime plugin that ships with Helix and a designer plugin that is
installed as an upgrade. This library holds the small interface of each engine, so that other parts of Helix (the
scheduler, data-access, the importer, the Studio plugins) call the engine without knowing its classes. The design is
the Confluence page "Engine plugins: Reporting, Analysis and Pipelines as installable plugins".

## Rules

- Core keeps only the interface. The engine's runtime plugin provides the implementation.
- Only JDK types and the types of the interface's own package cross the boundary: no engine class in a parameter,
  result or exception. A test (`ReportingServiceContractTest`) fails if one appears.
- This library has no dependency on the Pentaho platform. The runtime plugin registers its implementation as a bean in
  its `plugin.spring.xml`; a caller finds it with `PentahoSystem.get( ReportingService.class )`. A `null` answer means
  the runtime plugin is not installed: throw `ReportingUnavailableException` (HTTP status 503).
- Every call runs as the current user on the calling thread, and the implementation applies that user's permissions.

## Reporting (CWBA-875): `org.pentaho.helix.engines.reporting`

| Call | What it does |
|---|---|
| `engineVersion()` | the engine's version |
| `formats()` | the output formats this engine writes (`ReportFormat`: PDF, HTML_PAGED, HTML_STREAM, HTML_ZIP, XLS, XLSX, CSV, RTF, XML, TXT, PNG) |
| `render( RenderRequest, OutputStream )` | runs a report (a repository path or a report file's bytes), writes the output, returns page count, content type, suggested file name and warnings |
| `parameters( ReportSource, values, Locale )` | the report's parameters with choices, defaults and errors for the values given, to build a prompt |
| `describe( InputStream )` | title, description, author, locale and parameter names of a report file, without running it |

Failures are `ReportingException` with an HTTP status (400 refused request, 403 denied, 404 not found, 500 other);
a missing runtime plugin is `ReportingUnavailableException` (503).

The report importer calls `describe` since CWBA-876 (the server's own implementation answers `render` and `parameters`
with status 501); the runtime plugin implements all calls in CWBA-877.

## Pipelines (CWBA-883): `org.pentaho.helix.engines.pipelines`

The part of the Pipelines engine that the server itself needs: scheduled pipeline submission, run status, and a
transformation used as a data set. Code that only needs the engine's base layer (database definitions, encryption, the
virtual file system, the metastore) keeps using that library, which stays in the server.

| Call | What it does |
|---|---|
| `engineVersion()` | the engine's version |
| `describe( InputStream )` | kind (transformation or job), name, description, named parameters and step plugin ids of a pipeline file, without running it |
| `submit( RunRequest )` | starts a run (a repository path or a file's bytes, parameters, variables, log level) and returns a `RunHandle` at once |
| `status( runId )` | `RunStatus`: state (WAITING, RUNNING, FINISHED, FAILED, STOPPED), times, per-step row counts, the first error |
| `stop( runId )` | asks a run to stop |
| `log( runId, fromLine, maxLines )` | a `LogPage`; ask again with `nextLine` to follow a run |
| `dataset( DatasetRequest )` | runs a transformation and returns the rows of its output step as a `RowPage`, up to a limit |

Failures are `PipelineException` with an HTTP status (400 refused, 403 denied, 404 unknown pipeline or run, 409 wrong
state, 500 other); a missing runtime plugin is `PipelineUnavailableException` (503).

## Analysis (CWBA-891): `org.pentaho.helix.engines.analysis`

The part of the Analysis engine (Mondrian) that the rest of Helix needs. The olap4j API (about 0.5 MB) stays in the
server as the shared API of the OLAP engines and is not behind this interface: the Reporting data sources, the
Pipelines OLAP steps and Analytics Studio keep using it.

| Call | What it does |
|---|---|
| `engineVersion()` | the engine's version |
| `catalogs()` | the catalogs, with their cubes, that the current user may see |
| `describe( catalog, cube )` | `CubeInfo`: dimensions, hierarchies, levels and measures |
| `execute( MdxRequest )` | runs MDX and returns a `CellGrid` (axes of positions of members, cells with value and formatted text), cut at `maxCells` |
| `webService( request, response, headers )` | handles one request of the analysis web service for the thin servlet that stays in the server |
| `flushCache( catalogOrNull )` | empties the caches of one catalog or all |
| `putSchema( catalog, schemaXml, dataSource, overwrite )`, `removeSchema( catalog )` | add, replace or remove a schema (importer, data source wizard) |

Failures are `AnalysisException` with an HTTP status (400 MDX error, 403 denied, 404 unknown catalog, 409 schema exists,
500 other); a missing runtime plugin is `AnalysisUnavailableException` (503).

`IMondrianCatalogService` and `IAclAwareMondrianCatalogService` stay where they are, in the server's extensions module:
they hold no engine class, and their methods take the platform's session type, which this library does not depend on.

## Data service scans as server runs (CWDI-513): `com.crosswalkdata.helix.pipelines.ServerRunScans`

An optional service: Studio Pipelines provides it, and Helix Data Services uses it. A data service reads one step of a published pipeline, at the version it pins, for one SQL query. On a server whose workers take only the server's own runs, the worker installed with the server among them, that read must be a run of the server: the worker claims the pipeline from the server, sealed for it.

| Call | What it does |
|---|---|
| `version()` | the interface version the provider implements (`ServerRunScans.VERSION`, now 1). If the caller doesn't know it, it treats the service as absent |
| `open( Request )` | starts a scan for `user`: the pipeline path and pinned version, the step, the parameters, the scan as Tray takes it (`scanJson`) and limits. Returns a `Scan` once Tray has placed it |
| `Scan.stream()` | the rows, as Arrow IPC stream bytes. Read it to its end-of-stream marker |
| `Scan.finish()` | the `Outcome` (rows, bytes, push-down state); throws `ScanException` with `FAILED` or `LIMIT` when the scan didn't end well |
| `Scan.cancel()` / `close()` | stop it; the worker stops the pipeline |

`ScanException.reason()` is one of `NOT_ALLOWED`, `NOT_FOUND`, `NO_WORKER`, `LIMIT`, `FAILED` or `UNAVAILABLE`.

Unlike the engine interfaces, the user is passed in the request: a query runs on the data service's own threads. The provider:
- reads the pipeline with that user's rights;
- lists the scan in its runs, as kind `scan` with the user, the service and the version;
- audits the scan;
- counts it in the same per-user and fair-sharing limits as other runs.

Lookup: `PentahoSystem.get( ServerRunScans.class )`. When the answer is `null`, Studio Pipelines isn't installed, or is too old.
