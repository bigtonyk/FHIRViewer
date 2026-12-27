package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.server.rest.RestOperationOutcome;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceEditorService;
import com.spiraleyes.fhirviewer.service.SourceEditorService;

import javafx.application.Platform;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;

/**
 * Drives the "Why did this write fail?" helper on a real JavaFX toolkit: a refused write
 * lists the server issues, selects and marks the matching tree element, shows a clear note
 * when nothing matches, and clears the mark on a new validation or a new resource.
 */
class WriteFailureUiTest {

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
    @DisplayName("A refused write marks the matching tree element and lists unmatched issues clearly")
    void refusedWriteHighlightsMatchingElement() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();
        runOnFxThread(() -> {
            Harness harness = new Harness();
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);

            RestOperationOutcome matched = new RestOperationOutcome("error", "invalid",
                    "Family name is too long", null, List.of("Patient.name[0].family"));
            RestOperationOutcome unmatched = new RestOperationOutcome("error", "invalid",
                    "Unknown element", null, List.of("Patient.notThere[0]"));
            harness.session.showWriteIssues(List.of(matched, unmatched));

            assertEquals(2, harness.status.writeIssueList().getItems().size());
            assertTrue(harness.status.refusalPane().isVisible(),
                    "the refusal panel must appear for a refused write");
            ServerWriteIssue first = harness.status.writeIssueList().getItems().get(0);
            assertEquals("Patient.name[0].family", first.matchedPath());
            assertTrue(first.getDisplayText().contains("Family name is too long"));
            ServerWriteIssue second = harness.status.writeIssueList().getItems().get(1);
            assertFalse(second.hasMatch());
            assertTrue(second.getDisplayText().contains("no matching element in the tree"),
                    "an unmatched issue must say so: " + second.getDisplayText());

            assertEquals("Patient.name[0].family",
                    harness.tree.getSelectionModel().getSelectedItem().getValue().getPath(),
                    "the first matching issue is selected automatically");
            assertEquals("Patient.name[0].family", harness.tree.highlightedPath(),
                    "the matching tree row is marked as the failing element");

            // Selecting the unmatched issue leaves the selection and the mark where they are.
            harness.status.writeIssueList().getSelectionModel().select(second);
            assertEquals("Patient.name[0].family", harness.tree.highlightedPath());

            // A new validation clears the mark and hides nothing else.
            harness.session.showValidation(ValidationReport.successful("Patient/example"));
            assertNull(harness.tree.highlightedPath(),
                    "a new validation must clear the failing-element mark");

            // A failed write without a matching path leaves no mark.
            harness.session.showWriteIssues(List.of(unmatched));
            assertNull(harness.tree.highlightedPath(),
                    "an unknown path must not mark any tree row");

            // A new resource clears the refusal panel.
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);
            assertTrue(harness.status.writeIssueList().getItems().isEmpty());
            assertFalse(harness.status.refusalPane().isVisible());
            assertNotNull(harness.tree.getRoot());
            outcome.set("ok");
        });
        assertEquals("ok", outcome.get());
    }

    /** A real DocumentSession over real views and the sample Patient. */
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
            status.setOnWriteIssueSelected(session::locateWriteIssue);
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
