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
    and confirm a new window opens without forwarding. Check that a forwarded request
    waits while a modal dialog is showing and opens after the dialog closes.
  - Test notes: `SingleInstanceTest` covers the file lock, wait and forward paths and
    the "Allow multiple windows" bypass. `ForwardedRequestQueueTest` covers the waiting
    queue, dialog blocking, and newest-request-wins behavior. `ForwardedLaunchQueueUiTest`
    covers dialog detection on a real JavaFX toolkit and is skipped when no display is
    available. No automated test yet starts the real JavaFX `Main` listener before the
    window is built; run these three tests and keep the manual check above as the guard
    for that startup window.
    Command: `./mvnw -q -Dtest=SingleInstanceTest,ForwardedRequestQueueTest,ForwardedLaunchQueueUiTest test`.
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

## Latest code review follow-up

These findings are fixed in commit `520f542` and the follow-up hardening commit on
`develop`. Targeted tests for each area and the full test suite passed.

- [x] SMART script bypass: fixed in `520f542`. Each binding set gets its own `SmartApi`
  with its own `WritePolicy`, sharing only live session state through
  `SmartSessionSource`. Reads stay available for any active SMART session and are not
  restricted by `WritePolicy`; that policy controls only writes (write opt-in,
  operation/resource scope, budget, journal, and destructive confirmation). Undo lives
  in `SmartSessionUndo` and is not bound to scripts. Tests: `SmartApiTest`,
  `SmartApiWriteTest`, `ScriptingConsoleSmokeTest`.
- [x] Cross-origin paging and search/history logging: fixed in `520f542`. Paging and
  history links must stay on the same HTTP(S) origin with no embedded credentials.
  Search and history logs hide criteria values and query strings. Tests: `RestUrlsTest`,
  `StandardFhirOperationsTest`, `StandardFhirRestPluginTest`, `ServerHistoryTest`,
  `RawSearchTest`, `JdkHttpRestClientTest`, `RestRequestTest`, `FirelyPluginTest`.
- [x] Data-loss paths: fixed in `520f542`. `ServerManagerDialog` reports edits on X
  and Esc; search dialogs clear results and paging on server change and keep the
  producing server; Save Workspace clears the recovery snapshot; snapshots sort by
  timestamp. Saving and restoring remove only the snapshots owned by that window,
  plus the restored snapshot and older copies of the same workspace. Tests:
  `WorkspaceRecoveryServiceTest`, `WorkspaceWiringTest`, `ServerSearchResultTest`,
  `ServerUiSmokeTest`.
- [x] Resource limits: fixed in `520f542`. `JdkHttpRestClient` caps streamed responses
  at 32 MB; `PackageRegistryService` caps metadata at 8 MB and downloads at 128 MB; IG
  archives are capped at 128 MB, 10,000 entries and 512 MB expanded, with dependency
  paths kept inside the package directory; PAX size overrides and data after the tar end
  marker are checked; plugin jar scans cap jars, jar size, entries, service file size and
  declared classes and stop reading folder entries at the jar cap; SMART URLs and the
  discovery issuer reject embedded credentials. Tests:
  `JdkHttpRestClientTest`, `JdkHttpRestClientAuthTest`, `PackageRegistryServiceTest`,
  `NpmPackageReaderTest`, `PackageInstallerTest`, `IgPackageManagerLoadAllTest`,
  `IgPackageManagerTest`, `PluginJarScannerTest`, `PluginLoaderTest`, `SmartUrlsTest`,
  `SmartLaunchLinkTest`, `SmartConfigurationTest`, `SmartLaunchConfigTest`,
  `SmartDiscoveryServiceTest`, `SmartAuthorizationRequestTest`, `SmartTokenExchangeTest`,
  `SmartSessionRefreshTest`, `SmartFhirAccessTest`, `SmartAuthorizationFlowTest`.
- [ ] Still open: the manual startup forwarding check above and a live SMART end-to-end
  check against a public test server.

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
- Full test suite passes: `./mvnw test` ran 1,381 tests with 0 failures, 0 errors,
  0 skipped, and `BUILD SUCCESS`.
- Targeted tests pass for workspace recovery, workspace wiring, ZIP round trip,
  FHIRPath, resource tree, server history, scripting, single-instance forwarding queue,
  HTTP and package limits, plugin jar scanning, and SMART URLs.
- Latest review follow-up test commands:
  - `./mvnw -q -Dtest=WorkspaceRecoveryServiceTest,WorkspaceWiringTest,ServerSearchResultTest,ServerUiSmokeTest test`
  - `./mvnw -q -Dtest=JdkHttpRestClientTest,JdkHttpRestClientAuthTest,PackageRegistryServiceTest,PackageInstallerTest,NpmPackageReaderTest,IgPackageManagerLoadAllTest,IgPackageManagerTest,PluginJarScannerTest,PluginLoaderTest,SmartUrlsTest,SmartLaunchLinkTest,SmartConfigurationTest,SmartDiscoveryServiceTest,SmartAuthorizationRequestTest,SmartFhirAccessTest test`
  - `./mvnw -q -Dtest=SmartUrlsTest,SmartLaunchLinkTest,SmartConfigurationTest,SmartDiscoveryServiceTest,SmartAuthorizationRequestTest,SmartLaunchConfigTest,SmartTokenExchangeTest,SmartSessionRefreshTest,SmartFhirAccessTest,SmartAuthorizationFlowTest test`
- Not run yet: the manual startup forwarding check.
