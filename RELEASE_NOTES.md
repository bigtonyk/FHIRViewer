# FHIR Viewer 2.2

The fourth numbered release. It adds macOS downloads next to the Windows
download: one zip for Apple silicon Macs and one for Intel Macs. The features
are the same as in 2.1.

## Getting it

Download one zip for your computer, unzip it, and start the app:

| Computer | Download | Start |
|----------|----------|-------|
| Windows | **FHIRViewer-2.2.0-windows.zip** | Double-click `FHIRViewer.exe`. |
| Mac with Apple silicon (arm64) | **FHIRViewer-2.2.0-macos-arm64.zip** | Open `FHIRViewer.app`. |
| Mac with Intel (x64) | **FHIRViewer-2.2.0-macos-x64.zip** | Open `FHIRViewer.app`. |

To check a download, compare its SHA-256 value with the matching value below.
A SHA-256 value is a fingerprint of the file. If the values match, the file
is complete and unchanged.

| File | SHA-256 |
|------|---------|
| `FHIRViewer-2.2.0-windows.zip` | `58a6512574179e86d5c596684ec70898350a345943a489750a4df5306517e78e` |
| `FHIRViewer-2.2.0-macos-arm64.zip` | `22ef233458d5c0e2e25cf333ec5d12e029df8e8fad15a4cfdaf294151b0a492c` |
| `FHIRViewer-2.2.0-macos-x64.zip` | `60b644e610e06a2d0c34587c7fab6043ca580fa0f9978496caa6452f00681b50` |

**You do not need Java, Maven or anything else installed.** Each download
contains the application and its own copy of the Java runtime.

Each build is made on the platform it runs on, because `jpackage` cannot
cross-compile. There is still no Linux build.

On macOS, the app is unsigned. macOS may refuse to open it on the first try.
Open System Settings, then Privacy & Security, and choose **Open Anyway**.

## Changes in 2.2

- The release pipeline now builds the macOS app for Apple silicon (arm64) and
  for Intel (x64), next to the Windows build, and attaches all three zips to
  one release.
- The macOS zip is made with `ditto`, so the symlinks and file permissions
  inside `FHIRViewer.app` stay intact when you unzip it.
- The macOS app has its own `.icns` icon.
- The tests also run on macOS in CI, on the same runners as the release build.

## Everything in 2.1

This release has the same features as 2.1: server writes in the Scripting
Console, SMART launch refinements, the reference explorer, the Validation
Workbench, and faster startup with more review hardening. The details are in
the 2.1 section below.

## Known gaps

- **Windows and macOS only.** There is no packaged Linux build for this
  release.
- **Unsigned.** Windows will warn about an unknown publisher, and antivirus may
  quarantine the executable. macOS may refuse to open the app until you allow
  it in Privacy & Security. There is no code-signing certificate for either
  platform.
- **No installer.** The zip is the deliverable; there is no `.msi`.
- **Very large responses are held in memory.**

# FHIR Viewer 2.1

The third numbered release. It adds server writes in the Scripting Console,
SMART launch refinements, a reference explorer, a Validation Workbench, and
faster startup with more review hardening.

## Getting it

Download **FHIRViewer-2.1-windows.zip**, unzip it, and double-click
`FHIRViewer.exe`.

**You do not need Java, Maven or anything else installed.** The download
contains the application and its own copy of the Java runtime.

This release attaches a **Windows** build. `jpackage` cannot cross-compile, so
macOS and Linux builds have to be produced on those platforms.

## Scripting server writes

- The Scripting Console can opt into server writes. **Allow server writes** is
  off by default and resets when a file or the example is loaded.
- The grant is bound to the server named in the warning and is revoked
  immediately when writes are turned off. A 50-write budget pauses long runs,
  and an unused grant expires after 15 minutes.
- With writes enabled, `fhir.create`, `fhir.update`, and `fhir.patch` can change
  the active server; `fhir.delete` requires confirmation before the request is
  sent.
- The **Writes** tab records each attempt and each run shows a write summary.
  Patch and delete accept an optional version for `If-Match`, and a timed-out
  write is reported as an unknown outcome rather than a safe retry.
- Undoing a delete restores the captured copy only while the id is still free.
  The restore carries `If-None-Match: *`, so a resource created at that id after
  the delete makes the server refuse the undo; the status line then reports that
  the id was taken by a new resource and that nothing was written, instead of
  overwriting it. A read that is refused or fails does not block the restore
  either, because the conditional write is what decides.
- Undoing a create deletes the resource the write made, through whichever API made
  it. For a SMART create that delete carries the session's bearer and the version
  the create produced as `If-Match`, so a resource replaced at that id since the
  create is left alone and the status line says nothing was deleted.
- **Review Unknown** for a timed-out create searches the identifiers the
  submitted resource carried. A search hit counts only when the resource really
  carries that identifier, one lookup failing no longer abandons the others, and
  the review reads up to five pages of ten before it answers, so a match past
  the first page is found and a truncated result is reported as unresolved
  rather than as not applied.
- An unknown outcome that is still unreviewed is not lost silently when the
  journal would be cleared: closing the console or the application, opening
  another script and loading the example all warn, name the writes, and ask for a
  review first, because the journal exists only while the console is open.
- `fhir` writes use the active server's saved credentials. `smart` can now create,
  update, patch and delete through the authorized SMART session: those requests
  carry only the session's bearer, reach only the URL it was granted for, and are
  accepted or refused by the scopes the server issued it. The console's write
  opt-in, scope, budget, delete confirmation and unknown-outcome reporting apply to
  both APIs; a SMART attempt is journalled as `SMART session`, and an update,
  patch or delete through the session captures the prior resource so Undo Last
  Write can restore it through the same bearer.

## Reference explorer

- Open loaded, contained and server reference targets from the reference dialog.
- Search the server for inbound references on request, across the reference
  parameters for each resource type, with a note when the search is capped.
- Follow references with a back and forward trail, check references across a
  Bundle, see tree marks, and open external reference URLs.

## Validation Workbench

- Validate one resource or a batch, with grouped reports and rerun support.

## Viewing and workflow

- Find in document views.
- Drag and drop, recent files, and resource comparison.
- Faster startup: hidden tab views are created lazily and the window appears
  early. The loading screen follows the saved theme.
- Hardened large-file and edit handling.

## SMART on FHIR

- Choose scopes from the server's advertised scope catalog, with Launch-time
  warnings and a requested-versus-granted comparison.
- Use a registered redirect URI on its fixed port, refresh tokens, federated
  identity-provider and login-hint launch parameters, and a fresh login after
  logout.

## Reliability and security

- Hardened URL, redirect, token, credential, archive and file-size handling.
- Saved credentials survive a server URL edit by moving and re-encrypting the
  entry, and the secret ciphertext is bound to its entry key.
- Workspace recovery snapshots and archives are protected, and recovery restores
  reliably after an unexpected exit.
- Server timeouts now apply to HAPI searches and reads, and plugins on one FHIR
  context share their timeout routes.

## Known gaps

- **Windows-only attachment.** Packaged macOS and Linux builds have not been
  produced for this release.
- **Unsigned.** Windows will warn about an unknown publisher, and antivirus may
  quarantine the executable. There is no code-signing certificate.
- **No installer.** The zip is the deliverable; there is no `.msi`.
- **Very large responses are held in memory.**

# FHIR Viewer 2.0

The second numbered release. It builds on the 0.1 viewer with workspaces,
scripting automation, SMART on FHIR, a raw REST console, stronger server
integration, and a searchable in-app documentation set.

## Getting it

Download **FHIRViewer-2.0-windows.zip**, unzip it, and double-click
`FHIRViewer.exe`.

**You do not need Java, Maven or anything else installed.** The download
contains the application and its own copy of the Java runtime.

This release attaches a **Windows** build. `jpackage` cannot cross-compile, so
macOS and Linux builds have to be produced on those platforms. The source
checkout also includes `launch-app.sh` and `run-java21.sh` helpers for running
from a local build; they are not part of the Windows zip.

## Highlights in 2.0

### Workspaces

- Save and reopen a workspace containing the configured servers, open resource,
  tree and tab selection, FHIRPath entries, validation packages, and REST
  workbench state.
- Recovery snapshots protect unsaved work across an unexpected exit.
- Workspace archives are portable and can be opened on another machine.

### Scripting console

- Embedded JShell console with Run, Run Tests, Stop, Reset Session, Open, Save,
  Save As, and Example commands.
- Read and search FHIR resources through `fhir`, inspect servers through
  `server`, validate resources through `validation`, display results through
  `viewer`, and read through a SMART session through `smart`.
- Batch processing, paging, assertion helpers, and isolated test suites with
  per-case results.
- Saved scripts run in a fresh session; the unsaved editor keeps the
  interactive session.
- The Scripting Console is read-only in this build: create, update, patch, and
  delete are refused before a request is sent.

### SMART on FHIR

- SMART Launch Workbench with configuration discovery and Authorization Code +
  PKCE through the system browser.
- Session panel showing granted scopes, launch context, and token expiry.
- The authorized session is shared with the Scripting Console.
- **Log out** revokes the session; tokens stay in memory and are never written
  to disk.
- Scripts can read through the session with `smart.read`, subject to granted
  scopes and expiry.

### REST console

- **Tools -> REST Console...** sends any `GET`, `POST`, `PUT`, `PATCH`, or
  `DELETE` request to a configured server or a custom URL.
- Query parameters preserve order and repeated names; headers, request bodies,
  and content types are editable.
- Anonymous, Basic, and Bearer authentication, plus an OAuth client-credentials
  token fetch.
- Paste cURL to fill the form, and Copy as cURL to export it without
  credentials.
- Response Body, Entries, Headers, and Errors tabs; open a returned FHIR
  resource in the main viewer or save the raw body.
- Browser-style remembered request state, but credentials and request bodies
  are never persisted.

### Server integration

- Plugin-based server support for the standard FHIR REST API and vendor
  plugins.
- Read, search, create, update, patch, and delete with validation and conflict
  detection.
- Server status, capabilities, operations, and Implementation Guide package
  management.
- Improved error messages, credential handling, request deadlines, and
  packaged-build logging.

### Guides and interface

- In-app User Guide, SMART on FHIR Launch Guide, and Scripting Guide, with
  contents navigation, search, Back history, and copyable code samples.
- Contextual guide links from the SMART Workbench and Scripting Console.
- Improved themes, dialogs, screen fitting, and a scrollable Pretty View.

## Existing capabilities

The resource viewer still includes:

- Opening FHIR JSON and XML with content-based format detection.
- A resource tree generated from the FHIR model, with element documentation,
  datatypes, cardinalities, and multiplicity.
- In-place value editing with FHIR datatype conversion and undo.
- Resource creation, JSON/XML views, Bundle navigation, validation, FHIRPath,
  StructureDefinition browsing, terminology lookup, and export.
- Drag and drop, resource comparison, and sample resources.

## Known gaps

Stated plainly, so nothing here reads as working when it does not.

- **Windows-only attachment.** The packaged macOS and Linux builds have not
  been produced for this release. The source launchers require a local JDK and
  build.
- **Unsigned.** Windows will warn about an unknown publisher, and antivirus may
  quarantine the executable. There is no code-signing certificate.
- **No installer.** The zip is the deliverable; there is no `.msi`.
- **Scripting is read-only.** The Scripting Console refuses writes in this
  build.
- **No SMART refresh-token use.** When the access token expires, authorize
  again in the Workbench.
- **The REST console keeps one request.** There are no saved collections,
  request history, or environment variables. Writes and deletes are real and
  are not validated or confirmed by the console.
- **Very large responses are held in memory.**
- **Server operation coverage varies.** Vendor endpoints and specification
  operations depend on what the target server implements.

## Feedback

Please report what does not work, with the server, request, and response where
possible. The most useful reports are the ones that show the exact request that
failed and what the viewer did instead.
