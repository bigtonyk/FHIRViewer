package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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

import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceEditorService;
import com.spiraleyes.fhirviewer.service.SourceEditorService;

import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.input.DataFormat;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;

/**
 * Shows that a file dropped on a node opens through the real document session, and that a
 * drop with no readable file opens nothing and reports why.
 *
 * <p>A real JavaFX {@link Dragboard} cannot be built from public API, so the test builds one
 * over a small in-memory clipboard that holds the dropped files. Skipped automatically when
 * no display is available, like the other UI tests.</p>
 */
class FileDropUiTest {

    private static final String PATIENT = "{ \"resourceType\": \"Patient\", \"id\": \"drop-patient\","
            + " \"name\": [ { \"family\": \"Dropped\" } ] }";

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
    @DisplayName("Dropping a FHIR file on the window opens it")
    void droppedFileOpens(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("dropped-patient.json");
        Files.writeString(file, PATIENT);

        AtomicReference<Harness> harnessRef = new AtomicReference<>();
        runOnFxThread(() -> {
            Harness harness = new Harness();
            harnessRef.set(harness);
            Pane target = new Pane();
            FileDropTarget.install(target, harness.session::openPath, message -> { });
            assertNotNull(target.getOnDragOver(), "drag over must be handled");
            assertNotNull(target.getOnDragDropped(), "drop must be handled");

            DragEvent drop = dropEvent(target, List.of(file.toFile()));
            Event.fireEvent(target, drop);
        });
        Harness harness = harnessRef.get();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            AtomicBoolean loaded = new AtomicBoolean(false);
            runOnFxThread(() -> loaded.set(harness.session.loaded() != null
                    && harness.tree.isRenderingComplete()
                    && harness.pretty.isRenderingComplete()));
            if (loaded.get()) {
                break;
            }
            Thread.sleep(20);
        }

        runOnFxThread(() -> {
            assertEquals("Patient", harness.session.resource().fhirType(),
                    "the dropped file must be loaded");
            assertEquals(file.toAbsolutePath(), harness.session.loaded().getSourcePath().toAbsolutePath(),
                    "the opened document must come from the dropped file");
            assertNotNull(harness.tree.getRoot(), "the dropped resource must be shown in the tree");
            assertTrue(harness.json.getText().contains("drop-patient"),
                    "the JSON tab must show the dropped resource");
        });
    }

    @Test
    @DisplayName("A drop with no readable file opens nothing and says what to drop")
    void droppedFolderIsRejected(@TempDir Path tempDir) throws Exception {
        AtomicReference<List<Path>> opened = new AtomicReference<>();
        AtomicReference<List<String>> rejected = new AtomicReference<>();
        runOnFxThread(() -> {
            List<Path> openPaths = new ArrayList<>();
            List<String> messages = new ArrayList<>();
            Pane target = new Pane();
            FileDropTarget.install(target, openPaths::add, messages::add);
            Event.fireEvent(target, dropEvent(target, List.of(tempDir.toFile())));
            opened.set(openPaths);
            rejected.set(messages);
        });

        assertTrue(opened.get().isEmpty(), "a dropped folder must not be opened as a resource");
        assertEquals(List.of(FileDropTarget.NOT_A_FILE), rejected.get(),
                "the status must tell the user to drop a file");
    }

    /** Builds a DRAG_DROPPED event carrying the given files. Call on the FX thread. */
    private static DragEvent dropEvent(Pane target, List<File> files) {
        return new DragEvent(DragEvent.DRAG_DROPPED, boardWith(files),
                10, 10, 10, 10, TransferMode.COPY, target, target, null);
    }

    /** A real Dragboard over an in-memory clipboard that holds only the given files. */
    private static Dragboard boardWith(List<File> files) {
        try {
            return newBoard(files);
        } catch (ReflectiveOperationException problem) {
            throw new IllegalStateException("could not build a test dragboard", problem);
        }
    }

    private static Dragboard newBoard(List<File> files) throws ReflectiveOperationException {
        Class<?> tkClipboard = Class.forName("com.sun.javafx.tk.TKClipboard");
        Object peer = Proxy.newProxyInstance(tkClipboard.getClassLoader(),
                new Class<?>[] {tkClipboard}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getContent":
                            return DataFormat.FILES.equals(args[0]) ? files : null;
                        case "hasContent":
                            return DataFormat.FILES.equals(args[0]) && files != null && !files.isEmpty();
                        case "getContentTypes":
                            return files == null || files.isEmpty()
                                    ? Set.of() : Set.of(DataFormat.FILES);
                        case "getTransferModes":
                            return Set.of(TransferMode.COPY);
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
        Constructor<Dragboard> constructor = Dragboard.class.getDeclaredConstructor(tkClipboard);
        constructor.setAccessible(true);
        return constructor.newInstance(peer);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == int.class) {
            return 0;
        }
        return null;
    }

    /** A real DocumentSession over real views. */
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
