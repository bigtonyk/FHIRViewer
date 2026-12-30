# FHIR Resource Viewer

A cross-platform desktop application for loading, viewing and inspecting **FHIR R4**
resources. It runs on Windows, macOS and Linux and is built with Java, JavaFX and
HAPI FHIR. It works entirely offline on files you already have, and can additionally
read from and write back to a FHIR server when you point it at one.

The application is a developer/inspection tool: it answers questions such as
*what is this element called, what datatype is it, what cardinality does it have, and
what does the specification say about it?*

## Status against the project plan

| Phase | Scope | State |
|-------|-------|-------|
| 1 | Maven project, JavaFX, HAPI FHIR, entry point | Done |
| 2 | File open, JSON/XML detection, parsing, type detection | Done |
| 3 | Dynamic resource tree (primitives, complex types, lists, extensions, references) | Done |
| 4 | JSON/XML views | Done |
| 5 | Validation with HAPI FHIR, issues shown in the UI | Done |
| 6 | Bundles: entry navigation, contained resources | Done |
| 7 | Packaging for Windows/macOS/Linux | Documented, see [Packaging](#packaging-phase-7) |
| 8 | Pretty View: human friendly resource rendering (Pretty View plan) | Done |
| Future list | Resource editing, creation and saving changes | Done |

## Requirements

| Tool | Version used | Notes |
|------|--------------|-------|
| JDK | 21 (Microsoft Build of OpenJDK 21) | `maven.compiler.release=21` |
| Maven | 3.9+ | or use the bundled `mvnw` / `mvnw.cmd` wrapper |
| JavaFX | 21.0.8 | resolved by Maven, no manual SDK install needed |
| HAPI FHIR | 8.12.0 | R4 model, parsers, validation |

The first build downloads HAPI FHIR and the R4 validation resources, which takes a
few minutes and roughly 100 MB of local Maven repository space.

## Build, test and run

```bash
# compile and run the unit tests
mvn clean test

# launch the application (Windows: use mvnw.cmd, or mvn if Maven is on the PATH)
mvn javafx:run

# launch and open a resource straight away (also works from a file association)
mvn javafx:run "-Djavafx.args=C:\path\to\patient.json"

# run from the packaged output instead (after mvn package; uses target/lib)
java -cp "target/classes;target/lib/*" com.spiraleyes.fhirviewer.Launcher   # Windows
java -cp "target/classes:target/lib/*" com.spiraleyes.fhirviewer.Launcher   # macOS / Linux
```

Use `com.spiraleyes.fhirviewer.Launcher`, not `Main`: `Main` extends
`javafx.application.Application`, and the JVM launcher refuses such a main class when
JavaFX is on the class path instead of the module path (*"JavaFX runtime components are
missing"*). `mvn javafx:run` uses the module path and therefore `Main`.

### Helper scripts in the repository root

None of these is needed to build, test or package the application, and CI uses none of
them. They are conveniences for running a tree that has already been built:

| Script | What it does |
|--------|--------------|
| `launch-app.cmd`, `launch-app.ps1` | Starts the viewer from `target/classes` plus `target/lib` with a JDK already on `PATH`, without Maven. Both expect `mvnw package` to have run first. |
| `ci-launch-console.ps1` | The same launch, but builds the `--module-path` for the platform-specific JavaFX jars explicitly and keeps a console attached, so start-up errors are visible instead of vanishing with `javaw`. |
| `ci-check-window.ps1` | Diagnostic for "it started but no window appeared": lists Java processes whose command line mentions the viewer and enumerates visible windows to find it. |

## What the application does

- **Opens FHIR JSON and XML files.** The format is detected from the content first and
  from the file extension second, so a `.json` file that actually contains XML still
  opens. You can also drag a file from the file manager and drop it onto the window.
- **Recent files:** *File > Open Recent* lists the last 10 files opened from disk.
  Only the file paths are stored, not the file content.
- **Detects the resource type automatically** through HAPI FHIR (no type picker).
- **Shows a resource tree** generated from the FHIR model:
  - nested complex datatypes, expanding to the full element path
  - repeating elements grouped with `[0]`, `[1]`, ... entries
  - primitive values rendered inline, for example `family: Smith`
  - extensions labelled with their canonical URL
  - references rendered as `Patient/123` (with the display name when present)
  - contained resources and Bundle entry resources as nested resources
- **Find in the document views:** the Pretty, JSON and XML tabs each have a find bar
  (`Ctrl+F`). It shows the match count (for example `2 of 5`), steps through matches with
  *Next* and *Previous*, and selects the matching node in the resource tree.
- **Details panel** for the selected element: element name, full path, datatype,
  cardinality (for example `0..*`), kind, value and the specification definition.
  The value row doubles as the editor: type a new value and press *Apply* (or `Enter`).
- **Edits values and adds entries.** Select an element in the tree, change its value in
  the Details tab and apply it; *Add entry* adds a new `[n]` entry to the repeating
  element that is selected. References are written as `Type/id` (an absolute URL also
  works) and the entered text is converted to the element's FHIR datatype, so an invalid
  date is reported instead of being stored.
- **Creates resources** (*File > New*, `Ctrl+N`): choose a type and start from an empty
  resource; all of its elements are listed so values can be filled in.
- **Saves changes** (`Ctrl+S`) back to the file the resource came from, or with
  *Save As* (`Ctrl+Shift+S`) to a new file (the file extension picks JSON or XML). The
  title bar shows `*` while there are unsaved changes and the window asks before they are
  discarded.
- **Undo** (`Ctrl+Z`) reverts the last edit; when the last change is undone the resource
  matches the saved file again.
- **Pretty View tab** (the default view) renders the resource the way a human would
  read it — see [The Pretty View](#the-pretty-view).
- **JSON and XML tabs** render the parsed resource pretty printed.
- **Bundle navigator**: inspect the Bundle itself or jump into any entry.
- **Validation** (Tools > Validate, `Ctrl+T`) reports errors and warnings with their
  FHIRPath location; the status bar shows a summary.
- **Compare** (*Tools > Compare...*): compare the displayed resource field by field
  with another local file or with its copy on a configured FHIR server. The result uses
  the same change table as version history: added, removed and changed fields.
- **Export** the currently displayed resource as JSON or XML (File menu).
- **Sample resources** under *File > Open Sample*.

Keyboard shortcuts: `Ctrl+N` new, `Ctrl+O` open, `Ctrl+S` save, `Ctrl+Shift+S` save as,
`Ctrl+Z` undo, `Ctrl+T` validate.

## Architecture

The JavaFX UI is fully separated from FHIR processing; the UI never talks to HAPI FHIR
directly.

```
com.spiraleyes.fhirviewer
|
+-- Main.java ................. JavaFX entry point
|
+-- ui/ ....................... JavaFX only: no FHIR logic
|   +-- MainWindow ............ menus, toolbar, layout, wiring
|   +-- ResourceTreeView ...... TreeView + cells + selection
|   +-- DetailsView ........... element metadata + value editing controls
|   +-- JsonView / XmlView .... read-only text views
|   +-- BundleView ............ Bundle entry navigation
|   +-- StatusView ............ status bar + validation messages
|
+-- service/ .................. application/service layer
|   +-- FhirService ........... single entry point used by the UI
|   +-- ResourceLoader ........ file / classpath / text loading, format fallback
|   +-- ResourceEditorService . edits the live model (values, entries, references)
|   +-- ResourceTemplateFactory  empty resources for File > New
|   +-- ValidationService ..... HAPI validation, lazily built and cached
|
+-- fhir/ ..................... FHIR layer
|   +-- FhirContextFactory .... the one place the FHIR version is chosen
|   +-- FhirModelAdapter ...... version independence boundary
|   +-- R4ModelAdapter ........ the ONLY class that imports org.hl7.fhir.r4.model
|   +-- ResourceParser ........ JSON/XML parsing + friendly errors
|   +-- ResourceSerializer .... JSON/XML rendering
|   +-- ResourceTreeBuilder ... builds the tree from model metadata
|
+-- pretty/ ................... Pretty View presentation model + formatting
|   +-- PrettyModelBuilder .... resource traversal -> PrettyDocument (generic)
|   +-- DataTypeFormatter ..... human friendly datatype renderings
|   +-- PrettyDocument / PrettyBlock / PrettyRow
|
+-- model/ .................... UI friendly view model
|   +-- ResourceNode / ElementInfo
|   +-- LoadedResource / ResourceFormat
|   +-- BundleEntryInfo
|   +-- ValidationIssue / ValidationReport
|
+-- util/ ..................... FileSupport (UTF-8 reading, BOM handling, writing)
```

### The viewer is generic

The rule from the plan is enforced by construction: **no FHIR resource or element is
hard-coded**.

- `ResourceTreeBuilder` walks the model through `FhirModelAdapter.propertiesOf(...)`.
  Element names, datatypes, cardinalities and definitions come from HAPI's model
  metadata (`org.hl7.fhir.r4.model.Base#children()` and the `Property` objects it
  returns) - never from a switch on the resource type.
- Choice elements such as `value[x]` are renamed to their actual type, so the tree shows
  spec-accurate paths like `Observation.valueQuantity` or `Patient.deceasedBoolean`.
- Everything else uses HAPI's version neutral interfaces (`IBaseResource`,
  `IPrimitiveType`, `IBaseReference`, `IBaseExtension`, `IIdType`).
- The single version specific class is `R4ModelAdapter`, which reads element metadata
  and Bundle entries. Supporting another FHIR version means adding one more adapter and
  pointing `FhirContextFactory` at it; the UI, services and tree builder stay untouched.

## Tests

`mvn test` runs the JUnit 5 suite, which holds 110 test classes. The table below names
the ones covering the core path; the rest sit in the same tree, under `server/rest`,
`server/smart`, `ui`, `service/scripting` and `workspace`. The two UI suites need a
display and skip themselves when no graphics environment is available, which is why CI
runs the Linux leg under Xvfb.

| Test class | Covers |
|------------|--------|
| `ResourceFormatTest` | JSON/XML detection from content, extension, BOM; misleading extensions |
| `ResourceParserTest` | JSON/XML parsing, type detection, choice types, Bundles, contained resources, malformed and non-FHIR input |
| `ResourceTreeBuilderTest` | nested elements, repeating elements and indices, primitive values, cardinality/datatype metadata, extensions, references, contained resources, Bundle entries, unpopulated-element toggle |
| `ResourceSerializerTest` | pretty printed JSON/XML, JSON to XML round trips, Bundle round trip |
| `DataTypeFormatterTest` | Pretty View datatype renderings: Quantity, Coding, CodeableConcept, HumanName, Address, ContactPoint, Reference, Period, dateTime, extensions |
| `PrettyModelBuilderTest` | Pretty View document structure: header rows, sections, repeating groups, backbone elements, contained resources, Bundle entries, minimal resources |
| `ResourceLoaderTest` | classpath/file/text loading, format fallback, BOM, missing files, malformed content, source file remembered after loading from a file |
| `ValidationServiceTest` | valid resource, missing required elements, never throwing |
| `FhirServiceTest` | end to end: tree + JSON + XML for a loaded resource, Bundle entry listing, entry trees, samples |
| `ResourceEditorServiceTest` | primitive edits (including single indexed entries), created-on-demand elements, new repeating entries, references, cloning; every primitive path the tree shows is editable |
| `ResourceTemplateFactoryTest` | empty resources for File > New, unknown types, the sorted type list |
| `LoadedResourceTest` | dirty/clean change tracking, Save As rebasing, new-resource labels |

Representative test resources live in `src/test/resources/fhir/` (Patient JSON and XML,
Observation with choice types, Observation with missing required elements, Bundle,
Patient with a contained resource, malformed JSON, JSON without a resource type,
plus Encounter, Organization and a minimal Patient for the Pretty View).

## The Pretty View

The **Pretty** tab is the default document view. It renders the resource as labelled
sections instead of raw JSON/XML, the way a clinical application would present it.
Like the tree it is completely generic — the same rules work for Patient, Observation,
Encounter, Organization, Bundles, contained resources and extensions:

- **Document header**: resource type, logical id, and resource level metadata
  (`Language`, profile declarations from `Meta`).
- **Summary rows**: top level primitives appear as labelled rows, for example
  `Gender: male`, `Birth Date: 1974-12-25`, `Status: final`.
- **Sections**: one titled block per top level complex value. Repeating elements get
  numbered sections (`Name 1`, `Name 2`, `Address 1`), and extensions are titled with a
  readable name derived from their canonical URL (`Patient Race` for
  `.../patient-race`).
- **Friendly datatype renderings** inside sections:
  - `HumanName` â†’ `John Jacob Smith` (or the `text` value when present)
  - `Address` â†’ `123 Main St, Springfield, IL 62701`
  - `ContactPoint` â†’ `+1-555-0100 (phone work)`
  - `Quantity` â†’ `72 beats/minute (UCUM /min)`
  - `Coding`/`CodeableConcept` â†’ `Heart rate (LOINC 8867-4)`
  - `Reference` â†’ `Dr. Alice Grey (Practitioner/example-gp)`; contained targets show as
    `(contained resource)`
  - `Period` â†’ `2024-05-01 â†’ (ongoing)`
  - `dateTime`/`instant` â†’ `2024-05-01 10:15:00 UTC`
  - `Narrative` (xhtml) is reduced to plain text, `base64Binary` is summarised by size
- **Backbone elements** (`Observation.component`), **contained resources** and
  **Bundle entries** become nested sections; a Bundle entry section is titled
  `Entry 1 — Patient/patient-a`.
- **Bundle navigation** works with the Pretty View: selecting an entry in the Bundle
  navigator renders that entry's pretty document.

When a datatype has no friendly rendering its primitive value text is shown directly,
so no value is ever silently dropped.

## App UI and navigation

The window is a modern desktop shell: a header bar with the application name,
Open/Validate actions, a tree search field, a theme toggle and a menu bar. The
left sidebar holds the resource tree and the Bundle navigator; the right pane
holds the document tabs (Pretty, Details, JSON, XML); a status bar shows the
validation messages at the bottom.

- **Select â†’ jump:** clicking a node in the resource tree now scrolls the open
  document tab (Pretty, JSON and XML) to the corresponding section or line and
  highlights it. Double-clicking a `Reference` in the tree navigates to the
  referenced resource when it is present in the loaded Bundle.
- **Themes:** the look is provided by an AtlantaFX theme plus the application
  stylesheets `src/main/resources/css/app.css` (tokens in `light.css` /
  `dark.css`, mapped onto the active theme's palette). The **Theme** menu in the
  header offers Primer Light/Dark, Nord Light/Dark, Cupertino Light/Dark and
  Dracula; adding a theme means adding one enum constant in `ThemeManager`
  without touching the rest of the Java code.
- **JSON view:** the JSON tab is a card with Copy and Format buttons.

## Releases

Each release attaches one zip per platform:

| Computer | File | Start |
|----------|------|-------|
| Windows | `FHIRViewer-<version>-windows.zip` | Double-click `FHIRViewer.exe`. |
| Mac with Apple silicon (arm64) | `FHIRViewer-<version>-macos-arm64.zip` | Open `FHIRViewer.app`. |
| Mac with Intel (x64) | `FHIRViewer-<version>-macos-x64.zip` | Open `FHIRViewer.app`. |

The zips are built by `.github/workflows/release.yml` when a version tag is
pushed. Each zip holds the app and its own Java runtime, so the user needs no
JDK. The macOS zips are made with `ditto`, which keeps the symlinks and file
permissions inside `FHIRViewer.app`. There is no Linux zip yet.

## Packaging (Phase 7)


`mvnw -Pdist package` produces the build that can be handed to someone: a launcher
plus a trimmed, private Java runtime, so the recipient needs no JDK and no commands to
type. On Windows that writes `target\dist-image\FHIRViewer\FHIRViewer.exe`; macOS and
Linux get the same application image in their own form. Because JavaFX is resolved by
Maven, the platform specific JavaFX jars already sit in `target/lib` for the platform
that performed the build. Build the package on the target operating system to produce
a native bundle - jpackage cannot cross-compile.

```bat
:: Windows (app-image; add --type msi for an installer)
jpackage --name FHIRViewer --input target/lib --main-jar fhir-viewer-2.2.0.jar ^
  --main-class com.spiraleyes.fhirviewer.Launcher --type app-image
```

```bash
# macOS / Linux
jpackage --name FHIRViewer --input target/lib --main-jar fhir-viewer-2.2.0.jar \
  --main-class com.spiraleyes.fhirviewer.Launcher --type app-image
```

Because JavaFX is resolved by Maven, the platform specific JavaFX jars already sit in
`target/lib` for the platform that performed the build. Build the package on the target
operating system to produce a native bundle.

A bare `jpackage` command over `target/lib` is not enough on its own: the runtime it
packs would miss modules the application reaches from the class path, and the app
would then fail at startup. The module list lives with the `jpackage` invocation in
the `dist` profile in `pom.xml`.

See **`docs/building-a-launchable-build.md`** for what lands where and how to diagnose
a misbehaving image.

## Documentation

The working documents live under `docs/`, out of the repository root:

- **`docs/user-guide/FHIR-Server-Functions.md`** — how to point the viewer at a FHIR
  server, read resources from it and write changes back. Start here if you are using
  the server features rather than changing them.
- **`docs/building-a-launchable-build.md`** — how to produce a build someone can
  launch by double-clicking, with no JDK installed on their machine. Read this
  if you are handing the viewer to someone rather than running it yourself.
- **`docs/plans/`** — the implementation plans, one per feature. Read the plan for a
  feature before changing it; each one records the design decisions behind the code.
  Note that the plan filenames and the "Phase" column in the status table above are
  **not** a single sequence: the security review, backward compatibility and the
  Open/Save work each have their own numbering, so link to a plan by filename
  rather than by number.
- **`docs/notes/`** — the original project plan and the loose requirement notes the
  plans were written from.
- **`docs/architecture/`** — assessments of the code as it actually stands. Start with
  `Current-Plugin-Architecture.md` before changing anything in `com.spiraleyes.fhirviewer.server`
  or the FHIR server dialogs: it records the plugin API, the UI/service/plugin path, the
  reusable HTTP/authentication/FHIR infrastructure, and the gaps the REST integration
  work has to fill.

Nothing outside `docs/` is required to build, test or run the application.

## Roadmap (from the plan's future enhancements)

StructureDefinition browsing, terminology lookup and multiple FHIR versions.

## License

FHIR Resource Viewer is free software: you can redistribute it and/or modify it
under the terms of the **GNU General Public License, version 3**
(SPDX: `GPL-3.0-only`) as published by the Free Software Foundation.

This program is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the [GNU General Public License](LICENSE) for more
details.

- Project home page: <https://github.com/bigtonyk/FHIRViewer>
- Contact: <bigtonyk@gmail.com>

The full license text ships with the project in [`LICENSE`](LICENSE).

### Bundled open-source libraries

The About dialog (**Help â†’ About**) lists the license of every associated
library. The families are:

| License | Libraries |
|---------|-----------|
| Apache License 2.0 | HAPI FHIR, HL7 `org.hl7.fhir` core, Jackson, Woodstox, Gson, Xpp3, Guava, Caffeine, Apache Commons (Codec, Compress, IO, Lang, Logging, Text), Apache HttpClient, Apache Santuario XMLSec, Thymeleaf, Attoparser, Unbescape, OGNL, Kotlin stdlib, OkHttp/Okio, Nimbus JOSE+JWT, JavaEWAH, Jakarta RegExp, SQLite JDBC, XMLResolver, JCL-over-SLF4J, OpenTelemetry, Google annotations (error-prone, jsr305, j2objc) |
| MIT | AtlantaFX (UI themes), SLF4J (API and Simple), Checker Framework annotations, PlantUML (MIT edition) |
| GPL v2 with Classpath Exception | JavaFX (OpenJFX) UI toolkit |
| Eclipse Public License 2.0 | JUnit 5 and JUnit Platform (testing only); Jakarta Annotations is dual-licensed EPL 2.0 / GPL v2+CE |
| Mozilla Public License 2.0 | Saxon-HE (XPath/XSLT engine used by validation) |
| ICU License (Unicode-3.0) | ICU4J |
| BSD 2-Clause | StAX2 API, CommonMark |
| BSD 3-Clause / Eclipse Distribution License 1.0 | Eclipse JGit, UCUM library |
| MPL 1.1 / LGPL 2.1 / Apache 2.0 (tri-licensed) | Javassist |

Consult each project for the complete license text.
