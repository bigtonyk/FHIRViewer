package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceEditorService;
import com.spiraleyes.fhirviewer.service.SourceEditorService;

import javafx.application.Platform;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;

/**
 * Drives find on a real JavaFX toolkit for the JSON, XML and Pretty views: match count,
 * next/previous with wrap-around, text selection or label highlight, and selecting the
 * matching node in the resource tree.
 */
class FindInDocumentUiTest {

    private static final String PATIENT_JSON = "{\n"
            + "  \"resourceType\" : \"Patient\",\n"
            + "  \"id\" : \"find-1\",\n"
            + "  \"name\" : [ {\n"
            + "    \"family\" : \"Smith\",\n"
            + "    \"given\" : [ \"Amy\" ]\n"
            + "  } ],\n"
            + "  \"address\" : [ {\n"
            + "    \"city\" : \"Springfield\"\n"
            + "  }, {\n"
            + "    \"city\" : \"Springfield\"\n"
            + "  } ],\n"
            + "  \"gender\" : \"female\"\n"
            + "}";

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
    @DisplayName("JSON find counts matches, steps with next and previous, and selects the tree node")
    void jsonFindCountsStepsAndSelectsTree(@TempDir Path tempDir) throws Exception {
        Path file = patientFile(tempDir);
        runOnFxThread(() -> {
            Harness harness = new Harness();
            harness.session.show(harness.fhirService.openFile(file), null);
            FindBar bar = harness.json.findBar();

            bar.queryField().setText("Springfield");
            assertEquals("1 of 2", bar.countLabel().getText());
            assertFalse(bar.nextButton().isDisabled());
            String text = harness.json.getText();
            int first = text.indexOf("Springfield");
            assertEquals(first, harness.json.selectionStart());
            assertEquals(first + "Springfield".length(), harness.json.selectionEnd());
            assertEquals("Patient.address[0].city", selectedPath(harness));

            bar.nextButton().fire();
            assertEquals("2 of 2", bar.countLabel().getText());
            int second = text.indexOf("Springfield", first + 1);
            assertEquals(second, harness.json.selectionStart());
            assertEquals("Patient.address[1].city", selectedPath(harness));

            bar.nextButton().fire();
            assertEquals("1 of 2", bar.countLabel().getText(), "next must wrap around");
            assertEquals("Patient.address[0].city", selectedPath(harness));

            bar.previousButton().fire();
            assertEquals("2 of 2", bar.countLabel().getText(), "previous must wrap around");
            assertEquals("Patient.address[1].city", selectedPath(harness));

            bar.queryField().setText("zzzz");
            assertEquals("No matches", bar.countLabel().getText());
            assertTrue(bar.nextButton().isDisabled());
            assertTrue(bar.previousButton().isDisabled());
        });
    }

    @Test
    @DisplayName("XML find counts matches, selects the matched text and selects the tree node")
    void xmlFindSelectsTree(@TempDir Path tempDir) throws Exception {
        Path file = patientFile(tempDir);
        runOnFxThread(() -> {
            Harness harness = new Harness();
            harness.session.show(harness.fhirService.openFile(file), null);
            FindBar bar = harness.xml.findBar();

            bar.queryField().setText("Smith");
            assertEquals("1 of 1", bar.countLabel().getText());
            String xml = harness.xml.getText();
            int at = xml.indexOf("Smith");
            assertEquals(at, harness.xml.selectionStart());
            assertEquals(at + "Smith".length(), harness.xml.selectionEnd());
            assertEquals("Patient.name[0].family", selectedPath(harness));

            bar.queryField().setText("Springfield");
            assertEquals("1 of 2", bar.countLabel().getText());
            assertEquals("Patient.address[0].city", selectedPath(harness));
            bar.nextButton().fire();
            assertEquals("2 of 2", bar.countLabel().getText());
            assertEquals("Patient.address[1].city", selectedPath(harness));
            bar.previousButton().fire();
            assertEquals("1 of 2", bar.countLabel().getText());
            assertEquals("Patient.address[0].city", selectedPath(harness));
        });
    }

    @Test
    @DisplayName("Pretty find counts matches, highlights the label and selects the tree node")
    void prettyFindHighlightsAndSelectsTree(@TempDir Path tempDir) throws Exception {
        Path file = patientFile(tempDir);
        runOnFxThread(() -> {
            Harness harness = new Harness();
            harness.session.show(harness.fhirService.openFile(file), null);
            FindBar bar = harness.pretty.findBar();

            bar.queryField().setText("Springfield");
            assertEquals("1 of 2", bar.countLabel().getText());
            assertNotNull(harness.pretty.highlightedText());
            assertTrue(harness.pretty.highlightedText().contains("Springfield"),
                    "the matched label must be highlighted: " + harness.pretty.highlightedText());
            assertEquals("Patient.address[0].city", selectedPath(harness));

            bar.nextButton().fire();
            assertEquals("2 of 2", bar.countLabel().getText());
            assertTrue(harness.pretty.highlightedText().contains("Springfield"));
            assertEquals("Patient.address[1].city", selectedPath(harness));

            bar.previousButton().fire();
            assertEquals("1 of 2", bar.countLabel().getText());
            assertEquals("Patient.address[0].city", selectedPath(harness));

            bar.queryField().setText("zzzz");
            assertEquals("No matches", bar.countLabel().getText());
            assertNull(harness.pretty.highlightedText(),
                    "no match must clear the highlight");
        });
    }

    private static String selectedPath(Harness harness) {
        if (harness.tree.getSelectionModel().getSelectedItem() == null) {
            return null;
        }
        return harness.tree.getSelectionModel().getSelectedItem().getValue().getPath();
    }

    private static Path patientFile(Path tempDir) throws Exception {
        Path file = tempDir.resolve("find-patient.json");
        Files.writeString(file, PATIENT_JSON);
        return file;
    }

    /** A real DocumentSession over real views, with find wired to the tree as the window does. */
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
            json.setOnSelectPath(session::selectPathFromFind);
            xml.setOnSelectPath(session::selectPathFromFind);
            pretty.setOnSelectElement(session::selectElementFromFind);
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
