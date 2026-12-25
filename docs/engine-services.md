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

The interface is added first and no caller uses it yet; the callers are switched in CWBA-876 and the runtime plugin
implements it in CWBA-877.
