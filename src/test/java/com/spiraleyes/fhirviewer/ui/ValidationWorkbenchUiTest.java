package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationIssue.Severity;
import com.spiraleyes.fhirviewer.model.ValidationLevel;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.ActivePackage;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;
import com.spiraleyes.fhirviewer.ui.ValidationWorkbenchDialog.Format;
import com.spiraleyes.fhirviewer.ui.ValidationWorkbenchDialog.Grouping;
import com.spiraleyes.fhirviewer.ui.ValidationWorkbenchDialog.Row;

import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.TreeItem;

/**
 * Drives the Validation Workbench dialog on a real JavaFX toolkit: grouped
 * counts, profile and package version text, severity filter, details on
 * selection, locating the tree path, a valid empty report, a new report
 * replacing the old one and export keeping the dialog open.
 */
class ValidationWorkbenchUiTest {

    private static final ValidationProfile PROFILE = new ValidationProfile(
            "http://example.org/ig/StructureDefinition/profile-a", "Example Profile",
            "example.ig", "1.2.3");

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

    private static ValidationRunContext context() {
        return new ValidationRunContext(Instant.parse("2026-12-27T10:15:30Z"),
                "Patient", "p1", "patient.json", Mode.AUTOMATIC, "",
                List.of(new ActivePackage("example.ig", "1.2.3", "4.0.1")),
                List.of("missing.dep#3.0.0"), "R4");
    }

    private static ValidationReport mixedReport() {
        List<ValidationIssue> issues = List.of(
                new ValidationIssue(Severity.ERROR, "base error", "Patient.name", 3, 5),
                new ValidationIssue(Severity.WARNING, "profile warning", "Patient.identifier", null, null)
                        .withLevel(ValidationLevel.IG_PROFILE, PROFILE),
                ValidationIssue.profileResolutionFailure(Severity.WARNING,
                        "Profile 'http://example.org/missing' could not be found.", "meta.profile",
                        null, null),
                new ValidationIssue(Severity.INFORMATION, "base note", "", null, null));
        return new ValidationReport("Patient/p1", issues, List.of(PROFILE), context());
    }

    private static ValidationReport validReport() {
        return new ValidationReport("Patient/p1", List.of(), List.of(PROFILE), context());
    }

    @Test
    @DisplayName("The workbench groups issues, shows the profile version, filters and locates the tree path")
    void groupsFilterAndLocate() throws Exception {
        ValidationWorkbenchModel model = new ValidationWorkbenchModel();
        model.setReport(mixedReport());
        List<String> statusMessages = Collections.synchronizedList(new ArrayList<>());
        List<String> attempts = Collections.synchronizedList(new ArrayList<>());
        Predicate<String> selectPath = path -> {
            attempts.add(path);
            return path.equals("name");
        };
        ValidationWorkbenchDialog dialog = showDialog(model, (mode, profile) -> null, selectPath,
                statusMessages::add, null);
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.headerLabel().getText().contains("Resource: Patient/p1"),
                        dialog.headerLabel().getText());
                assertTrue(dialog.headerLabel().getText().contains("Source: patient.json"),
                        dialog.headerLabel().getText());
                assertTrue(dialog.headerLabel().getText().contains("Mode: automatic meta.profile"),
                        dialog.headerLabel().getText());
                assertTrue(dialog.headerLabel().getText().contains("Not valid"),
                        dialog.headerLabel().getText());
                String profiles = dialog.profilesLabel().getText();
                assertTrue(profiles.contains("Example Profile"), profiles);
                assertTrue(profiles.contains(PROFILE.canonical()), profiles);
                assertTrue(profiles.contains("example.ig 1.2.3"), profiles);

                // Default grouping: by severity, FATAL/ERROR/WARNING/INFORMATION order.
                assertEquals(Grouping.BY_SEVERITY, dialog.groupingChoice().getValue());
                List<TreeItem<Row>> severityGroups = groups(dialog);
                assertEquals(3, severityGroups.size());
                assertEquals("ERROR (1)", severityGroups.get(0).getValue().groupLabel());
                assertEquals("WARNING (2)", severityGroups.get(1).getValue().groupLabel());
                assertEquals("INFORMATION (1)", severityGroups.get(2).getValue().groupLabel());
                assertEquals(1, severityGroups.get(0).getChildren().size());
                assertEquals(2, severityGroups.get(1).getChildren().size());

                // By profile: profile label with package version, base and unattributed groups.
                dialog.groupingChoice().setValue(Grouping.BY_PROFILE);
                List<TreeItem<Row>> profileGroups = groups(dialog);
                assertEquals(3, profileGroups.size());
                assertEquals("Example Profile 1.2.3 (1)",
                        profileGroups.get(0).getValue().groupLabel());
                assertEquals("FHIR R4 base (2)", profileGroups.get(1).getValue().groupLabel());
                assertEquals("Needs packages (1)", profileGroups.get(2).getValue().groupLabel());

                // By resource: one group for the single report.
                dialog.groupingChoice().setValue(Grouping.BY_RESOURCE);
                List<TreeItem<Row>> resourceGroups = groups(dialog);
                assertEquals(1, resourceGroups.size());
                assertEquals("Patient/p1 (4)", resourceGroups.get(0).getValue().groupLabel());

                // Severity filter keeps only issues of that severity.
                dialog.groupingChoice().setValue(Grouping.BY_SEVERITY);
                dialog.severityFilter().setValue("WARNING");
                List<TreeItem<Row>> warningGroups = groups(dialog);
                assertEquals(1, warningGroups.size());
                assertEquals("WARNING (2)", warningGroups.get(0).getValue().groupLabel());
                assertEquals(2, warningGroups.get(0).getChildren().size());
                dialog.severityFilter().setValue(ValidationWorkbenchDialog.ALL_SEVERITIES);
                assertEquals(3, groups(dialog).size());

                // Selecting an issue locates the tree path with the status bar candidate logic.
                TreeItem<Row> errorRow = groups(dialog).get(0).getChildren().get(0);
                dialog.table().getSelectionModel().select(errorRow);
                assertTrue(dialog.detailsLabel().getText().contains("line 3, column 5"),
                        dialog.detailsLabel().getText());
                assertTrue(dialog.detailsLabel().getText().contains("Flags: none"),
                        dialog.detailsLabel().getText());
            });
            assertEquals(List.of("Patient.name", "name"), attempts,
                    "the same candidate paths as the status bar are tried in order");
            assertTrue(statusMessages.contains("Selected name in the resource tree."),
                    "status: " + statusMessages);

            // Selecting the missing-profile issue shows its resolution flag.
            runOnFxThread(() -> {
                TreeItem<Row> unattributed = groups(dialog).get(1).getChildren()
                        .stream().filter(item -> item.getValue().issue().isProfileResolutionFailure())
                        .findFirst().orElseThrow();
                dialog.table().getSelectionModel().select(unattributed);
                assertTrue(dialog.detailsLabel().getText().contains("line not recorded"),
                        dialog.detailsLabel().getText());
                assertTrue(dialog.detailsLabel().getText().contains("profile resolution failure"),
                        dialog.detailsLabel().getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("A valid report shows the empty state with the profiles still visible")
    void validReportShowsEmptyStateWithProfiles() throws Exception {
        ValidationWorkbenchModel model = new ValidationWorkbenchModel();
        model.setReport(validReport());
        ValidationWorkbenchDialog dialog = showDialog(model, (mode, profile) -> null, path -> false,
                message -> { }, null);
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.headerLabel().getText().contains("valid"),
                        dialog.headerLabel().getText());
                assertFalse(dialog.headerLabel().getText().contains("Not valid"));
                assertTrue(dialog.profilesLabel().getText().contains("Example Profile - "
                        + PROFILE.canonical() + " (example.ig 1.2.3)"),
                        dialog.profilesLabel().getText());
                assertNotNull(dialog.table().getRoot());
                assertTrue(dialog.table().getRoot().getChildren().isEmpty());
                assertEquals("No issues found",
                        ((Label) dialog.table().getPlaceholder()).getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("A base-only report says FHIR R4 base only, and a new report replaces the old one")
    void baseOnlyReportAndNewReportReplacesOld() throws Exception {
        ValidationReport baseOnly = new ValidationReport("Patient/p1",
                List.of(new ValidationIssue(Severity.ERROR, "base error", "Patient.name", null, null)),
                List.of(), new ValidationRunContext(Instant.parse("2026-12-27T10:15:30Z"),
                        "Patient", "p1", "Unsaved", Mode.BASE_R4, "", List.of(), List.of(), "R4"));
        ValidationReport valid = validReport();
        ValidationWorkbenchModel model = new ValidationWorkbenchModel();
        model.setReport(baseOnly);
        ValidationWorkbenchDialog dialog = showDialog(model, (mode, profile) -> valid, path -> false,
                message -> { }, null);
        try {
            runOnFxThread(() -> {
                assertEquals("Profiles: FHIR R4 base only", dialog.profilesLabel().getText());
                assertTrue(dialog.headerLabel().getText().contains("Mode: base R4"),
                        dialog.headerLabel().getText());
                assertEquals(1, groups(dialog).size());

                // The Validate button runs the action and the new report replaces the old one.
                dialog.validateButton().fire();
                assertTrue(dialog.headerLabel().getText().contains("Result: Valid - Patient/p1: valid"),
                        dialog.headerLabel().getText());
                assertTrue(dialog.table().getRoot().getChildren().isEmpty(),
                        "the new valid report replaced the old issues");
                assertTrue(dialog.profilesLabel().getText().contains("example.ig 1.2.3"));
                assertSame(valid, model.report());

                // A report stored in the model directly also replaces what is shown.
                model.setReport(mixedReport());
                assertEquals(3, groups(dialog).size());
                assertTrue(dialog.headerLabel().getText().contains("Not valid"));
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("Export writes the file, keeps the report and keeps the dialog open")
    void exportKeepsReportAndDialog(@TempDir Path dir) throws Exception {
        ValidationReport report = mixedReport();
        ValidationWorkbenchModel model = new ValidationWorkbenchModel();
        model.setReport(report);
        Path target = dir.resolve("report.json");
        List<String> statusMessages = Collections.synchronizedList(new ArrayList<>());
        ValidationWorkbenchDialog dialog = showDialog(model, (mode, profile) -> null, path -> false,
                statusMessages::add, format -> format == Format.JSON ? target : null);
        try {
            runOnFxThread(() -> {
                dialog.exportButton(Format.JSON).fire();
                assertTrue(dialog.isShowing(), "export must not close the workbench");
                assertSame(report, model.report(), "the report must stay");
                assertEquals(3, groups(dialog).size());
                assertTrue(dialog.statusLabel().getText().startsWith("Exported JSON report"),
                        dialog.statusLabel().getText());
            });
            assertTrue(Files.exists(target));
            assertTrue(Files.readString(target).contains("\"schemaVersion\" : 1"));
            assertTrue(statusMessages.stream()
                    .anyMatch(message -> message.startsWith("Exported JSON report")),
                    "status: " + statusMessages);
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    private static List<TreeItem<Row>> groups(ValidationWorkbenchDialog dialog) {
        return List.copyOf(dialog.table().getRoot().getChildren());
    }

    private ValidationWorkbenchDialog showDialog(ValidationWorkbenchModel model,
            ValidationWorkbenchDialog.ValidationAction validateAction,
            Predicate<String> selectPath,
            java.util.function.Consumer<String> status,
            ValidationWorkbenchDialog.ExportChooser chooser) throws Exception {
        return showDialog(model, validateAction, selectPath, status, chooser, null);
    }

    private ValidationWorkbenchDialog showDialog(ValidationWorkbenchModel model,
            ValidationWorkbenchDialog.ValidationAction validateAction,
            Predicate<String> selectPath,
            java.util.function.Consumer<String> status,
            ValidationWorkbenchDialog.ExportChooser chooser,
            java.util.function.Supplier<ValidationWorkbenchDialog.PackageState> packageState)
            throws Exception {
        AtomicReference<ValidationWorkbenchDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            ValidationWorkbenchDialog dialog = new ValidationWorkbenchDialog(model, validateAction,
                    selectPath, status, chooser, "Patient", packageState);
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
