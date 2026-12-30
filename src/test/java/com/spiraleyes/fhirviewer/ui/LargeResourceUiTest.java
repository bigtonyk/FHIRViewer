package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceEditorService;
import com.spiraleyes.fhirviewer.service.SourceEditorService;

import javafx.application.Platform;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;

/**
 * Shows that a large resource file is loaded off the JavaFX thread and that a large
 * Bundle is rendered in batches, so the window stays usable while it loads.
 *
 * <p>Skipped automatically when no display is available, like the other UI tests.</p>
 */
class LargeResourceUiTest {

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
    @DisplayName("Opening a file parses it off the JavaFX thread, so the window stays responsive")
    void openRunsOffTheFxThread() throws Exception {
        CountDownLatch parseStarted = new CountDownLatch(1);
        CountDownLatch releaseParse = new CountDownLatch(1);
        AtomicBoolean parsedOnFxThread = new AtomicBoolean(true);

        FhirService blockingService = new FhirService() {
            @Override
            public LoadedResource openFile(Path path) {
                parsedOnFxThread.set(Platform.isFxApplicationThread());
                parseStarted.countDown();
                try {
                    releaseParse.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return super.openSample(FhirService.SAMPLE_PATIENT);
            }
        };
        AtomicReference<Harness> harnessRef = new AtomicReference<>();
        try {
            // If openPath were synchronous this call would block the FX thread until the
            // five-second await inside openFile timed out.
            runOnFxThread(() -> {
                Harness harness = new Harness(blockingService);
                harnessRef.set(harness);
                harness.session.openPath(Paths.get("ignored-large.json"));
            });
            Harness harness = harnessRef.get();
            assertTrue(parseStarted.await(5, TimeUnit.SECONDS), "the load must start");
            assertFalse(parsedOnFxThread.get(),
                    "file parsing must run off the JavaFX thread");

            // While the load is still blocked, the FX thread must still run work.
            AtomicBoolean pinged = new AtomicBoolean(false);
            runOnFxThread(() -> pinged.set(true));
            assertTrue(pinged.get(), "the window must stay responsive while a file loads");

            runOnFxThread(() -> assertTrue(harness.session.loaded() == null,
                    "nothing may be shown before the background load finishes"));
        } finally {
            releaseParse.countDown();
        }

        Harness harness = harnessRef.get();
        waitUntil(harness, () -> harness.session.loaded() != null
                && harness.tree.isRenderingComplete()
                && harness.pretty.isRenderingComplete());
        runOnFxThread(() -> {
            assertEquals("Patient", harness.session.resource().fhirType());
            assertNotNull(harness.tree.getRoot(), "the loaded resource must be shown in the tree");
        });
    }

    @Test
    @DisplayName("A large Bundle file loads and renders in parts without freezing the window")
    void largeFileLoadsAndRenders(@TempDir Path tempDir) throws Exception {
        int entryCount = 600;
        Path file = tempDir.resolve("large-bundle.json");
        Files.writeString(file, largeBundle(entryCount));

        AtomicReference<Harness> harnessRef = new AtomicReference<>();
        runOnFxThread(() -> {
            Harness created = new Harness(new FhirService());
            harnessRef.set(created);
            created.session.openPath(file);
        });
        Harness harness = harnessRef.get();

        waitUntil(harness, () -> harness.session.loaded() != null
                && harness.tree.isRenderingComplete()
                && harness.pretty.isRenderingComplete());

        runOnFxThread(() -> {
            assertEquals("Bundle", harness.session.resource().fhirType(),
                    "the large Bundle must be loaded");
            assertNotNull(harness.tree.getRoot(), "the tree must be shown");
            assertTrue(harness.tree.getRoot().getChildren().size() > 0,
                    "the tree must have rendered its nodes");
            assertEquals(entryCount, harness.pretty.renderedTopLevelSections(),
                    "every Bundle entry must be rendered in the Pretty View");
            assertTrue(harness.json.getText().contains("large-bundle"),
                    "the JSON tab must show the loaded Bundle");
        });
    }

    /** A JSON Bundle with the requested number of small Patient entries. */
    private static String largeBundle(int entries) {
        StringBuilder json = new StringBuilder();
        json.append("{\"resourceType\":\"Bundle\",\"id\":\"large-bundle\",\"type\":\"collection\",\"entry\":[");
        for (int index = 0; index < entries; index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append("{\"resource\":{\"resourceType\":\"Patient\",\"id\":\"p").append(index)
                    .append("\",\"name\":[{\"family\":\"Family").append(index)
                    .append("\",\"given\":[\"Given").append(index)
                    .append("\"]}],\"gender\":\"female\",\"birthDate\":\"1980-01-01\"}}");
        }
        json.append("]}");
        return json.toString();
    }

    private static void waitUntil(Harness harness, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            AtomicBoolean met = new AtomicBoolean(false);
            runOnFxThread(() -> met.set(condition.getAsBoolean()));
            if (met.get()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("timed out waiting for the background load and render");
    }

    /** A real DocumentSession over real views. */
    private static final class Harness {

        private final FhirService fhirService;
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

        Harness(FhirService fhirService) {
            this.fhirService = fhirService;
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
