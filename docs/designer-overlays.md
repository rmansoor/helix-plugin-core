# Pipeline Designer overlays

A step or job entry plugin can say how its settings look in the Pipeline Designer: their titles, widgets, tabs, and
where each one sits in the XML Kettle writes for the step. It does this with an overlay, a JSON file in its jar. The
designer derives a settings form from the step and merges the overlay over it. So a new plugin's settings look right
without a Studio Pipelines change or release (CWDI-507).

The format is written down in one class, `com.crosswalkdata.helix.plugins.designer.OverlayFormat`. The Plugin Manager
checks overlays with it at install, and Studio Pipelines tests that it renders exactly its widgets.

## Where it goes

- **In the jar:** `META-INF/helix-designer/steps/<step id>.json`, or `META-INF/helix-designer/entries/<entry id>.json`
  for a job entry, in a jar of the package's `pdi/` part.
- **In the manifest:** list it in `provides.designerOverlays`:

  ```json
  "provides": {
    "steps": ["DataMasking"],
    "designerOverlays": [{ "kind": "step", "id": "DataMasking" }]
  }
  ```

- **Its own steps only:** each overlay must be for one of the plugin's own `steps` (kind `step`) or `jobEntries`
  (kind `entry`). The designer looks for it through the class loader of the plugin that provides the step, so a
  plugin can't change another plugin's or a stock step's form.

## The format

```json
{
  "x-format": 1,
  "properties": {
    "FIELDS": {
      "type": "array", "title": "Fields", "x-xml-path": "fields", "x-xml-item": "field",
      "items": {
        "type": "object",
        "properties": {
          "NAME": { "type": "string", "title": "Field", "x-xml-path": "name", "x-source": "fields" },
          "RULE": { "type": "string", "title": "Rule", "x-xml-path": "rule", "x-widget": "select",
                    "enum": ["HASH", "MASK"], "x-enum-names": ["Hash", "Mask"] }
        }
      }
    },
    "keyfile": { "type": "string", "title": "Key file", "x-xml-path": "keyfile" }
  },
  "x-tabs": [{ "title": "Fields", "properties": ["FIELDS"] }, { "title": "Keys", "properties": ["keyfile"] }],
  "x-file": { "keyfile": { "widget": "file" } }
}
```

| Key | What |
|---|---|
| `x-format` | Required. The overlay format, `1`. |
| `properties` | The settings, merged by key into the derived ones. A new key adds a setting the derivation couldn't place. |
| `x-hide` | Keys of derived settings to leave out of the form. |
| `x-tabs` | Groups settings into tabs: each `{ "title": ..., "properties": [keys] }`. |
| `x-file` | Gives settings a file widget: `{ "<key>": { "widget": "file" } }`. |

A setting may use `type`, `title`, `description`, `enum`, `default`, `format`, `minimum`, `maximum`, `required`,
`properties` and `items` with their JSON Schema meaning, and these:

| Key | What |
|---|---|
| `x-widget` | How the form shows it: `text`, `number`, `toggle`, `select`, `code`, `password`, `connection`, `step`, or a file widget, `path`, `file`, `folder`, `file-save`, `repository`. Without one, the type decides. |
| `x-enum-names` | The labels shown for `enum` values. |
| `x-source` | Where a value can be picked from, for example `fields` (the incoming fields). |
| `x-file-filter` | The file browser's filter, for example `*.csv;*.txt`. |
| `x-enabled-by` | The key of the toggle that turns this setting on. |
| `x-get-fields`, `x-get-fields-from`, `x-get-fields-also` | A list's Get fields button. |
| `x-helper` | A helper button for the setting. |
| `x-xml-path` | Where Kettle writes it, relative to the step's element: a plain element path such as `keyfile` or `settings/key_file`. |
| `x-xml-item`, `x-xml-parallel`, `x-xml-numbered`, `x-xml-count` | How a list's rows are written: one element per row, or rows as elements of the same position inside the container. |
| `x-true`, `x-false`, `x-enum-xml`, `x-enum-java` | The text Kettle writes for a toggle's values or an enum's values. |

## Data only

An overlay is data. It has no place for code, markup or addresses, and its titles and descriptions are shown as
plain text.

## What the Plugin Manager checks

At install, upgrade and preview, each overlay the manifest lists is checked:

- **Refused**, with the jar and the file named:
  - it isn't in a jar of `pdi/`;
  - it isn't valid JSON (no comments, no key twice) or a part has the wrong shape;
  - its `x-format` is missing, or newer than the server reads. A newer format needs a newer Helix.
- **Installed with a warning** in the preview and the log, and the designer leaves that part out, so the setting
  shows as the derived form:
  - a key the designer doesn't know;
  - a widget the designer doesn't know;
  - an `x-xml-path` that isn't a plain relative element path;
  - an overlay in a jar that the manifest doesn't list (it isn't checked), or one in more than one jar.

So a plugin written for a newer designer still installs on an older server.

## Checking it in the plugin's build

`OverlayFormat.check(bytes, name)` runs the install check. `OverlayFormat.pathsNotWritten(bytes, written)` is the
conformance check: give it the element paths in the XML Kettle writes for a new step with default settings, and it
names each setting whose `x-xml-path` isn't one of them. A list is checked at its container, as a new step's lists are
empty. The Kettle side, which writes the step and collects its paths, is in Studio Pipelines.
