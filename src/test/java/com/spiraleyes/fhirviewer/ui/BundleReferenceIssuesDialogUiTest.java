package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceBundleIssueFinder.Issue;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

import javafx.application.Platform;

/**
 * Drives the Bundle reference check dialog on a real JavaFX toolkit: issues are listed
 * with their entry, a missing row opens the entry that holds the reference, and an
 * external row opens its target from a matching configured server with the same prompt
 * and origin as the Reference Integrity dialog.
 */
class BundleReferenceIssuesDialogUiTest {

    private static final String BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1",
                  "generalPractitioner": [ { "reference": "Practitioner/missing" } ] } },
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" },
                  "subject": { "reference": "Patient/p1" },
                  "encounter": { "reference": "http://other.example.org/fhir/Encounter/e1" } } }
              ]
            }
            """;

    private static final String CLEAN_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1" } }
              ]
            }
            """;

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

    private final FhirService fhirService = new FhirService();
    private final FhirServerConfiguration otherServer =
            ServerDefinition.named("Other", "http://other.example.org/fhir").build();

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
    void setUp() {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "No display available for the JavaFX toolkit.");
        Assumptions.assumeTrue(TOOLKIT_FAILURE.get() == null,
                "The JavaFX toolkit did not start: " + TOOLKIT_FAILURE.get());
    }

    @Test
    @DisplayName("Bundle issues are listed with their entry and a missing row opens its entry")
    void issuesAreListedAndAMissingRowOpensItsEntry() throws Exception {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);
        FakeDocument document = new FakeDocument();
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = actions(loaded, document, (srv, type, id) -> {
            reads.incrementAndGet();
            return null;
        }, new ArrayList<>());
        BundleReferenceIssuesDialog dialog = showDialog(issues, actions, List.of(otherServer));
        try {
            runOnFxThread(() -> {
                assertEquals(2, dialog.table().getItems().size());
                assertEquals("Patient/p1", dialog.table().getItems().get(0).entryName());
                assertEquals("Patient.generalPractitioner[0]",
                        dialog.table().getItems().get(0).reference().path());
                assertEquals(Status.MISSING,
                        dialog.table().getItems().get(0).reference().status());
                assertEquals("Observation/o1", dialog.table().getItems().get(1).entryName());
                assertEquals("Observation.encounter",
                        dialog.table().getItems().get(1).reference().path());
                assertTrue(dialog.summaryLabel().getText().contains("2 references need attention"));
                assertTrue(dialog.summaryLabel().getText().contains("1 missing"));
                assertTrue(dialog.summaryLabel().getText().contains("1 another server"));

                dialog.table().getSelectionModel().select(0);
            });
            runOnFxThread(() -> {
                assertEquals(1, document.shownEntries.size(),
                        "a missing row opens the entry that holds the reference");
                assertEquals("Patient/p1", document.shownEntries.get(0).displayName());
                assertEquals(List.of("Patient.generalPractitioner[0]"), document.selectedPaths,
                        "the reference element is selected inside the entry tree");
                assertTrue(dialog.statusLabel().getText().contains("Patient/p1")
                                && dialog.statusLabel().getText().contains("Patient.generalPractitioner[0]"),
                        dialog.statusLabel().getText());
                assertEquals(2, dialog.table().getItems().size(),
                        "the dialog stays open so the other rows are still there");
                assertEquals(0, reads.get(), "opening a loaded entry must not read a server");
                assertTrue(dialog.isShowing());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("An external row opens its target on a matching configured server with its origin")
    void externalRowOpensOnMatchingServer() throws Exception {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);
        FakeDocument document = new FakeDocument();
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        List<String> readServers = Collections.synchronizedList(new ArrayList<>());
        String encounter = "{ \"resourceType\": \"Encounter\", \"id\": \"e1\","
                + " \"meta\": { \"versionId\": \"2\" }, \"status\": \"finished\" }";
        ReferenceOpenActions actions = actions(loaded, document, (srv, type, id) -> {
            readServers.add(srv.name());
            return fhirService.openText(encounter, "encounter.json").getResource();
        }, statuses);
        BundleReferenceIssuesDialog dialog = showDialog(issues, actions, List.of(otherServer));
        try {
            runOnFxThread(() -> dialog.table().getSelectionModel().select(1));
            awaitFx(() -> !document.shownOrigins.isEmpty());
            assertEquals(List.of("Other"), readServers,
                    "the read must go to the server that matches the reference");
            assertEquals("opening Encounter/e1 from Other",
                    document.askedActions.get(0),
                    "unsaved edits are asked about before the read, with the same wording");
            assertEquals(ServerOrigin.of(otherServer.pluginId(), otherServer.baseUrl(),
                    "Encounter", "e1", "2"), document.shownOrigins.get(0),
                    "the shown target carries the origin of its own server");
            assertEquals("Encounter/e1", document.shownResources.get(0).getDisplayName());
            assertEquals("Opened Encounter/e1 from Other.", last(statuses));
            awaitFx(() -> !isShowing(dialog));
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("An external row with no matching configured server opens the entry that holds it")
    void externalRowWithoutMatchingServerOpensItsEntry() throws Exception {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);
        FakeDocument document = new FakeDocument();
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = actions(loaded, document, (srv, type, id) -> {
            reads.incrementAndGet();
            return null;
        }, new ArrayList<>());
        BundleReferenceIssuesDialog dialog = showDialog(issues, actions, List.of());
        try {
            runOnFxThread(() -> dialog.table().getSelectionModel().select(1));
            runOnFxThread(() -> {
                assertEquals(0, reads.get(), "no configured server matches the target URL");
                assertEquals(List.of("Observation/o1"),
                        document.shownEntries.stream().map(BundleEntryInfo::displayName).toList(),
                        "the entry that holds the reference is opened instead");
                assertEquals(List.of("Observation.encounter"), document.selectedPaths);
                assertTrue(dialog.isShowing(), "the dialog stays open for entry opens");
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A cancelled unsaved-edits prompt stops an external row before the read")
    void externalRowCancelledPromptStartsNoRead() throws Exception {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);
        FakeDocument document = new FakeDocument();
        document.confirmAnswer = false;
        AtomicInteger reads = new AtomicInteger();
        ReferenceOpenActions actions = actions(loaded, document, (srv, type, id) -> {
            reads.incrementAndGet();
            return null;
        }, new ArrayList<>());
        BundleReferenceIssuesDialog dialog = showDialog(issues, actions, List.of(otherServer));
        try {
            runOnFxThread(() -> dialog.table().getSelectionModel().select(1));
            runOnFxThread(() -> {
                assertEquals(0, reads.get(), "a cancelled prompt must not start the read");
                assertTrue(document.shownResources.isEmpty(),
                        "a cancelled prompt keeps the current resource");
                assertTrue(document.shownEntries.isEmpty(),
                        "a cancelled prompt must not open the holding entry either");
                assertEquals(List.of("opening Encounter/e1 from Other"), document.askedActions);
                assertTrue(dialog.isShowing());
                assertFalse(dialog.statusLabel().getText().startsWith("Opening"),
                        dialog.statusLabel().getText());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("An external target that the server does not have is reported on the row")
    void externalRowNotFoundIsReported() throws Exception {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions actions = actions(loaded, document, (srv, type, id) -> {
            throw new ServerOperationException(ServerOperationException.Kind.NOT_FOUND,
                    "The server has no such resource.", 404);
        }, new ArrayList<>());
        BundleReferenceIssuesDialog dialog = showDialog(issues, actions, List.of(otherServer));
        try {
            runOnFxThread(() -> dialog.table().getSelectionModel().select(1));
            awaitFx(() -> dialog.statusLabel().getText().contains("does not have it"));
            runOnFxThread(() -> {
                assertTrue(dialog.statusLabel().getText().contains("Encounter/e1"),
                        dialog.statusLabel().getText());
                assertTrue(document.shownResources.isEmpty());
                assertTrue(dialog.isShowing());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    @Test
    @DisplayName("A clean Bundle shows the empty message")
    void cleanBundleShowsEmptyMessage() throws Exception {
        LoadedResource loaded = fhirService.openText(CLEAN_BUNDLE, "clean.json");
        FakeDocument document = new FakeDocument();
        ReferenceOpenActions actions = actions(loaded, document,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                new ArrayList<>());
        BundleReferenceIssuesDialog dialog = showDialog(
                fhirService.bundleReferenceIssues(loaded.getResource(), null), actions, List.of());
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.table().getItems().isEmpty());
                assertEquals("All references in this Bundle resolve in the loaded data.",
                        dialog.summaryLabel().getText());
                assertEquals("No action is needed.", dialog.statusLabel().getText());
            });
        } finally {
            closeIfShowing(dialog);
        }
    }

    private ReferenceOpenActions actions(LoadedResource loaded, FakeDocument document,
            ReferenceOpenActions.ServerReader reader, List<String> statuses) {
        return new ReferenceOpenActions(fhirService, loaded.getResource(), document, reader,
                null, statuses::add);
    }

    private BundleReferenceIssuesDialog showDialog(List<Issue> issues,
            ReferenceOpenActions actions, List<FhirServerConfiguration> servers) throws Exception {
        AtomicReference<BundleReferenceIssuesDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            BundleReferenceIssuesDialog dialog =
                    new BundleReferenceIssuesDialog("bundle.json", issues, actions, servers);
            holder.set(dialog);
            dialog.show();
        });
        return holder.get();
    }

    private static boolean isShowing(BundleReferenceIssuesDialog dialog) {
        return dialog.isShowing();
    }

    private static String last(List<String> values) {
        synchronized (values) {
            return values.isEmpty() ? null : values.get(values.size() - 1);
        }
    }

    private static void closeIfShowing(BundleReferenceIssuesDialog dialog) {
        try {
            runOnFxThread(() -> {
                if (dialog.isShowing()) {
                    dialog.close();
                }
            });
        } catch (Exception ignored) {
            // The dialog is already gone.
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

    /** Records what the document was asked to do instead of driving a real window. */
    private static final class FakeDocument implements ReferenceOpenActions.Document {

        private volatile boolean confirmAnswer = true;
        private final List<String> askedActions =
                Collections.synchronizedList(new ArrayList<>());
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
}
