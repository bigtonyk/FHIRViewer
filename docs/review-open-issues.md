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
  - Manual check (done 2026-12-25, Windows): started the app, then started a second
    process with `samples/patient-example.json` and a third with a valid
    `fhirviewer://` link during startup. One window opened and showed Patient/sample-patient,
    then the SMART Launch Workbench opened for the link; the second and third processes
    exited with code 0. With "Allow multiple windows" on, a new process opened a second
    window (new process id) with its file and did not forward. With the workbench dialog
    open, a forwarded file opened only after the dialog closed and the status bar said it
    was waiting. The preference was turned off again afterwards.
  - Repeatable check: `scripts/manual-startup-forwarding-check.sh` runs the startup race
    against a temporary home directory. It waits for the listener, forwards a file and a
    launch link during the window build, and checks the app log for acceptance order and
    for both requests opening after the window is ready. It passed on 2026-12-25.
  - Test notes: `SingleInstanceTest` covers the file lock, wait and forward paths and
    the "Allow multiple windows" bypass. `ForwardedRequestQueueTest` covers the waiting
    queue, replacement reporting, dialog blocking, and newest-request-wins behavior.
    `ForwardedLaunchQueueUiTest` covers dialog detection on a real JavaFX toolkit and is
    skipped when no display is available. `StartupForwardingTest` drives the real listener
    before the window is ready and checks that early requests wait in order and later ones
    pass through. The manual check above and its script remain the guard for the real
    JavaFX window build.
    Command: `./mvnw -q -Dtest=SingleInstanceTest,ForwardedRequestQueueTest,ForwardedLaunchQueueUiTest,StartupForwardingTest test`.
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
- [ ] Still open: a live SMART end-to-end check against a public test server. It needs
  a browser login and cannot be automated without an account, so it stays a manual step.

## Follow-up from the manual check

Done on 2026-12-25:

- [x] Forwarding records each outcome in the log without request values or launch tokens:
  accepted, refused, queued, replaced, opened, and brought to front. Tests:
  `StartupForwardingTest`, `SingleInstanceTest`, `ForwardedRequestQueueTest`.
- [x] A request that replaces a waiting request now says so in the status bar. The queue
  returns a `REPLACED` outcome instead of a plain `QUEUED`. Test:
  `ForwardedRequestQueueTest`.
- [x] Startup timing is logged when the window becomes ready. On Windows this machine
  measured about 6.5 s to build the window (about 11 s on the first cold run), with about
  150 ms for listener start. No startup optimization was applied yet; this log is the
  measurement to guide one.
- [x] The restore confirmation and status now say that restoring removes the snapshot and
  older copies of the same workspace.
- [x] `docs/plans/scripting/` is in `.gitignore`: the full plan lives in git history, so
  the leftover local README stays untracked without showing as a change.
- [x] CI already runs the full suite on Windows and on Ubuntu under Xvfb (`ci.yml`), so
  the UI tests do not silently skip on the Linux leg.

## Recent hardening follow-up

Fixed in commits `5c8a1b2`, `255a73b`, `6f2560f`, `ad39e2c` and `f61e3a3` on `develop`.

- [x] HAPI client redirects carrying credentials: fixed. HAPI builds real requests from the shared `FhirContext` client factory, so that factory and the per-server validation factory both disable redirect handling. Tests: `StandardFhirRestPluginTest`.
- [x] Server timeout ignored by HAPI searches and reads: fixed. The context factory now routes each request URL to the factory for that server's timeout, and all plugins on one context share that routing state. Tests: `StandardFhirRestPluginTest` (single plugin and two plugins on one context).
- [x] Cross-origin redirect headers: fixed. `JdkHttpRestClient` keeps only safe headers across an origin change and drops all others, including unknown secret headers. Tests: `JdkHttpRestClientAuthTest`.
- [x] `SecretBox` without associated data: fixed. New values use `v2$` and bind the ciphertext to the entry key with AES-GCM AAD; legacy `v1$` values still decrypt. Tests: `PluginSettingsStoreTest`, `ServerDefinitionPersistenceTest`.
- [x] Credential URL-edit conflict: fixed. Renaming a server with the same URL keeps its password. Saving a changed URL under the same server id moves the entry and re-encrypts the secret, while a bare lookup still refuses a changed URL. Tests: `ServerCredentialSaverTest`, `PluginSettingsStoreTest`.
- [x] Workspace captures and file permissions: fixed. Workspace captures drop secret-like headers and the REST workbench user name. Workspace archives are owner-only and the recovery directory is owner-only on POSIX. Tests: `ConnectionsWorkspaceStateProviderTest`, `RestWorkbenchWorkspaceStateProviderTest`, `WorkspaceArchiveRoundTripTest`, `WorkspaceRecoveryServiceTest`, `SingleInstanceTest`.
- [x] Server dialog task guards and typed reads: fixed. Dialog work uses a task token that cancels late results, clears stale rows and validates the returned resource type and id. Tests: `ServerUiSmokeTest`.
- [ ] Manual check still needed: verify owner-only permissions for workspace archives, recovery files and the recovery directory on Linux or macOS. The POSIX permission tests skip on Windows.
- [ ] Manual check still needed: check a live server redirect with credentials and confirm the client refuses it without sending the credential to the new location.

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
- Full test suite passes: `./mvnw test` ran 1,564 tests on 2026-12-29 with 0 failures, 0 errors, 2 skipped (POSIX permission tests on Windows), and `BUILD SUCCESS`.
- Server-timeout focused tests pass: `./mvnw -q test -Dtest=StandardFhirRestPluginTest,StandardFhirOperationsTest,FirelyPluginTest`.
- Earlier baseline run: 1,384 tests with 0 failures, 0 errors, 0 skipped, and `BUILD SUCCESS`.
- Targeted tests pass for workspace recovery, workspace wiring, ZIP round trip,
  FHIRPath, resource tree, server history, scripting, single-instance forwarding queue,
  HTTP and package limits, plugin jar scanning, and SMART URLs.
- Latest review follow-up test commands:
  - `./mvnw -q -Dtest=WorkspaceRecoveryServiceTest,WorkspaceWiringTest,ServerSearchResultTest,ServerUiSmokeTest test`
  - `./mvnw -q -Dtest=JdkHttpRestClientTest,JdkHttpRestClientAuthTest,PackageRegistryServiceTest,PackageInstallerTest,NpmPackageReaderTest,IgPackageManagerLoadAllTest,IgPackageManagerTest,PluginJarScannerTest,PluginLoaderTest,SmartUrlsTest,SmartLaunchLinkTest,SmartConfigurationTest,SmartDiscoveryServiceTest,SmartAuthorizationRequestTest,SmartFhirAccessTest test`
  - `./mvnw -q -Dtest=SmartUrlsTest,SmartLaunchLinkTest,SmartConfigurationTest,SmartDiscoveryServiceTest,SmartAuthorizationRequestTest,SmartLaunchConfigTest,SmartTokenExchangeTest,SmartSessionRefreshTest,SmartFhirAccessTest,SmartAuthorizationFlowTest test`
- Manual startup forwarding check run on 2026-12-25 on Windows: passed by hand and by
  `scripts/manual-startup-forwarding-check.sh`.
- Follow-up tests: `./mvnw -q -Dtest=StartupForwardingTest,ForwardedRequestQueueTest,ForwardedLaunchQueueUiTest,SingleInstanceTest,WorkspaceRecoveryServiceTest,WorkspaceWiringTest test`
  passed.
