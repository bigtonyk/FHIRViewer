package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceBundleIssueFinder.Issue;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

import javafx.application.Platform;

/**
 * Drives the Bundle reference check dialog on a real JavaFX toolkit: issues are listed
 * with their entry, and clicking a row opens the entry that holds the reference.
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
    @DisplayName("Bundle issues are listed with their entry and clicking a row opens it")
    void issuesAreListedAndARowOpensItsEntry() throws Exception {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);
        List<Issue> opened = Collections.synchronizedList(new ArrayList<>());
        BundleReferenceIssuesDialog dialog = showDialog(issues, issue -> {
            opened.add(issue);
            return "Opened " + issue.entryName() + " and selected "
                    + issue.reference().path() + ".";
        });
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

                dialog.table().getSelectionModel().select(1);
            });
            runOnFxThread(() -> {
                assertEquals(1, opened.size());
                Issue selected = dialog.table().getItems().get(1);
                assertEquals("Observation/o1 Observation.encounter",
                        selected.entryName() + " " + selected.reference().path());
                assertTrue(dialog.statusLabel().getText().contains("Observation/o1")
                                && dialog.statusLabel().getText().contains("Observation.encounter"),
                        dialog.statusLabel().getText());
                assertEquals(2, dialog.table().getItems().size(),
                        "the dialog stays open so the other rows are still there");
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("A clean Bundle shows the empty message")
    void cleanBundleShowsEmptyMessage() throws Exception {
        LoadedResource loaded = fhirService.openText(CLEAN_BUNDLE, "clean.json");
        BundleReferenceIssuesDialog dialog = showDialog(
                fhirService.bundleReferenceIssues(loaded.getResource(), null), issue -> null);
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.table().getItems().isEmpty());
                assertEquals("All references in this Bundle resolve in the loaded data.",
                        dialog.summaryLabel().getText());
                assertEquals("No action is needed.", dialog.statusLabel().getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    private BundleReferenceIssuesDialog showDialog(List<Issue> issues,
            java.util.function.Function<Issue, String> opener) throws Exception {
        AtomicReference<BundleReferenceIssuesDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            BundleReferenceIssuesDialog dialog =
                    new BundleReferenceIssuesDialog("bundle.json", issues, opener);
            holder.set(dialog);
            dialog.show();
        });
        return holder.get();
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
