package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ValidationBatchService;
import com.spiraleyes.fhirviewer.service.ValidationBatchService.Input;
import com.spiraleyes.fhirviewer.service.ValidationReportExporter;
import com.spiraleyes.fhirviewer.ui.BatchValidationDialog.ProfileOption;
import com.spiraleyes.fhirviewer.ui.BatchValidationDialog.Row;
import com.spiraleyes.fhirviewer.ui.ValidationWorkbenchDialog.Format;

import javafx.application.Platform;
import javafx.scene.control.TreeItem;

/**
 * Drives the Batch Validation dialog on a real JavaFX toolkit: three local files
 * with one that fails, a per-resource report grouped by resource then severity
 * and profile, export, and cancelling a running batch with a partial result.
 */
class BatchValidationUiTest {

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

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
    void requireToolkit() {
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "No display available for the JavaFX toolkit.");
        org.junit.jupiter.api.Assumptions.assumeTrue(TOOLKIT_FAILURE.get() == null,
                "The JavaFX toolkit did not start: " + TOOLKIT_FAILURE.get());
    }

    @Test
    @DisplayName("Three files, one broken, give one grouped per-resource report and export JSON")
    void threeFilesIncludingOneFailure(@TempDir Path dir) throws Exception {
        Path ok = dir.resolve("ok.json");
        Path invalid = dir.resolve("obs.json");
        Path broken = dir.resolve("broken.json");
        Files.writeString(ok, "{\"resourceType\": \"Patient\", \"id\": \"ok\"}");
        Files.writeString(invalid, "{\"resourceType\": \"Observation\", \"id\": \"obs\"}");
        Files.writeString(broken, "{ not valid json");
        Path exportTarget = dir.resolve("batch.json");

        ValidationBatchService service = new ValidationBatchService(new FhirService());
        List<String> statusMessages = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<BatchValidationDialog> dialogRef = new AtomicReference<>();

        runOnFxThread(() -> {
            BatchValidationDialog dialog = new BatchValidationDialog(
                    service::run,
                    () -> List.of(ok, invalid, broken),
                    null, null,
                    () -> List.of(new ProfileOption("Automatic (meta.profile)", "")),
                    format -> format == Format.JSON ? exportTarget : null,
                    statusMessages::add);
            dialogRef.set(dialog);
            dialog.show();
            dialog.addFilesButton().fire();
            assertEquals(3, dialog.inputList().getItems().size());
            dialog.runButton().fire();
        });

        BatchValidationDialog dialog = dialogRef.get();
        waitUntilFinished(dialog);
        runOnFxThread(() -> {
            ValidationBatchReport batch = dialog.batchReport();
            assertNotNull(batch, "a batch report must be shown");
            assertEquals(3, batch.resourceCount());
            assertEquals(1, batch.failedCount(), "the broken file is recorded as failed");
            assertEquals(1, batch.validCount(), "the Patient is valid");
            assertEquals(1, batch.notValidCount(), "the Observation has errors");
            assertFalse(batch.partial());
            assertTrue(dialog.summaryLabel().getText().contains("3 resources"),
                    dialog.summaryLabel().getText());
            assertTrue(dialog.statusLabel().getText().contains("Batch validation finished"),
                    dialog.statusLabel().getText());
            assertTrue(dialog.progressLabel().getText().contains("Validated 3"),
                    dialog.progressLabel().getText());

            // One resource group per file, with severity and profile groups inside.
            List<TreeItem<Row>> resources = List.copyOf(dialog.table().getRoot().getChildren());
            assertEquals(3, resources.size());
            assertTrue(resources.get(0).getValue().groupLabel().contains("Patient/ok (valid)"),
                    resources.get(0).getValue().groupLabel());
            assertTrue(resources.get(0).getChildren().isEmpty(),
                    "a valid resource has no issue groups");
            assertTrue(resources.get(1).getValue().groupLabel().startsWith("Observation/obs"),
                    resources.get(1).getValue().groupLabel());
            assertFalse(resources.get(1).getChildren().isEmpty(),
                    "the invalid Observation has severity groups");
            List<TreeItem<Row>> severities = resources.get(1).getChildren();
            assertTrue(severities.get(0).getValue().groupLabel().startsWith("ERROR"),
                    severities.get(0).getValue().groupLabel());
            assertFalse(severities.get(0).getChildren().isEmpty(),
                    "severity groups hold profile groups");
            TreeItem<Row> profileGroup = severities.get(0).getChildren().get(0);
            assertTrue(profileGroup.getValue().groupLabel().contains("FHIR R4 base"),
                    profileGroup.getValue().groupLabel());
            assertFalse(profileGroup.getChildren().isEmpty(),
                    "profile groups hold the issue rows");
            assertTrue(profileGroup.getChildren().get(0).getValue().issue() != null);
            assertTrue(resources.get(2).getValue().groupLabel().contains("(failed)"),
                    resources.get(2).getValue().groupLabel());
            TreeItem<Row> failureIssue = resources.get(2).getChildren().get(0).getChildren().get(0)
                    .getChildren().get(0);
            assertTrue(failureIssue.getValue().issue().message()
                    .contains("Could not validate broken.json"),
                    failureIssue.getValue().issue().message());

            // Export the batch report while the dialog stays open.
            dialog.exportButton(Format.JSON).fire();
            assertTrue(dialog.isShowing(), "export must not close the dialog");
            assertTrue(dialog.statusLabel().getText().startsWith("Exported JSON batch report"),
                    dialog.statusLabel().getText());
        });
        assertTrue(Files.exists(exportTarget));
        String exported = Files.readString(exportTarget);
        assertTrue(exported.contains("\"schemaVersion\" : 2"), exported);
        assertTrue(exported.contains("\"batch\" : true"), exported);
        assertTrue(exported.contains("broken.json"), exported);
        assertTrue(statusMessages.stream()
                        .anyMatch(message -> message.startsWith("Batch validation finished")),
                "status: " + statusMessages);
        runOnFxThread(dialog::close);
    }

    @Test
    @DisplayName("Cancel stops a running batch, keeps the finished report and says the batch was partial")
    void cancelKeepsFinishedReportAndIsPartial() throws Exception {
        CountDownLatch runnerStarted = new CountDownLatch(1);
        ValidationRunContext context = new ValidationRunContext(
                Instant.parse("2026-12-27T10:15:30Z"), "Patient", "p1", "one.json",
                Mode.AUTOMATIC, "", List.of(), List.of(), "R4");
        ValidationReport valid = new ValidationReport("Patient/p1", List.of(), List.of(), context);
        BatchValidationDialog.BatchRunner slowRunner = (inputs, profile, progress, cancelled) -> {
            progress.onProgress(0, inputs.size(), "one.json");
            List<ValidationBatchReport.Entry> entries = new ArrayList<>();
            entries.add(new ValidationBatchReport.Entry("one.json", valid, ""));
            runnerStarted.countDown();
            long deadline = System.currentTimeMillis() + 10_000;
            while (!cancelled.getAsBoolean() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return new ValidationBatchReport(entries, true, ValidationRunContext.empty(), List.of());
        };
        List<Input> inputs = List.of(
                Input.resource(FhirContextFactory.r4().newJsonParser()
                        .parseResource("{\"resourceType\": \"Patient\", \"id\": \"p1\"}"), "one.json"),
                Input.resource(FhirContextFactory.r4().newJsonParser()
                        .parseResource("{\"resourceType\": \"Patient\", \"id\": \"p2\"}"), "two.json"));
        AtomicReference<BatchValidationDialog> dialogRef = new AtomicReference<>();

        runOnFxThread(() -> {
            BatchValidationDialog dialog = new BatchValidationDialog(slowRunner, null, null, null,
                    null, null, message -> { });
            dialogRef.set(dialog);
            dialog.show();
            dialog.addInputs(inputs);
            dialog.runButton().fire();
            assertTrue(dialog.isRunning(), "the run must be in progress");
            assertFalse(dialog.cancelButton().isDisabled(), "Cancel must be enabled while running");
            assertTrue(dialog.runButton().isDisabled(), "Validate must be disabled while running");
        });

        assertTrue(runnerStarted.await(10, TimeUnit.SECONDS), "the batch runner did not start");
        BatchValidationDialog dialog = dialogRef.get();
        runOnFxThread(() -> {
            assertEquals("one.json", dialog.progressLabel().getText().contains("one.json")
                    ? "one.json" : dialog.progressLabel().getText());
            dialog.cancelButton().fire();
        });
        waitUntilFinished(dialog);
        runOnFxThread(() -> {
            ValidationBatchReport batch = dialog.batchReport();
            assertNotNull(batch);
            assertTrue(batch.partial(), "the cancelled batch must be partial");
            assertEquals(1, batch.resourceCount(), "the finished resource is kept");
            assertEquals("Patient/p1", batch.entries().get(0).resourceName());
            assertTrue(dialog.summaryLabel().getText().contains("(partial)"),
                    dialog.summaryLabel().getText());
            assertEquals(ValidationReportExporter.PARTIAL_BATCH_NOTE,
                    dialog.progressLabel().getText());
            assertTrue(dialog.statusLabel().getText().contains("Partial report kept"),
                    dialog.statusLabel().getText());
            List<TreeItem<Row>> resources = List.copyOf(dialog.table().getRoot().getChildren());
            assertEquals(1, resources.size());
            assertTrue(resources.get(0).getValue().groupLabel().contains("Patient/p1 (valid)"),
                    resources.get(0).getValue().groupLabel());
            assertFalse(dialog.exportButton(Format.HTML).isDisabled(),
                    "export is available for the partial report");
        });
        runOnFxThread(dialog::close);
    }

    private static void waitUntilFinished(BatchValidationDialog dialog) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            AtomicReference<Boolean> running = new AtomicReference<>(true);
            runOnFxThread(() -> running.set(dialog.isRunning()));
            if (!running.get()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the batch dialog did not finish in time");
    }

    private static void runOnFxThread(Runnable body) throws Exception {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable problem) {
                thrown.set(problem);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(60, TimeUnit.SECONDS), "the JavaFX thread did not finish in time");
        Throwable problem = thrown.get();
        if (problem instanceof AssertionError assertion) {
            throw assertion;
        }
        if (problem != null) {
            throw new AssertionError("the JavaFX thread failed", problem);
        }
    }
}
