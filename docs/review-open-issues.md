# Open code review issues

Status: tracked from the full review. Fixed items are checked off as they land.
The open cleanup items are listed once under "Low / cleanup".

## Critical / high

- [x] Forwarding startup race: fixed. `Main.init()` takes the listener before the window
  is built; requests wait in a pending queue until the window is ready.
  - Handoff check: `init()` starts the listener on the JavaFX launcher thread. The
    listener thread adds requests to `pendingForwards` under `forwardLock` until
    `start()` sets `readyWindow`, `readyStage` and `forwardReady = true` in one
    `synchronized` block. Both sides use the same lock, so the window and the ready flag
    are always seen together, and `showForwarded` runs on the JavaFX thread through
    `Platform.runLater`. A queue keeps all early requests, so two quick starts do not
    drop the first.
  - Manual check (not run yet): start the app, then during the first window build start a
    second process with a file and a third with a launch link. Confirm one window opens
    and both requests are handled in order. Then repeat with "Allow multiple windows" on
    and confirm a new window opens without forwarding.
  - Tests (not run yet): `SingleInstanceTest` covers the file lock, wait and forward
    paths, but no test starts the real JavaFX `Main` listener before the window. A UI test
    would need a JavaFX toolkit; the manual check above is the current guard.
- [x] Workspace recovery snapshots: fixed. A new service finds the newest snapshot on
  disk, restore sets workspace metadata, start-up offers it, and Save keeps its path.
- [x] Scripting write outcome: fixed. A timeout or a connection error that may happen
  after send is recorded as `UNKNOWN`; only refused/unknown-host/no-route stay `FAILED`.
- [x] History next link: fixed. The server `next` link is resolved against the request
  URL, so `?page=2` and relative links become full URLs. Non-HTTP links are dropped.
- [x] Workspace ZIP gaps: fixed. Entry count, names, declared sizes, file size and actual
  read bytes are capped; streams are closed. `:` and `\\` are rejected in entry names.
- [x] Unbounded file reads: fixed. `FileSupport.readText` caps at 64 MB; the scripting
  console opens files through it.

## Medium

- [x] `ResourceHistoryPage.nextPageToken()` aliasing: already guarded. The record copies
  the list with `List.copyOf` and the token is an immutable string.
- [x] `SourceEditorService` validator: not a duplicate implementation. It uses
  `ValidationService`, the same class as `FhirService`. Each service creates its own
  `ValidationService` instance from its `FhirContext`; no other validator exists.
- [x] `FHIRPathService`: fixed. The engine now comes from the supplied `FhirContext`.
- [x] `ResourceTreeBuilder`: fixed. Depth stops at 100, so a deep tree cannot overflow.
- [x] `pom.xml`: fixed. `maven-clean-plugin` pinned to 3.4.1.
- [x] Release workflow: fixed. All actions in `release.yml` and `ci.yml` use full SHAs
  with a version comment.

## Low / cleanup

- [x] `DataTypeFormatter` repeated `adapter.propertiesOf` walks: fixed. A per-call
  `ThreadLocal` property cache (`withPropertyCache`) serves `propertiesOf` for all
  lookups in one top-level `summarize` or `extensionName` call, and clears when the
  outermost call returns. Each element is walked once per summary.
- [x] Repeated background-worker blocks in `ServerResourceActions`: fixed. One helper,
  `runDaemon(name, work)`, starts every daemon worker thread (`runServerWrite`,
  `reloadFromServer`, `runPatch`, `delete`).
- [x] Repeated issue handling in `ServerResourceActions`: fixed. One helper,
  `issuesOf(failure)`, reads issues from a `ServerOperationException`; `runPatch` and
  `delete` now share one `catch (Throwable)` shape.
- [x] Duplicate highlight clear: fixed. `validateDisplayedResource` now calls
  `documentSession.showValidation(report)` only. The single highlight clear lives in
  `DocumentSession.showValidation`.
- [x] Duplicate forwarding entry points: fixed. `Main.main` now calls `Launcher.main`,
  so the forward check lives only in `Launcher`.

## Checked, no longer open

- [x] Duplicate server lookup: `MainWindow.checkReferences` now calls
  `ServerResourceActions.serverFor`. Result/issue handling duplicates are fixed above.

## Verification

- `test-compile` passes.
- Targeted tests pass, including workspace recovery, workspace wiring, ZIP round trip,
  FHIRPath, resource tree, server history, scripting, and single-instance tests.
