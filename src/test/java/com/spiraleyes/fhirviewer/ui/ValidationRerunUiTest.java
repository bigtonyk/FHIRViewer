package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ResourceFormat;
import com.spiraleyes.fhirviewer.model.ResourceNode;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationIssue.Severity;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.ActivePackage;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.UnresolvedProfile;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceEditorService;
import com.spiraleyes.fhirviewer.service.SourceEditorService;
import com.spiraleyes.fhirviewer.service.ValidationService;
import com.spiraleyes.fhirviewer.ui.ValidationWorkbenchDialog.PackageState;

import javafx.application.Platform;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;

/**
 * Phase 4 workbench behaviour: the dependency block and package-change banner,
 * Re-run repeating the last run's mode and profile, edits and the undo history
 * surviving validation, a JSON/XML edit being validated by the next run, and a
 * resource with validation errors still saving.
 */
class ValidationRerunUiTest {

    private static final String PROFILE_CANONICAL =
            "http://example.org/ig/StructureDefinition/profile-a";
    private static final String MISSING_CANONICAL = "http://example.org/missing";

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

    private static ValidationReport report(String packageVersion, boolean unmet, long revision) {
        ValidationRunContext context = new ValidationRunContext(
                Instant.parse("2026-12-27T10:15:30Z"), "Patient", "p1", "patient.json",
                Mode.EXPLICIT, PROFILE_CANONICAL,
                List.of(new ActivePackage("example.ig", packageVersion, "4.0.1")),
                unmet ? List.of("missing.dep#3.0.0") : List.of(), "R4",
                List.of(new UnresolvedProfile(MISSING_CANONICAL, "example.ig", packageVersion,
                        false)),
                revision);
        List<ValidationIssue> issues = List.of(
                new ValidationIssue(Severity.ERROR, "base error", "Patient.name", 3, 5),
                ValidationIssue.profileResolutionFailure(Severity.ERROR,
                        "Profile not available: '" + MISSING_CANONICAL + "'.", "meta.profile",
                        null, null));
        return new ValidationReport("Patient/p1", issues, List.of(), context);
    }

    @Test
    @DisplayName("The dependency block and banner show a package change, and Re-run repeats the last run")
    void dependencyBlockBannerAndRerun() throws Exception {
        ValidationReport first = report("1.0.0", true, 1L);
        ValidationReport second = report("2.0.0", false, 2L);
        ValidationWorkbenchModel model = new ValidationWorkbenchModel();
        model.setReport(first);
        AtomicReference<PackageState> currentState = new AtomicReference<>(new PackageState(
                List.of(new ActivePackage("example.ig", "1.0.0", "4.0.1")),
                List.of("missing.dep#3.0.0"), 1L));
        List<String> calls = Collections.synchronizedList(new ArrayList<>());
        ValidationWorkbenchDialog dialog = showDialog(model,
                (mode, profile) -> {
                    calls.add(mode + "|" + profile);
                    return second;
                },
                path -> false, message -> { }, currentState::get);
        try {
            runOnFxThread(() -> {
                String dependencies = dialog.dependenciesLabel().getText();
                assertTrue(dependencies.contains("Active packages: example.ig 1.0.0 (FHIR 4.0.1)"),
                        dependencies);
                assertTrue(dependencies.contains("Unmet dependencies: missing.dep#3.0.0"),
                        dependencies);
                assertTrue(dependencies.contains("Unresolved profile: " + MISSING_CANONICAL
                        + " - Package example.ig 1.0.0 is installed but not active."), dependencies);
                assertFalse(dialog.bannerLabel().isVisible(),
                        "no banner when the package state still matches the run");
                assertEquals("", dialog.bannerLabel().getText());
                assertFalse(dialog.rerunButton().isDisabled(),
                        "Re-run must be enabled for a report from a real run");

                // The package set changes after the run: the banner says so.
                currentState.set(new PackageState(
                        List.of(new ActivePackage("example.ig", "2.0.0", "4.0.1")),
                        List.of(), 2L));
                dialog.refreshPackageBanner();
                assertTrue(dialog.bannerLabel().isVisible(), "the change banner must show");
                assertTrue(dialog.bannerLabel().isManaged());
                assertEquals(ValidationWorkbenchDialog.PACKAGES_CHANGED_BANNER,
                        dialog.bannerLabel().getText());

                // Re-run repeats the last run's explicit mode and profile.
                dialog.rerunButton().fire();
            });
            assertEquals(List.of("EXPLICIT|" + PROFILE_CANONICAL), calls);
            runOnFxThread(() -> {
                assertSame(second, model.report(), "Re-run must replace the shown report");
                assertFalse(dialog.bannerLabel().isVisible(),
                        "after Re-run with the current packages the banner must go");
                String dependencies = dialog.dependenciesLabel().getText();
                assertTrue(dependencies.contains("Active packages: example.ig 2.0.0 (FHIR 4.0.1)"),
                        dependencies);
                assertTrue(dependencies.contains("Unmet dependencies: none"), dependencies);
                assertTrue(dependencies.contains("Package example.ig 2.0.0 is installed but not active."),
                        dependencies);
                assertTrue(dialog.headerLabel().getText().contains("Mode: explicit"),
                        dialog.headerLabel().getText());
                assertTrue(dialog.headerLabel().getText().contains(
                        "Requested profile: " + PROFILE_CANONICAL),
                        dialog.headerLabel().getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("Edits and undo survive Validate and Re-run, and the edited resource still saves with errors shown")
    void editsSurviveValidationAndSaveWithErrors(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("observation.json");
        AtomicReference<Harness> harnessRef = new AtomicReference<>();
        AtomicReference<ValidationWorkbenchDialog> dialogRef = new AtomicReference<>();
        AtomicReference<ValidationWorkbenchModel> modelRef = new AtomicReference<>();
        AtomicReference<ValidationReport> firstReport = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness();
            harnessRef.set(harness);
            String json = "{\"resourceType\": \"Observation\", \"id\": \"obs1\","
                    + "\"status\": \"final\", \"subject\": {\"reference\": \"Patient/p1\"}}";
            LoadedResource loaded = new LoadedResource(
                    FhirContextFactory.r4().newJsonParser().parseResource(json),
                    ResourceFormat.JSON, "observation.json", null, target);
            harness.session.show(loaded, null);
            harness.session.applyValueEdit(harness.node("Observation.status"), "amended");
            assertTrue(harness.session.isDirty(), "the edit must dirty the document");
            assertTrue(harness.session.canUndo(), "the edit must push an undo snapshot");

            ValidationWorkbenchModel model = new ValidationWorkbenchModel();
            modelRef.set(model);
            ValidationWorkbenchDialog dialog = new ValidationWorkbenchDialog(model,
                    (mode, profile) -> validate(harness, mode, profile),
                    path -> false, message -> { }, null, "Observation");
            dialogRef.set(dialog);
            dialog.show();

            // Validate finds the missing required Observation.code.
            dialog.validateButton().fire();
            ValidationReport report = model.report();
            firstReport.set(report);
            assertNotNull(report);
            assertFalse(report.isValid(), "the edited Observation has validation errors");
            assertTrue(report.hasIssues());
            assertTrue(dialog.headerLabel().getText().contains("Not valid"),
                    dialog.headerLabel().getText());
        });

        Harness harness = harnessRef.get();
        runOnFxThread(() -> {
            assertEquals("amended", harness.node("Observation.status").getValueText(),
                    "validation must not change the edited value");
            assertTrue(harness.session.isDirty(), "validation must not clear the dirty state");
            assertTrue(harness.session.canUndo(), "validation must not clear the undo history");
        });

        runOnFxThread(() -> {
            ValidationWorkbenchDialog dialog = dialogRef.get();
            dialog.rerunButton().fire();
            ValidationReport rerun = modelRef.get().report();
            assertNotEquals(firstReport.get(), rerun, "Re-run must store a new report");
            assertFalse(rerun.isValid(), "the re-run still sees the validation errors");
            assertEquals("amended", harness.node("Observation.status").getValueText(),
                    "Re-run must not change the edited value");
            assertTrue(harness.session.isDirty(), "Re-run must not clear the dirty state");
            assertTrue(harness.session.canUndo(), "Re-run must not clear the undo history");
            assertTrue(dialog.headerLabel().getText().contains("Not valid"),
                    dialog.headerLabel().getText());

            // Update 14 rule: validation errors never block saving.
            assertTrue(harness.session.save(),
                    "a resource with validation errors must still be saved");
            assertFalse(harness.session.isDirty(), "save clears the dirty state");
        });
        assertTrue(Files.exists(target), "the save must write the file");
        assertTrue(Files.readString(target).contains("amended"),
                "the saved file must hold the edited value");
        runOnFxThread(() -> {
            ValidationWorkbenchDialog dialog = dialogRef.get();
            assertTrue(dialog.isShowing(), "save must not close the workbench");
            assertFalse(modelRef.get().report().isValid(),
                    "the error report must stay shown after save");
            dialog.close();
        });
    }

    @Test
    @DisplayName("Re-run after a JSON or XML edit validates the current edited resource")
    void rerunAfterSourceEditValidatesCurrentResource() throws Exception {
        AtomicReference<Harness> harnessRef = new AtomicReference<>();
        AtomicReference<ValidationWorkbenchDialog> dialogRef = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness();
            harnessRef.set(harness);
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);
            ValidationWorkbenchModel model = new ValidationWorkbenchModel();
            ValidationWorkbenchDialog dialog = new ValidationWorkbenchDialog(model,
                    (mode, profile) -> validate(harness, mode, profile),
                    path -> false, message -> { }, null, "Patient");
            dialogRef.set(dialog);
            dialog.show();
            dialog.validateButton().fire();
            assertEquals("sample-patient", model.report().getContext().resourceId());

            // Apply a JSON edit that changes the resource id.
            String jsonText = harness.json.getText();
            String editedJson = jsonText.replaceFirst("\"id\"\\s*:\\s*\"[^\"]+\"",
                    "\"id\": \"json-edited\"");
            assertNotEquals(jsonText, editedJson, "the JSON edit must change the id");
            harness.session.applyJsonSource(editedJson);
            assertEquals("json-edited", harness.session.resource().getIdElement().getIdPart(),
                    "the JSON edit must replace the displayed resource");
            dialog.rerunButton().fire();
            assertEquals("json-edited", model.report().getContext().resourceId(),
                    "Re-run must validate the JSON-edited resource, not a cached copy");
            assertEquals("Patient/json-edited", model.report().getResourceName());

            // Apply an XML edit that changes the resource id again.
            String xmlText = harness.xml.getText();
            String editedXml = xmlText.replaceFirst("value=\"json-edited\"",
                    "value=\"xml-edited\"");
            assertNotEquals(xmlText, editedXml, "the XML edit must change the id");
            harness.session.applyXmlSource(editedXml);
            assertEquals("xml-edited", harness.session.resource().getIdElement().getIdPart(),
                    "the XML edit must replace the displayed resource");
            dialog.rerunButton().fire();
            assertEquals("xml-edited", model.report().getContext().resourceId(),
                    "Re-run must validate the XML-edited resource, not a cached copy");
            assertEquals("Patient/xml-edited", model.report().getResourceName());
        });
        runOnFxThread(() -> dialogRef.get().close());
    }

    private static ValidationReport validate(Harness harness, Mode mode, String requestedProfile) {
        String canonical;
        if (mode == null || mode == Mode.AUTOMATIC) {
            canonical = null;
        } else if (mode == Mode.BASE_R4) {
            canonical = ValidationService.BASE_DEFINITION_ONLY;
        } else {
            canonical = requestedProfile;
        }
        return harness.fhirService.validate(harness.session.resource(), canonical,
                harness.session.validationSourceLabel());
    }

    private ValidationWorkbenchDialog showDialog(ValidationWorkbenchModel model,
            ValidationWorkbenchDialog.ValidationAction action,
            java.util.function.Predicate<String> selectPath,
            java.util.function.Consumer<String> status,
            java.util.function.Supplier<PackageState> packageState) throws Exception {
        AtomicReference<ValidationWorkbenchDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            ValidationWorkbenchDialog dialog = new ValidationWorkbenchDialog(model, action,
                    selectPath, status, null, "Patient", packageState);
            holder.set(dialog);
            dialog.show();
        });
        return holder.get();
    }

    /** A session over real views, so edits, undo and save run through the real flow. */
    private static final class Harness {

        private final FhirService fhirService = new FhirService();
        private final ResourceTreeView tree = new ResourceTreeView();
        private final DetailsView details = new DetailsView();
        private final JsonView json = new JsonView();
        private final XmlView xml = new XmlView();
        private final PrettyView pretty = new PrettyView();
        private final StatusView status = new StatusView();
        private final BundleView bundle = new BundleView();
        private final FhirPathView fhirPath = new FhirPathView();
        private final TabPane documentTabs = new TabPane();
        private final TabPane structureTabs = new TabPane();
        private final Tab treeTab = new Tab("Resource Tree");
        private final Tab bundleTab = new Tab("Bundle");
        private final Tab prettyTab = new Tab("Pretty");
        private final Tab detailsTab = new Tab("Details");
        private final Tab jsonTab = new Tab("JSON");
        private final Tab xmlTab = new Tab("XML");
        private final Tab fhirPathTab = new Tab("FHIRPath");
        private final CheckMenuItem showUnpopulated = new CheckMenuItem("Show unpopulated");
        private final DocumentSession session;

        Harness() {
            DocumentViews views = new DocumentViews() {
                @Override
                public ResourceTreeView tree() {
                    return tree;
                }

                @Override
                public DetailsView details() {
                    return details;
                }

                @Override
                public JsonView json() {
                    return json;
                }

                @Override
                public XmlView xml() {
                    return xml;
                }

                @Override
                public PrettyView pretty() {
                    return pretty;
                }

                @Override
                public StatusView status() {
                    return status;
                }

                @Override
                public BundleView bundle() {
                    return bundle;
                }

                @Override
                public FhirPathView fhirPath() {
                    return fhirPath;
                }

                @Override
                public TabPane documentTabs() {
                    return documentTabs;
                }

                @Override
                public TabPane structureTabs() {
                    return structureTabs;
                }

                @Override
                public Tab treeTab() {
                    return treeTab;
                }

                @Override
                public Tab bundleTab() {
                    return bundleTab;
                }

                @Override
                public Tab prettyTab() {
                    return prettyTab;
                }

                @Override
                public Tab detailsTab() {
                    return detailsTab;
                }

                @Override
                public Tab jsonTab() {
                    return jsonTab;
                }

                @Override
                public Tab xmlTab() {
                    return xmlTab;
                }

                @Override
                public Tab fhirPathTab() {
                    return fhirPathTab;
                }

                @Override
                public boolean showUnpopulated() {
                    return showUnpopulated.isSelected();
                }
            };
            session = new DocumentSession(new Stage(), fhirService, new ResourceEditorService(),
                    new SourceEditorService(), new ThemeManager(), views, message -> { },
                    (message, problem) -> {
                        throw new AssertionError(message, problem);
                    },
                    () -> { }, () -> { }, () -> { }, busy -> { }, path -> { });
        }

        /** A node of the displayed resource, found by path in a fresh tree. */
        ResourceNode node(String path) {
            return find(fhirService.buildTree(session.resource(), true), path);
        }

        private static ResourceNode find(ResourceNode node, String path) {
            if (node == null) {
                return null;
            }
            if (path.equals(node.getElementInfo().getPath())) {
                return node;
            }
            for (ResourceNode child : node.getChildren()) {
                ResourceNode found = find(child, path);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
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
