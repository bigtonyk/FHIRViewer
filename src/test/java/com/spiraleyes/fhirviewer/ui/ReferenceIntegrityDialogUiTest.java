package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerPluginRegistry;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.server.StandardFhirRestPlugin;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenTarget;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.TableRow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;

/**
 * Drives the reference integrity dialog on a real JavaFX toolkit: local references are
 * classified and shown clearly, a filter keeps only problems, selecting a row locates the
 * element, and missing references are checked on a stub server.
 */
class ReferenceIntegrityDialogUiTest {

    private static final String PATIENT = """
            {
              "resourceType": "Patient",
              "id": "p1",
              "contained": [ { "resourceType": "Organization", "id": "org1", "name": "Clinic" } ],
              "managingOrganization": { "reference": "#org1" },
              "generalPractitioner": [
                { "reference": "Practitioner/found" },
                { "reference": "Practitioner/missing" },
                { "reference": "http://other.example.org/fhir/Practitioner/p3" }
              ]
            }
            """;

    private static final String STATUS_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1" } },
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" } } }
              ]
            }
            """;

    private static final String EXPLORER_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1",
                  "contained": [
                    { "resourceType": "Organization", "id": "org1", "name": "Clinic" }
                  ],
                  "managingOrganization": { "reference": "#org1" },
                  "generalPractitioner": [ { "reference": "Practitioner/missing" } ],
                  "link": [ { "other": { "reference": "Observation/o1" } } ] } },
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" } } }
              ]
            }
            """;

    private static final String SCOPE_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1",
                  "generalPractitioner": [ { "reference": "Practitioner/missing" } ] } },
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" },
                  "subject": { "reference": "Patient/p1" } } }
              ]
            }
            """;

    private static final String CAPABILITIES = "{ \"resourceType\": \"CapabilityStatement\","
            + " \"status\": \"active\", \"date\": \"2024-01-01\", \"kind\": \"instance\","
            + " \"fhirVersion\": \"4.0.1\", \"format\": [ \"json\" ], \"rest\": [ {"
            + " \"mode\": \"server\", \"resource\": [ { \"type\": \"Patient\", \"interaction\": ["
            + " { \"code\": \"read\" } ] } ] } ] }";

    private static final String PRACTITIONER = "{ \"resourceType\": \"Practitioner\","
            + " \"id\": \"found\" }";

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

    private final FhirService fhirService = new FhirService();
    private HttpServer server;
    private FhirServerService service;
    private ServerDefinition definition;
    private String baseUrl;
    private final List<String> requestedPaths = Collections.synchronizedList(new ArrayList<>());
    private volatile CountDownLatch holdGate;
    private volatile String holdPath;

    @BeforeAll
    static void startToolkit() throws InterruptedException {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        try {
            Platform.startup(() -> {
                Platform.setImplicitExit(false);
                STARTED.countDown();
            });
            STARTED.await(30, TimeUnit.SECONDS);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(() -> Platform.setImplicitExit(false));
            STARTED.countDown();
        } catch (Throwable toolkitProblem) {
            TOOLKIT_FAILURE.set(toolkitProblem);
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "No display available for the JavaFX toolkit.");
        org.junit.jupiter.api.Assumptions.assumeTrue(TOOLKIT_FAILURE.get() == null,
                "The JavaFX toolkit did not start: " + TOOLKIT_FAILURE.get());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());
        service = new FhirServerService(registry);
        definition = ServerDefinition.named("Canned", baseUrl).build();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("The dialog lists references, marks missing ones, filters problems and locates the element")
    void localReferencesAreShownAndMissingOnesMarked() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "patient.json");
        ReferenceIntegrityChecker.Report report =
                fhirService.checkReferences(loaded.getResource(), null);
        List<String> located = Collections.synchronizedList(new ArrayList<>());
        ReferenceIntegrityDialog dialog = showDialog(report, null, located::add,
                entry -> fhirService.openTarget(loaded.getResource(), entry), null, List.of());
        try {
            runOnFxThread(() -> {
                assertEquals(4, dialog.table().getItems().size());
                assertTrue(dialog.summaryLabel().getText().contains("1 contained"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.summaryLabel().getText().contains("2 missing"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.summaryLabel().getText().contains("1 another server"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.statusLabel().getText().contains("not in the loaded data"),
                        dialog.statusLabel().getText());
                assertTrue(dialog.summaryLabel().getText().contains("1 row can be opened"),
                        dialog.summaryLabel().getText());
                assertEquals("Open", hint(dialog, "#org1"));
                assertEquals("Not loaded", hint(dialog, "Practitioner/missing"));
                assertEquals("Another server",
                        hint(dialog, "http://other.example.org/fhir/Practitioner/p3"));
                assertTrue(dialog.checkServerButton().isDisabled(),
                        "no server means nothing to check on a server");
                assertEquals(Status.MISSING, dialog.table().getItems().get(1).status());
                assertEquals("Patient.generalPractitioner[1]",
                        dialog.table().getItems().get(1).path());

                dialog.problemsOnly().fire();
                assertEquals(3, dialog.table().getItems().size(),
                        "the filter keeps missing and external references only");
                assertTrue(dialog.table().getItems().stream()
                        .allMatch(Entry::isProblem));
                dialog.problemsOnly().fire();
                assertEquals(4, dialog.table().getItems().size());

                dialog.table().getSelectionModel().select(1);
            });
            assertEquals(List.of("Patient.generalPractitioner[1]"), located,
                    "selecting a row asks the window to select the element in the tree");
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("The scope toggle is hidden when no Bundle entry is open")
    void scopeToggleIsHiddenWithoutABundleEntry() throws Exception {
        LoadedResource loaded = fhirService.openText(SCOPE_BUNDLE, "bundle.json");
        ReferenceIntegrityChecker.Report report =
                fhirService.checkReferences(loaded.getResource(), null);
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), null, List.of());
        try {
            runOnFxThread(() -> {
                assertFalse(dialog.scopeToggle().isVisible(),
                        "the toggle must not show when the whole Bundle or a single resource is checked");
                assertFalse(dialog.scopeToggle().isManaged());
                assertTrue(dialog.table().getItems().stream()
                        .allMatch(row -> row.path().startsWith("Bundle.")));
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("The scope toggle switches between the displayed entry and the whole Bundle")
    void scopeToggleSwitchesBetweenEntryAndWholeBundle() throws Exception {
        LoadedResource loaded = fhirService.openText(SCOPE_BUNDLE, "bundle.json");
        IBaseResource bundle = loaded.getResource();
        IBaseResource observation = fhirService.bundleEntries(bundle).stream()
                .map(BundleEntryInfo::resource)
                .filter(resource -> "Observation".equals(resource.fhirType()))
                .findFirst().orElseThrow();
        ReferenceIntegrityChecker.Report entryReport =
                fhirService.checkReferences(bundle, observation, null);
        ReferenceIntegrityChecker.Report bundleReport =
                fhirService.checkReferences(bundle, bundle, null);
        List<String> located = Collections.synchronizedList(new ArrayList<>());
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions entryActions = new ReferenceOpenActions(fhirService, observation,
                document, (srv, type, id) -> { throw new AssertionError("no server read"); },
                null, s -> { });
        ReferenceOpenActions bundleActions = new ReferenceOpenActions(fhirService, bundle,
                document, (srv, type, id) -> { throw new AssertionError("no server read"); },
                null, s -> { });
        ReferenceIntegrityDialog.BundleScope bundleScope =
                new ReferenceIntegrityDialog.BundleScope(bundleReport, located::add,
                        entry -> fhirService.openTarget(bundle, entry), bundleActions);
        ReferenceIntegrityDialog dialog = showDialog(entryReport, null, located::add,
                entry -> fhirService.openTarget(bundle, observation, entry), entryActions,
                List.of(), bundleScope);
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.scopeToggle().isVisible());
                assertFalse(dialog.scopeToggle().isSelected());
                assertEquals("References in the open resource", dialog.getHeaderText());
                assertEquals("References from this resource", dialog.fromLabel().getText());
                assertEquals(1, dialog.table().getItems().size());
                assertEquals("Observation.subject", dialog.table().getItems().get(0).path());
                assertEquals("Open", hint(dialog, "Patient/p1"));

                dialog.table().getSelectionModel().select(0);
            });
            assertEquals(List.of("Observation.subject"), located,
                    "row selection locates the entry path in the displayed resource");

            runOnFxThread(() -> {
                dialog.scopeToggle().fire();
                assertTrue(dialog.scopeToggle().isSelected());
                assertEquals("References in the whole Bundle", dialog.getHeaderText());
                assertEquals("References from the whole Bundle", dialog.fromLabel().getText());
                assertEquals(2, dialog.table().getItems().size());
                assertEquals(List.of("Bundle.entry[0].resource.generalPractitioner[0]",
                                "Bundle.entry[1].resource.subject"),
                        dialog.table().getItems().stream().map(Entry::path).toList());
                assertTrue(dialog.summaryLabel().getText().contains("2 references"),
                        dialog.summaryLabel().getText());
                assertEquals("Open", hint(dialog, "Patient/p1"));
                assertEquals("Not loaded", hint(dialog, "Practitioner/missing"));

                dialog.table().getSelectionModel().select(row(dialog, "Practitioner/missing"));
                assertTrue(dialog.openButton().isDisabled(),
                        "a missing target cannot open");
            });
            assertEquals(List.of("Observation.subject",
                            "Bundle.entry[0].resource.generalPractitioner[0]"), located,
                    "in the whole-Bundle scope the row reports its Bundle path");

            runOnFxThread(() -> {
                dialog.scopeToggle().fire();
                assertFalse(dialog.scopeToggle().isSelected());
                assertEquals("References in the open resource", dialog.getHeaderText());
                assertEquals(1, dialog.table().getItems().size());
                assertEquals("Observation.subject", dialog.table().getItems().get(0).path());

                dialog.scopeToggle().fire();
                dialog.table().getSelectionModel().select(row(dialog, "Patient/p1"));
                assertFalse(dialog.openButton().isDisabled());
                dialog.openButton().fire();
            });
            assertEquals(1, document.shownEntries.size(),
                    "Open in the whole-Bundle scope uses the whole-Bundle target lookup");
            assertEquals("Patient/p1", document.shownEntries.get(0).displayName());
            assertFalse(showing(dialog), "a successful open closes the dialog");
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("Missing references are checked on the server: found ones and missing ones are told apart")
    void missingReferencesAreCheckedOnServer() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report =
                fhirService.checkReferences(loaded.getResource(), baseUrl);
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), null, List.of());
        try {
            awaitFx(() -> dialog.statusLabel().getText().startsWith("Checked 2 references"));
            runOnFxThread(() -> {
                List<Entry> rows = new ArrayList<>(dialog.table().getItems());
                Entry found = rows.stream()
                        .filter(entry -> entry.target().equals("Practitioner/found"))
                        .findFirst().orElseThrow();
                Entry missing = rows.stream()
                        .filter(entry -> entry.target().equals("Practitioner/missing"))
                        .findFirst().orElseThrow();
                assertEquals(Status.FOUND_ON_SERVER, found.status());
                assertEquals(Status.MISSING, missing.status());
                assertTrue(missing.detail().contains("Neither the loaded data nor the server"),
                        missing.detail());
                assertTrue(dialog.summaryLabel().getText().contains("1 on server"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.summaryLabel().getText().contains("1 missing"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.statusLabel().getText().contains("1 found, 1 missing"),
                        dialog.statusLabel().getText());
                assertFalse(dialog.checkServerButton().isDisabled(),
                        "the still missing reference can be checked again");
                assertEquals("Open", hint(dialog, "Practitioner/found"));
                assertEquals("Not loaded", hint(dialog, "Practitioner/missing"));
                assertEquals("Another server",
                        hint(dialog, "http://other.example.org/fhir/Practitioner/p3"));
            });
            assertTrue(requestedPaths.contains("/fhir/Practitioner/found"),
                    "paths: " + requestedPaths);
            assertTrue(requestedPaths.contains("/fhir/Practitioner/missing"),
                    "paths: " + requestedPaths);
            assertTrue(requestedPaths.stream().noneMatch(path -> path.contains("other.example.org")),
                    "another server must not be contacted");
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("Each status shows the right Open hint and the summary counts the openable rows")
    void openHintsCoverEachStatusAndSummaryCount() throws Exception {
        LoadedResource loaded = fhirService.openText(STATUS_BUNDLE, "bundle.json");
        List<Entry> rows = List.of(
                new Entry("Patient.managingOrganization", "#org1", Status.CONTAINED,
                        "Contained resource #org1 is in this resource.", null, null),
                new Entry("Patient.link[0].other", "Observation/o1", Status.RESOLVED,
                        "Found in the loaded data.", "Observation", "o1"),
                new Entry("Patient.generalPractitioner[0]", "Practitioner/found",
                        Status.FOUND_ON_SERVER, "The server has Practitioner/found.",
                        "Practitioner", "found"),
                new Entry("Patient.generalPractitioner[1]", "Practitioner/missing",
                        Status.MISSING, "Not in the loaded data.", "Practitioner", "missing"),
                new Entry("Patient.generalPractitioner[2]",
                        "http://other.example.org/fhir/Practitioner/p3", Status.EXTERNAL,
                        "Points to another server, so it was not checked.", null, null),
                new Entry("Patient.generalPractitioner[3]", "Practitioner/err",
                        Status.UNCHECKED, "Could not check on the server.", "Practitioner", "err"));
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(rows);
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), null, List.of());
        try {
            runOnFxThread(() -> {
                assertEquals("Open", hint(dialog, "#org1"));
                assertEquals("Open", hint(dialog, "Observation/o1"));
                assertEquals("Open", hint(dialog, "Practitioner/found"));
                assertEquals("Not loaded", hint(dialog, "Practitioner/missing"));
                assertEquals("Another server",
                        hint(dialog, "http://other.example.org/fhir/Practitioner/p3"));
                assertEquals("Not checked", hint(dialog, "Practitioner/err"));
                assertTrue(dialog.summaryLabel().getText().contains("6 references"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.summaryLabel().getText().contains("3 rows can be opened"),
                        dialog.summaryLabel().getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("The Open hint changes from Not loaded to Open after the server check finds the target")
    void openHintUpdatesAfterServerCheck() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report =
                fhirService.checkReferences(loaded.getResource(), baseUrl);
        holdPath = "/Practitioner/found";
        holdGate = new CountDownLatch(1);
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), null, List.of());
        try {
            awaitFx(() -> dialog.statusLabel().getText().startsWith("Checking 2 references"));
            runOnFxThread(() -> assertEquals("Not loaded", hint(dialog, "Practitioner/found")));
            holdGate.countDown();
            awaitFx(() -> dialog.statusLabel().getText().startsWith("Checked 2 references"));
            runOnFxThread(() -> {
                assertEquals("Open", hint(dialog, "Practitioner/found"));
                assertEquals("Not loaded", hint(dialog, "Practitioner/missing"));
            });
        } finally {
            holdGate.countDown();
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("Bundle and contained targets open by button, Enter and double-click; a missing target changes nothing")
    void bundleAndContainedTargetsOpenAndMissingLeavesStateUnchanged() throws Exception {
        LoadedResource loaded = fhirService.openText(EXPLORER_BUNDLE, "bundle.json");
        ReferenceIntegrityChecker.Report report =
                fhirService.checkReferences(loaded.getResource(), null);
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                null, statuses::add);
        java.util.function.Function<Entry, OpenTarget> openTargets =
                entry -> fhirService.openTarget(loaded.getResource(), entry);

        // A resolved Bundle entry opens through the Open button.
        final ReferenceIntegrityDialog buttonDialog =
                showDialog(report, null, path -> { }, openTargets, actions, List.of());
        try {
            runOnFxThread(() -> {
                assertTrue(buttonDialog.openButton().isDisabled(),
                        "no selected row means Open is not available");
                buttonDialog.table().getSelectionModel()
                        .select(row(buttonDialog, "Observation/o1"));
                assertFalse(buttonDialog.openButton().isDisabled(),
                        "a row that can open enables Open");
                buttonDialog.openButton().fire();
            });
            assertEquals(List.of("Observation/o1"), names(document.shownEntries));
            assertEquals("Opened Observation/o1 from the loaded Bundle.", last(statuses));
            assertFalse(showing(buttonDialog), "the dialog closes after a successful open");
        } finally {
            closeIfShowing(buttonDialog);
        }

        // A contained reference selects its node through the Enter key.
        final ReferenceIntegrityDialog enterDialog =
                showDialog(report, null, path -> { }, openTargets, actions, List.of());
        try {
            runOnFxThread(() -> {
                enterDialog.table().getSelectionModel().select(row(enterDialog, "#org1"));
                Event.fireEvent(enterDialog.table(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "",
                        KeyCode.ENTER, false, false, false, false));
            });
            assertEquals(List.of("Bundle.entry[0].resource.contained[0]"), document.selectedPaths);
            assertEquals("Opened contained resource #org1 in the resource tree.", last(statuses));
            assertFalse(showing(enterDialog),
                    "the dialog closes after selecting the contained node");
        } finally {
            closeIfShowing(enterDialog);
        }

        // A resolved Bundle entry also opens on a double-click.
        final ReferenceIntegrityDialog doubleDialog =
                showDialog(report, null, path -> { }, openTargets, actions, List.of());
        try {
            doubleClick(doubleDialog, "Observation/o1");
            assertEquals(List.of("Observation/o1", "Observation/o1"), names(document.shownEntries));
            assertFalse(showing(doubleDialog),
                    "the dialog closes after a successful double-click open");
        } finally {
            closeIfShowing(doubleDialog);
        }

        // A missing target keeps the open resource, the rows and the dialog.
        final ReferenceIntegrityDialog missingDialog =
                showDialog(report, null, path -> { }, openTargets, actions, List.of());
        try {
            int shownBefore = document.shownEntries.size();
            int selectedBefore = document.selectedPaths.size();
            runOnFxThread(() -> {
                missingDialog.table().getSelectionModel()
                        .select(row(missingDialog, "Practitioner/missing"));
                assertTrue(missingDialog.openButton().isDisabled(),
                        "a missing target offers no Open action");
                Event.fireEvent(missingDialog.table(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "",
                        KeyCode.ENTER, false, false, false, false));
            });
            assertTrue(showing(missingDialog), "a missing target must not close the dialog");
            assertEquals(shownBefore, document.shownEntries.size());
            assertEquals(selectedBefore, document.selectedPaths.size());
            runOnFxThread(() -> {
                assertEquals(Status.MISSING,
                        row(missingDialog, "Practitioner/missing").status(),
                        "a missing target leaves the row and the loaded resource unchanged");
                assertTrue(missingDialog.statusLabel().getText()
                        .contains("Cannot open Practitioner/missing"),
                        missingDialog.statusLabel().getText());
                assertTrue(missingDialog.statusLabel().getText()
                        .contains("not in the loaded data"),
                        missingDialog.statusLabel().getText());
            });
        } finally {
            closeIfShowing(missingDialog);
        }
    }

    @Test
    @DisplayName("Inbound references are listed, clicking one opens its resource, and the server note is clear")
    void inboundReferencesAreListedAndOpenTheSourceResource() throws Exception {
        String bundle = """
                {
                  "resourceType": "Bundle",
                  "type": "collection",
                  "entry": [
                    { "resource": { "resourceType": "Patient", "id": "p1",
                      "link": [ { "other": { "reference": "Observation/o1" } } ] } },
                    { "resource": { "resourceType": "Observation", "id": "o1",
                      "status": "final", "code": { "text": "Weight" },
                      "subject": { "reference": "Patient/p1" } } }
                  ]
                }
                """;
        LoadedResource loaded = fhirService.openText(bundle, "bundle.json");
        IBaseResource observation = fhirService.findBundleEntry(loaded.getResource(),
                "Observation", "o1", null).resource();
        List<Inbound> inbound = fhirService.inboundReferences(loaded.getResource(),
                observation, null);
        assertEquals(1, inbound.size(), "Patient/p1 points to Observation/o1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of());
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                null, statuses::add);

        ReferenceIntegrityDialog withoutServer = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), actions, inbound);
        try {
            runOnFxThread(() -> {
                assertEquals(1, withoutServer.inboundTable().getItems().size());
                assertFalse(withoutServer.inboundNote().isVisible(),
                        "no server means no server note");
                withoutServer.inboundTable().getSelectionModel().select(0);
            });
            assertEquals(List.of("Patient/p1"), names(document.shownEntries),
                    "clicking the inbound row opens the resource that holds the reference");
            assertEquals(List.of("Patient.link[0].other"),
                    document.selectedPaths,
                    "the reference element is selected in the opened resource");
            assertTrue(last(statuses).startsWith("Opened Patient/p1 and selected "),
                    last(statuses));
            assertFalse(showing(withoutServer), "the dialog closes after the inbound open");
        } finally {
            closeIfShowing(withoutServer);
        }

        ReferenceIntegrityDialog withServer = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), null, List.of());
        try {
            runOnFxThread(() -> {
                assertEquals(0, withServer.inboundTable().getItems().size());
                assertTrue(withServer.inboundNote().isVisible());
                assertEquals("References to this resource from the server were not checked.",
                        withServer.inboundNote().getText(),
                        "a server inbound lookup that was not done must say so");
            });
        } finally {
            closeIfShowing(withServer);
        }
    }

    @Test
    @DisplayName("An external reference opens on the matching configured server with its origin")
    void externalReferenceOpensOnMatchingServer() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String target = baseUrl + "/Practitioner/found";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        List<String> readServers = Collections.synchronizedList(new ArrayList<>());
        String practitioner = "{ \"resourceType\": \"Practitioner\", \"id\": \"found\","
                + " \"meta\": { \"versionId\": \"3\" } }";
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    readServers.add(srv.name());
                    return fhirService.openText(practitioner, "practitioner.json").getResource();
                }, null, statuses::add);
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(), entry,
                        List.of(baseUrl)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition));
        try {
            runOnFxThread(() -> {
                assertEquals("Open", hint(dialog, target),
                        "the row opens when a configured server matches its URL");
                dialog.table().getSelectionModel().select(row(dialog, target));
                assertFalse(dialog.openButton().isDisabled());
                dialog.openButton().fire();
            });
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(List.of("Canned"), readServers,
                    "the read must go to the server that matches the reference");
            assertEquals(List.of("opening Practitioner/found from Canned"), document.askedActions,
                    "unsaved edits are asked about before the read");
            assertEquals(ServerOrigin.of(definition.pluginId(), baseUrl, "Practitioner", "found", "3"),
                    document.shownOrigins.get(0),
                    "the shown target carries the origin of its own server");
            assertEquals("Practitioner/found", document.shownResources.get(0).getDisplayName());
            assertEquals("Opened Practitioner/found from Canned.", last(statuses));
            awaitFx(() -> !isShowing(dialog));
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("An external reference with no matching configured server cannot open")
    void externalReferenceWithoutMatchingServerCannotOpen() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String target = "http://unknown.example.org/fhir/Practitioner/p9";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    reads.incrementAndGet();
                    return fhirService.openText(PRACTITIONER, "practitioner.json").getResource();
                }, null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(), entry,
                        List.of(baseUrl)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition));
        try {
            runOnFxThread(() -> {
                assertEquals("Another server", hint(dialog, target));
                dialog.table().getSelectionModel().select(row(dialog, target));
                assertTrue(dialog.openButton().isDisabled(),
                        "no configured server matches the target URL");
                dialog.openButton().fire();
                assertEquals(0, reads.get());
                assertTrue(document.shownResources.isEmpty());
                assertTrue(dialog.isShowing());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("An external reference asks before unsaved edits are lost and stops when cancelled")
    void externalReferenceCancelledDirtyCheckStartsNoRead() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String target = baseUrl + "/Practitioner/found";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        document.confirmAnswer = false;
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    reads.incrementAndGet();
                    return fhirService.openText(PRACTITIONER, "practitioner.json").getResource();
                }, null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(), entry,
                        List.of(baseUrl)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition));
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, target));
                dialog.openButton().fire();
                assertEquals(0, reads.get(), "a cancelled prompt must not start the read");
                assertTrue(document.shownResources.isEmpty(),
                        "a cancelled prompt keeps the current resource");
                assertTrue(dialog.isShowing());
                assertFalse(dialog.statusLabel().getText().startsWith("Opening"),
                        dialog.statusLabel().getText());
            });
            assertEquals(List.of("opening Practitioner/found from Canned"),
                    document.askedActions,
                    "the prompt names the matching server and runs before the read");
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A picked server opens an unmatched external target with its origin")
    void pickedServerOpensUnmatchedExternalTarget() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String target = "http://other.example.org/fhir/Practitioner/p3";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        List<String> reads = Collections.synchronizedList(new ArrayList<>());
        String practitioner = "{ \"resourceType\": \"Practitioner\", \"id\": \"p3\","
                + " \"meta\": { \"versionId\": \"3\" } }";
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    reads.add(srv.name() + " " + type + "/" + id);
                    return fhirService.openText(practitioner, "practitioner.json").getResource();
                }, null, statuses::add);
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(), entry,
                        List.of(baseUrl)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition));
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, target));
                assertEquals("Another server", hint(dialog, target),
                        "automatic matching keeps the row closed when no base matches");
                assertTrue(dialog.openButton().isDisabled());

                dialog.serverChoice().getSelectionModel().select(1);
                assertEquals("Open", hint(dialog, target),
                        "picking a configured server makes the unmatched row openable");
                assertTrue(dialog.summaryLabel().getText().contains("1 row can be opened"),
                        dialog.summaryLabel().getText());
                assertFalse(dialog.openButton().isDisabled());

                dialog.serverChoice().getSelectionModel().select(0);
                assertEquals("Another server", hint(dialog, target),
                        "automatic matching turns the row closed again");
                assertTrue(dialog.summaryLabel().getText().contains("0 rows can be opened"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.openButton().isDisabled());

                dialog.serverChoice().getSelectionModel().select(1);
                dialog.openButton().fire();
            });
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(List.of("Canned Practitioner/p3"), reads,
                    "the read goes to the picked server with the type and id from the URL");
            assertEquals(List.of("opening Practitioner/p3 from Canned"),
                    document.askedActions,
                    "unsaved edits are asked about before the read");
            assertEquals(ServerOrigin.of(definition.pluginId(), baseUrl, "Practitioner", "p3", "3"),
                    document.shownOrigins.get(0),
                    "the shown target carries the origin of the picked server");
            assertEquals("Practitioner/p3", document.shownResources.get(0).getDisplayName());
            assertEquals("Opened Practitioner/p3 from Canned.", last(statuses));
            awaitFx(() -> !isShowing(dialog));
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A picked server checks an unmatched external row, then opens it from that server")
    void pickedServerChecksAndOpensUnmatchedExternalRow() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String target = "http://other.example.org/fhir/Practitioner/found";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> service.read(srv, type, id), null, statuses::add);
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(), entry,
                        List.of(baseUrl)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition));
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, target));
                assertTrue(dialog.checkServerButton().isDisabled(),
                        "automatic matching cannot check an unmatched external row");
                dialog.serverChoice().getSelectionModel().select(1);
                assertFalse(dialog.checkServerButton().isDisabled(),
                        "picking a server allows the external row to be checked on it");
                dialog.checkServerButton().fire();
            });
            awaitFx(() -> row(dialog, target).status() == Status.FOUND_ON_SERVER);
            runOnFxThread(() -> {
                assertTrue(row(dialog, target).detail().contains(
                                "The server has Practitioner/found."),
                        row(dialog, target).detail());
                assertTrue(dialog.statusLabel().getText().contains(
                                "Checked 1 reference on Canned: 1 found, 0 missing."),
                        dialog.statusLabel().getText());
                assertEquals("Open", hint(dialog, target));
                assertFalse(dialog.openButton().isDisabled());
                dialog.openButton().fire();
            });
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(baseUrl, document.shownOrigins.get(0).baseUrl(),
                    "the open reads from the server the row was checked on");
            assertEquals("Practitioner/found", document.shownResources.get(0).getDisplayName());
            assertEquals("Opened Practitioner/found from Canned.", last(statuses));
            awaitFx(() -> !isShowing(dialog));
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A picked server check reports an unmatched external target that is missing")
    void pickedServerCheckReportsMissingExternalTarget() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String target = "http://other.example.org/fhir/Practitioner/p3";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> service.read(srv, type, id), null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(), entry,
                        List.of(baseUrl)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition));
        try {
            runOnFxThread(() -> {
                dialog.serverChoice().getSelectionModel().select(1);
                dialog.table().getSelectionModel().select(row(dialog, target));
                dialog.checkServerButton().fire();
            });
            awaitFx(() -> row(dialog, target).status() == Status.MISSING);
            runOnFxThread(() -> {
                assertTrue(row(dialog, target).detail().contains(
                                "Neither the loaded data nor the server has Practitioner/p3."),
                        row(dialog, target).detail());
                assertTrue(dialog.statusLabel().getText().contains(
                                "Checked 1 reference on Canned: 0 found, 1 missing."),
                        dialog.statusLabel().getText());
                assertEquals("Not loaded", hint(dialog, target));
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    private String otherBaseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/other";
    }

    @Test
    @DisplayName("An external row that matches its own configured server is checked there when the dialog opens")
    void matchedExternalRowIsCheckedOnItsOwnServerWhenDialogOpens() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String otherBase = otherBaseUrl();
        FhirServerConfiguration other = ServerDefinition.named("Other", otherBase).build();
        String target = otherBase + "/Practitioner/found";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(externalEntry(target)));
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        String practitioner = "{ \"resourceType\": \"Practitioner\", \"id\": \"found\" }";
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> fhirService.openText(practitioner, "practitioner.json")
                        .getResource(),
                null, statuses::add);
        ReferenceIntegrityDialog dialog = showDialog(report, null, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(),
                        entry, List.of(baseUrl, otherBase)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition, other));
        try {
            awaitFx(() -> dialog.statusLabel().getText().startsWith("Checked 1 reference on Other"));
            runOnFxThread(() -> {
                Entry row = row(dialog, target);
                assertEquals(Status.FOUND_ON_SERVER, row.status(),
                        "the external row is checked on the configured server its URL matches");
                assertTrue(row.detail().contains("The server has Practitioner/found."),
                        row.detail());
                assertEquals("Open", hint(dialog, target));
                assertTrue(dialog.summaryLabel().getText().contains("1 on server"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.checkServerButton().isDisabled(),
                        "a row found on its server needs no further check");
                assertTrue(requestedPaths.contains("/other/Practitioner/found"),
                        "paths: " + requestedPaths);
                assertFalse(requestedPaths.contains("/fhir/Practitioner/found"),
                        "the open resource has no server, so no read uses its base URL");

                dialog.table().getSelectionModel().select(row(dialog, target));
                dialog.openButton().fire();
            });
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(ServerOrigin.of(other.pluginId(), otherBase, "Practitioner", "found",
                    null), document.shownOrigins.get(0),
                    "the target opens with the origin of the server it was checked on");
            assertEquals("Opened Practitioner/found from Other.", last(statuses));
            awaitFx(() -> !isShowing(dialog));
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("Check on server reads each row on its own server: matched external rows and the rest")
    void checkOnServerUsesEachRowsOwnServer() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        String otherBase = otherBaseUrl();
        FhirServerConfiguration other = ServerDefinition.named("Other", otherBase).build();
        String target = otherBase + "/Practitioner/p3";
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of(
                new Entry("Patient.generalPractitioner[1]", "Practitioner/missing",
                        Status.MISSING, "Not in the loaded data.", "Practitioner", "missing"),
                externalEntry(target)));
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> { throw new AssertionError("no open read expected"); },
                null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), loaded.getResource(),
                        entry, List.of(baseUrl, otherBase)),
                actions, List.of(), null, List.<FhirServerConfiguration>of(definition, other));
        try {
            awaitFx(() -> dialog.statusLabel().getText().startsWith(
                    "Checked 2 references on Canned, Other"));
            runOnFxThread(() -> {
                Entry externalRow = row(dialog, target);
                assertEquals(Status.MISSING, externalRow.status());
                assertTrue(externalRow.detail().contains(
                                "Neither the loaded data nor the server has Practitioner/p3."),
                        externalRow.detail());
                assertTrue(dialog.statusLabel().getText().contains("0 found, 2 missing"),
                        dialog.statusLabel().getText());
                assertTrue(requestedPaths.contains("/fhir/Practitioner/missing"),
                        "a missing relative row is checked on the open resource's server");
                assertTrue(requestedPaths.contains("/other/Practitioner/p3"),
                        "a matched external row is checked on its own configured server");
                assertFalse(requestedPaths.contains("/fhir/Practitioner/p3"),
                        "the matched external row must not be checked on the open resource's server");
                assertFalse(requestedPaths.contains("/other/Practitioner/missing"),
                        "the relative row must not be checked on another server");
                assertFalse(dialog.checkServerButton().isDisabled(),
                        "both missing rows can be checked again");
                dialog.checkServerButton().fire();
            });
            awaitFx(() -> Collections.frequency(requestedPaths, "/other/Practitioner/p3") == 2
                    && Collections.frequency(requestedPaths, "/fhir/Practitioner/missing") == 2);
            runOnFxThread(() -> {
                assertEquals(2, Collections.frequency(requestedPaths,
                        "/other/Practitioner/p3"), "the external row keeps its own server");
                assertEquals(2, Collections.frequency(requestedPaths,
                        "/fhir/Practitioner/missing"), "the relative row keeps the check server");
                long reads = requestedPaths.stream()
                        .filter(path -> !path.endsWith("/metadata")).count();
                assertEquals(4, reads, "paths: " + requestedPaths);
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A server target opens with its server origin and closes the dialog")
    void serverTargetOpensWithOrigin() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(serverEntry()));
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        String practitioner = "{ \"resourceType\": \"Practitioner\", \"id\": \"found\","
                + " \"meta\": { \"versionId\": \"3\" } }";
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    reads.incrementAndGet();
                    return fhirService.openText(practitioner, "practitioner.json").getResource();
                }, null, statuses::add);
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), actions, List.of());
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, "Practitioner/found"));
                dialog.openButton().fire();
                assertTrue(dialog.openButton().isDisabled(),
                        "Open is off while the server read runs");
            });
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(ServerOrigin.of(definition.pluginId(), baseUrl, "Practitioner", "found", "3"),
                    document.shownOrigins.get(0),
                    "Save and Reload must still act on the server the target came from");
            assertEquals("Practitioner/found", document.shownResources.get(0).getDisplayName());
            assertEquals("Opened Practitioner/found from Canned.", last(statuses));
            awaitFx(() -> !isShowing(dialog));
            assertEquals(1, reads.get(), "one open request makes one server read");
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A server target that is gone marks its row missing and says so")
    void serverTargetNotFoundMarksTheRowMissing() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(serverEntry()));
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    throw new ServerOperationException(ServerOperationException.Kind.NOT_FOUND,
                            "The server has no such resource.", 404);
                }, null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), actions, List.of());
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, "Practitioner/found"));
                dialog.openButton().fire();
            });
            awaitFx(() -> dialog.statusLabel().getText().contains("does not have it"));
            runOnFxThread(() -> {
                Entry updated = row(dialog, "Practitioner/found");
                assertEquals(Status.MISSING, updated.status());
                assertTrue(updated.detail().contains(
                        "Neither the loaded data nor the server has Practitioner/found."),
                        updated.detail());
                assertEquals("Not loaded", hint(dialog, "Practitioner/found"));
                assertTrue(dialog.summaryLabel().getText().contains("0 rows can be opened"),
                        dialog.summaryLabel().getText());
                assertTrue(dialog.isShowing(), "a failed open keeps the dialog and its list");
                assertTrue(document.shownResources.isEmpty(),
                        "the open resource must not change when the target is gone");
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A server read failure keeps the row and shows the readable error")
    void serverTargetFailureShowsTheError() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(serverEntry()));
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    throw new ServerOperationException(ServerOperationException.Kind.SERVER_ERROR,
                            "The server refused.", 500);
                }, null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), actions, List.of());
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, "Practitioner/found"));
                dialog.openButton().fire();
            });
            awaitFx(() -> dialog.statusLabel().getText().contains("The server refused."));
            runOnFxThread(() -> {
                assertEquals(Status.FOUND_ON_SERVER, row(dialog, "Practitioner/found").status(),
                        "an error other than not-found keeps the row as it was");
                assertEquals("Open", hint(dialog, "Practitioner/found"));
                assertTrue(dialog.statusLabel().getText().contains("HTTP 500"),
                        dialog.statusLabel().getText());
                assertTrue(dialog.isShowing());
                assertTrue(document.shownResources.isEmpty());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A cancelled unsaved-changes prompt starts no server read and keeps the dialog")
    void cancelledDirtyCheckStartsNoServerRead() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(
                List.of(serverEntry()));
        FakeDocument document = new FakeDocument();
        document.confirmAnswer = false;
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    reads.incrementAndGet();
                    return fhirService.openText(PRACTITIONER, "practitioner.json").getResource();
                }, null, message -> { });
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> fhirService.openTarget(loaded.getResource(), entry), actions, List.of());
        try {
            runOnFxThread(() -> {
                dialog.table().getSelectionModel().select(row(dialog, "Practitioner/found"));
                dialog.openButton().fire();
                assertEquals(0, reads.get(), "a cancelled prompt must not start the read");
                assertTrue(document.shownResources.isEmpty(),
                        "a cancelled prompt keeps the current resource");
                assertTrue(dialog.isShowing());
                assertFalse(dialog.statusLabel().getText().startsWith("Opening"),
                        dialog.statusLabel().getText());
            });
            assertEquals(List.of("opening Practitioner/found from Canned"),
                    document.askedActions,
                    "the prompt must use the same unsaved-changes check as Open from Server");
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("Find on server is hidden without a server and runs only when the button is clicked")
    void serverInboundSearchRunsOnlyWhenAsked() throws Exception {
        LoadedResource loaded = fhirService.openText(SCOPE_BUNDLE, "bundle.json");
        IBaseResource patient = fhirService.findBundleEntry(loaded.getResource(), "Patient", "p1",
                null).resource();
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of());
        List<Inbound> loadedInbound = fhirService.inboundReferences(loaded.getResource(),
                patient, null);
        assertEquals(1, loadedInbound.size(), "the loaded Bundle has one reference to p1");
        AtomicInteger calls = new AtomicInteger();
        IBaseResource encounter = fhirService.openText("""
                { "resourceType": "Encounter", "id": "e1", "status": "finished",
                  "class": { "code": "AMB" },
                  "subject": { "reference": "Patient/p1" } }
                """, "encounter.json").getResource();
        ReferenceIntegrityDialog.InboundSearch search = () -> {
            calls.incrementAndGet();
            List<Inbound> rows = List.of(
                    new Inbound(patient, null, "Observation/o1", "Observation.subject",
                            "Patient/p1"),
                    new Inbound(encounter, null, "Encounter/e1", "Encounter.subject",
                            "Patient/p1"));
            return new ReferenceIntegrityDialog.InboundResult(rows,
                    "Found 1 reference to Patient/p1 on Canned (searched 2 resource types).");
        };

        ReferenceIntegrityDialog noServer = showDialog(report, null, path -> { },
                entry -> null, null, List.of(), null, List.of(), search);
        try {
            runOnFxThread(() -> {
                assertFalse(noServer.findInboundButton().isVisible(),
                        "no server means nothing to search");
                assertEquals(0, calls.get());
            });
        } finally {
            runOnFxThread(noServer::close);
        }

        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> null, null, loadedInbound, null, List.of(), search);
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.findInboundButton().isVisible());
                assertFalse(dialog.findInboundButton().isDisabled());
                assertEquals("References to this resource from the server were not checked.",
                        dialog.inboundNote().getText());
                assertEquals(0, calls.get(), "the search must not run when the dialog opens");
                assertEquals(1, dialog.inboundTable().getItems().size());
                dialog.findInboundButton().fire();
            });
            awaitFx(() -> dialog.inboundNote().getText().startsWith("Found 1 reference"));
            runOnFxThread(() -> {
                assertEquals(1, calls.get(), "one click runs one search");
                assertEquals(2, dialog.inboundTable().getItems().size(),
                        "the server row already listed from the loaded data is not added twice");
                assertEquals(List.of("Observation/o1", "Encounter/e1"),
                        dialog.inboundTable().getItems().stream()
                                .map(Inbound::sourceName).toList());
                assertFalse(dialog.findInboundButton().isDisabled(),
                        "the search can be run again");
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A capped search shows a button that runs the searches left")
    void moreInboundSearchesCanBeRunFromTheNote() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        IBaseResource patient = loaded.getResource();
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of());
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger resets = new AtomicInteger();
        ReferenceIntegrityDialog.InboundSearch search =
                new ReferenceIntegrityDialog.InboundSearch() {
                    @Override
                    public void reset() {
                        resets.incrementAndGet();
                    }

                    @Override
                    public ReferenceIntegrityDialog.InboundResult search() {
                        int call = calls.incrementAndGet();
                        if (call % 2 == 1) {
                            // A fresh search starts capped; the one after it runs the rest.
                            return new ReferenceIntegrityDialog.InboundResult(
                                    List.of(new Inbound(patient, null, "Observation/o1",
                                            "Observation.subject", "Patient/p1")),
                                    "Found 1 reference to Patient/p1 on Canned"
                                            + " (25 searches on 10 resource types)."
                                            + " 7 planned searches are left to run.",
                                    7);
                        }
                        return new ReferenceIntegrityDialog.InboundResult(
                                List.of(new Inbound(patient, null, "Encounter/e1",
                                        "Encounter.subject", "Patient/p1")),
                                "Found 2 references to Patient/p1 on Canned"
                                        + " (32 searches on 14 resource types).");
                    }
                };
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> null, null, List.of(), null, List.of(), search);
        try {
            runOnFxThread(() -> {
                assertFalse(dialog.moreInboundButton().isVisible(),
                        "no continuation button before a search runs");
                assertFalse(dialog.moreInboundButton().isManaged());
                dialog.findInboundButton().fire();
            });
            awaitFx(() -> dialog.inboundNote().getText().contains("7 planned searches are left"));
            runOnFxThread(() -> {
                assertEquals(1, calls.get());
                assertEquals(1, resets.get(), "a fresh click starts from the beginning");
                assertTrue(dialog.moreInboundButton().isVisible(),
                        "the button appears when searches are left");
                assertTrue(dialog.moreInboundButton().isManaged());
                assertEquals("Run 7 more searches", dialog.moreInboundButton().getText());
                assertFalse(dialog.moreInboundButton().isDisabled());
                assertEquals(1, dialog.inboundTable().getItems().size());
                dialog.moreInboundButton().fire();
            });
            awaitFx(() -> dialog.inboundNote().getText().startsWith("Found 2 references"));
            runOnFxThread(() -> {
                assertEquals(2, calls.get(), "the button runs the searches left");
                assertEquals(1, resets.get(), "continuing does not start from the beginning");
                assertFalse(dialog.moreInboundButton().isVisible(),
                        "the button hides when no searches are left");
                assertFalse(dialog.moreInboundButton().isManaged());
                assertEquals(List.of("Observation/o1", "Encounter/e1"),
                        dialog.inboundTable().getItems().stream()
                                .map(Inbound::sourceName).toList(),
                        "rows from both runs are shown");
                dialog.findInboundButton().fire();
            });
            awaitFx(() -> dialog.inboundNote().getText().contains("7 planned searches are left"));
            runOnFxThread(() -> {
                assertEquals(2, resets.get(), "Find on server starts again from the beginning");
                assertTrue(dialog.moreInboundButton().isVisible());
                assertEquals("Run 7 more searches", dialog.moreInboundButton().getText());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A server that cannot search gives a clear note and keeps the table empty")
    void serverInboundSearchCannotDoItShowsTheMessage() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of());
        String message = "Canned cannot search for references to Patient/p1: it does not"
                + " advertise search with a reference parameter to Patient.";
        ReferenceIntegrityDialog.InboundSearch search = () ->
                new ReferenceIntegrityDialog.InboundResult(List.of(), message);
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> null, null, List.of(), null, List.of(), search);
        try {
            runOnFxThread(() -> dialog.findInboundButton().fire());
            awaitFx(() -> dialog.inboundNote().getText().equals(message));
            runOnFxThread(() -> {
                assertTrue(dialog.inboundTable().getItems().isEmpty());
                assertFalse(dialog.findInboundButton().isDisabled());
                assertTrue(dialog.inboundTable().getPlaceholder() instanceof javafx.scene.control.Label
                        label && label.getText().contains("on the server"),
                        "the empty note now mentions the server search");
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("Clicking a server-found inbound row opens that resource from the server")
    void clickingAServerFoundInboundRowOpensItFromTheServer() throws Exception {
        LoadedResource loaded = fhirService.openText(PATIENT, "Patient/p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of());
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        List<String> reads = Collections.synchronizedList(new ArrayList<>());
        String observation = "{ \"resourceType\": \"Observation\", \"id\": \"o1\","
                + " \"status\": \"final\", \"code\": { \"text\": \"Weight\" },"
                + " \"subject\": { \"reference\": \"Patient/p1\" } }";
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document, (srv, type, id) -> {
                    reads.add(srv.name() + " " + type + "/" + id);
                    return fhirService.openText(observation, "observation.json").getResource();
                }, null, statuses::add);
        IBaseResource source = fhirService.openText(observation, "observation.json").getResource();
        ReferenceIntegrityDialog.InboundSearch search = () ->
                new ReferenceIntegrityDialog.InboundResult(
                        List.of(new Inbound(source, null, "Observation/o1",
                                "Observation.subject", "Patient/p1")),
                        "Found 1 reference to Patient/p1 on Canned (searched 1 resource type).");
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> null, actions, List.of(), null,
                List.<FhirServerConfiguration>of(definition), search);
        try {
            runOnFxThread(() -> dialog.findInboundButton().fire());
            awaitFx(() -> dialog.inboundTable().getItems().size() == 1);
            runOnFxThread(() -> dialog.inboundTable().getSelectionModel().select(0));
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(List.of("Canned Observation/o1"), reads,
                    "the row is read from the open resource's server");
            assertEquals(baseUrl, document.shownOrigins.get(0).baseUrl(),
                    "the opened resource keeps the server as its origin");
            assertEquals("Observation/o1", document.shownResources.get(0).getDisplayName());
            assertTrue(last(statuses).startsWith("Opened Observation/o1 from Canned."),
                    last(statuses));
            awaitFx(() -> !isShowing(dialog));
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("Switching scope while a server check runs writes results to the right scope")
    void switchingScopeDuringServerCheckKeepsBothScopesIntact() throws Exception {
        LoadedResource loaded = fhirService.openText(SCOPE_BUNDLE, "bundle.json");
        ReferenceIntegrityChecker.Report entryReport = new ReferenceIntegrityChecker.Report(List.of(
                new Entry("Patient.generalPractitioner[0]", "Practitioner/missing",
                        Status.MISSING, "Not in the loaded data.", "Practitioner", "missing")));
        ReferenceIntegrityChecker.Report bundleReport = new ReferenceIntegrityChecker.Report(List.of(
                new Entry("Bundle.entry[0].resource.generalPractitioner[0]",
                        "Practitioner/found", Status.MISSING, "Not in the loaded data.",
                        "Practitioner", "found")));
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions entryActions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> { throw new AssertionError("no open read expected"); },
                null, message -> { });
        ReferenceOpenActions bundleActions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), document,
                (srv, type, id) -> { throw new AssertionError("no open read expected"); },
                null, message -> { });
        ReferenceIntegrityDialog.BundleScope bundleScope = new ReferenceIntegrityDialog.BundleScope(
                bundleReport, path -> { }, entry -> null, bundleActions);
        holdPath = "/Practitioner/missing";
        holdGate = new CountDownLatch(1);
        ReferenceIntegrityDialog dialog = showDialog(entryReport, definition, path -> { },
                entry -> null, entryActions, List.of(), bundleScope, List.of(definition));
        try {
            awaitFx(() -> dialog.statusLabel().getText().startsWith("Checking 1 reference"));
            runOnFxThread(() -> {
                dialog.scopeToggle().fire();
                assertTrue(dialog.scopeToggle().isSelected());
                assertEquals("Bundle.entry[0].resource.generalPractitioner[0]",
                        dialog.table().getItems().get(0).path());
            });
            holdGate.countDown();
            awaitFx(() -> dialog.statusLabel().getText().startsWith("Checked 1 reference"));
            runOnFxThread(() -> {
                Entry bundleRow = dialog.table().getItems().get(0);
                assertEquals("Bundle.entry[0].resource.generalPractitioner[0]", bundleRow.path(),
                        "the check result must not overwrite the other scope's row");
                assertEquals(Status.MISSING, bundleRow.status());
                assertFalse(bundleRow.detail().contains("Practitioner/missing"),
                        "the Bundle row must not get the other scope's detail: "
                                + bundleRow.detail());

                dialog.scopeToggle().fire();
                assertFalse(dialog.scopeToggle().isSelected());
                Entry entryRow = dialog.table().getItems().get(0);
                assertEquals("Patient.generalPractitioner[0]", entryRow.path());
                assertEquals(Status.MISSING, entryRow.status());
                assertTrue(entryRow.detail().contains(
                                "Neither the loaded data nor the server has Practitioner/missing."),
                        "the check result belongs to the scope it was started in: "
                                + entryRow.detail());
            });
        } finally {
            holdGate.countDown();
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A fresh Find on server drops earlier server rows and keeps loaded rows")
    void freshInboundSearchReplacesEarlierServerRows() throws Exception {
        LoadedResource loaded = fhirService.openText(SCOPE_BUNDLE, "bundle.json");
        IBaseResource patient = fhirService.findBundleEntry(loaded.getResource(), "Patient", "p1",
                null).resource();
        List<Inbound> loadedInbound = fhirService.inboundReferences(loaded.getResource(),
                patient, null);
        assertEquals(1, loadedInbound.size(), "the loaded Bundle has one reference to p1");
        ReferenceIntegrityChecker.Report report = new ReferenceIntegrityChecker.Report(List.of());
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger resets = new AtomicInteger();
        IBaseResource observation = fhirService.openText("""
                { "resourceType": "Observation", "id": "o2", "status": "final",
                  "code": { "text": "Weight" },
                  "subject": { "reference": "Patient/p1" } }
                """, "observation.json").getResource();
        ReferenceIntegrityDialog.InboundSearch search =
                new ReferenceIntegrityDialog.InboundSearch() {
                    @Override
                    public void reset() {
                        resets.incrementAndGet();
                    }

                    @Override
                    public ReferenceIntegrityDialog.InboundResult search() {
                        if (calls.incrementAndGet() == 1) {
                            return new ReferenceIntegrityDialog.InboundResult(List.of(
                                    new Inbound(observation, null, "Observation/o2",
                                            "Observation.subject", "Patient/p1"),
                                    new Inbound(observation, null, "Encounter/e1",
                                            "Encounter.subject", "Patient/p1")),
                                    "Found 2 references to Patient/p1 on Canned.");
                        }
                        return new ReferenceIntegrityDialog.InboundResult(List.of(
                                new Inbound(observation, null, "Observation/o3",
                                        "Observation.subject", "Patient/p1")),
                                "Found 1 reference to Patient/p1 on Canned.");
                    }
                };
        ReferenceIntegrityDialog dialog = showDialog(report, definition, path -> { },
                entry -> null, null, loadedInbound, null, List.of(definition), search);
        try {
            runOnFxThread(() -> dialog.findInboundButton().fire());
            awaitFx(() -> dialog.inboundTable().getItems().size() == 3);
            runOnFxThread(() -> assertEquals(
                    List.of("Observation/o1", "Observation/o2", "Encounter/e1"),
                    dialog.inboundTable().getItems().stream().map(Inbound::sourceName).toList()));

            runOnFxThread(() -> dialog.findInboundButton().fire());
            awaitFx(() -> dialog.inboundNote().getText().startsWith("Found 1 reference"));
            runOnFxThread(() -> {
                assertEquals(2, resets.get(), "a fresh click starts from the beginning");
                assertEquals(List.of("Observation/o1", "Observation/o3"),
                        dialog.inboundTable().getItems().stream()
                                .map(Inbound::sourceName).toList(),
                        "rows from the earlier server search are replaced; loaded rows stay");
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    private static Entry serverEntry() {
        return new Entry("Patient.generalPractitioner[0]", "Practitioner/found",
                Status.FOUND_ON_SERVER, "The server has Practitioner/found.",
                "Practitioner", "found");
    }

    private static Entry externalEntry(String target) {
        return new Entry("Patient.generalPractitioner[0]", target, Status.EXTERNAL,
                "Points to another server, so it was not checked.", null, null);
    }

    private static boolean isShowing(ReferenceIntegrityDialog dialog) {
        return dialog.isShowing();
    }

    private static List<String> names(List<BundleEntryInfo> entries) {
        return entries.stream().map(BundleEntryInfo::displayName).toList();
    }

    private static String last(List<String> values) {
        return values.isEmpty() ? null : values.get(values.size() - 1);
    }

    private static Entry row(ReferenceIntegrityDialog dialog, String target) {
        return dialog.table().getItems().stream()
                .filter(entry -> entry.target().equals(target))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No row for " + target));
    }

    private static String hint(ReferenceIntegrityDialog dialog, String target) {
        return dialog.openColumn().getCellData(row(dialog, target));
    }

    private static boolean showing(ReferenceIntegrityDialog dialog) throws Exception {
        boolean[] answer = {false};
        runOnFxThread(() -> answer[0] = dialog.isShowing());
        return answer[0];
    }

    private static void closeIfShowing(ReferenceIntegrityDialog dialog) throws Exception {
        runOnFxThread(() -> {
            if (dialog.isShowing()) {
                dialog.close();
            }
        });
    }

    /** Fires a real primary double-click on the table row of one target. */
    private static void doubleClick(ReferenceIntegrityDialog dialog, String target)
            throws Exception {
        runOnFxThread(() -> {
            Entry entry = row(dialog, target);
            dialog.table().getSelectionModel().select(entry);
            dialog.getDialogPane().applyCss();
            dialog.getDialogPane().layout();
            dialog.table().applyCss();
            dialog.table().layout();
            Node rowNode = dialog.table().lookupAll(".table-row-cell").stream()
                    .filter(node -> node instanceof TableRow<?> tableRow
                            && tableRow.getItem() == entry)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No row node for " + target));
            Event.fireEvent(rowNode, new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5,
                    MouseButton.PRIMARY, 2, false, false, false, false, true, false, false,
                    true, false, false, null));
        });
    }

    private ReferenceIntegrityDialog showDialog(ReferenceIntegrityChecker.Report report,
            ServerDefinition serverDefinition, java.util.function.Consumer<String> locate,
            java.util.function.Function<Entry, OpenTarget> openTargets,
            ReferenceOpenActions openActions, List<Inbound> inbound) throws Exception {
        return showDialog(report, serverDefinition, locate, openTargets, openActions, inbound,
                null);
    }

    private ReferenceIntegrityDialog showDialog(ReferenceIntegrityChecker.Report report,
            ServerDefinition serverDefinition, java.util.function.Consumer<String> locate,
            java.util.function.Function<Entry, OpenTarget> openTargets,
            ReferenceOpenActions openActions, List<Inbound> inbound,
            ReferenceIntegrityDialog.BundleScope bundleScope) throws Exception {
        return showDialog(report, serverDefinition, locate, openTargets, openActions, inbound,
                bundleScope, List.of());
    }

    private ReferenceIntegrityDialog showDialog(ReferenceIntegrityChecker.Report report,
            ServerDefinition serverDefinition, java.util.function.Consumer<String> locate,
            java.util.function.Function<Entry, OpenTarget> openTargets,
            ReferenceOpenActions openActions, List<Inbound> inbound,
            ReferenceIntegrityDialog.BundleScope bundleScope,
            List<FhirServerConfiguration> servers) throws Exception {
        return showDialog(report, serverDefinition, locate, openTargets, openActions, inbound,
                bundleScope, servers, null);
    }

    private ReferenceIntegrityDialog showDialog(ReferenceIntegrityChecker.Report report,
            ServerDefinition serverDefinition, java.util.function.Consumer<String> locate,
            java.util.function.Function<Entry, OpenTarget> openTargets,
            ReferenceOpenActions openActions, List<Inbound> inbound,
            ReferenceIntegrityDialog.BundleScope bundleScope,
            List<FhirServerConfiguration> servers,
            ReferenceIntegrityDialog.InboundSearch inboundSearch) throws Exception {
        AtomicReference<ReferenceIntegrityDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            ReferenceIntegrityDialog dialog = new ReferenceIntegrityDialog(service, serverDefinition,
                    report, locate, openTargets, openActions, inbound, bundleScope, servers,
                    inboundSearch);
            holder.set(dialog);
            dialog.show();
        });
        return holder.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        requestedPaths.add(path);
        CountDownLatch gate = holdGate;
        if (gate != null && holdPath != null && path.endsWith(holdPath)) {
            try {
                gate.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        String body;
        int status = 200;
        if (path.endsWith("/metadata")) {
            body = CAPABILITIES;
        } else if (path.endsWith("/Practitioner/found")) {
            body = PRACTITIONER;
        } else {
            status = 404;
            body = "{ \"resourceType\": \"OperationOutcome\", \"issue\": [ {"
                    + " \"severity\": \"error\", \"code\": \"not-found\","
                    + " \"diagnostics\": \"not here\" } ] }";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/fhir+json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** Records what the document was asked to do instead of driving a real window. */
    private static final class FakeDocument implements ReferenceOpenActions.Document {

        private volatile boolean confirmAnswer = true;
        private final List<String> askedActions = Collections.synchronizedList(new ArrayList<>());
        private final List<BundleEntryInfo> shownEntries =
                Collections.synchronizedList(new ArrayList<>());
        private final List<String> selectedPaths =
                Collections.synchronizedList(new ArrayList<>());
        private final List<LoadedResource> shownResources =
                Collections.synchronizedList(new ArrayList<>());
        private final List<ServerOrigin> shownOrigins =
                Collections.synchronizedList(new ArrayList<>());

        @Override
        public boolean confirmDiscard(String action) {
            askedActions.add(action);
            return confirmAnswer;
        }

        @Override
        public boolean displayBundleEntry(BundleEntryInfo entry) {
            shownEntries.add(entry);
            return true;
        }

        @Override
        public boolean selectPath(String path) {
            selectedPaths.add(path);
            return true;
        }

        @Override
        public void show(LoadedResource resource, ServerOrigin origin) {
            shownResources.add(resource);
            shownOrigins.add(origin);
        }

        @Override
        public ReferenceTrail.Place place() {
            return null;
        }

        @Override
        public boolean restore(ReferenceTrail.Place place, String action) {
            return true;
        }
    }

    private static void awaitFx(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            boolean[] met = {false};
            runOnFxThread(() -> met[0] = condition.getAsBoolean());
            if (met[0]) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The JavaFX condition did not become true in time.");
    }

    private static void runOnFxThread(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable problem) {
                failure.set(problem);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "the JavaFX action did not finish");
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }
}
