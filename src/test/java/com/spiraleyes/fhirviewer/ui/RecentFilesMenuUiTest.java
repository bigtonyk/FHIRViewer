package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javafx.application.Platform;
import javafx.scene.control.MenuItem;

/**
 * Drives File &gt; Open Recent on a real JavaFX toolkit: an empty list shows a disabled
 * note, stored paths appear newest first as the item text, and choosing an item opens
 * that path.
 */
class RecentFilesMenuUiTest {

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
    @DisplayName("Open Recent shows a disabled note when there are no recent files")
    void emptyListShowsDisabledNote() throws Exception {
        runOnFxThread(() -> {
            RecentFilesMenu recent = new RecentFilesMenu();
            recent.refresh(List.of(), path -> { });
            assertEquals("Open Recent", recent.menu().getText());
            List<MenuItem> items = recent.menu().getItems();
            assertEquals(1, items.size());
            assertEquals("No recent files", items.get(0).getText());
            assertTrue(items.get(0).isDisable(), "the empty note must not be clickable");
        });
    }

    @Test
    @DisplayName("Open Recent lists paths newest first and opens the chosen path")
    void listsPathsAndOpensChosenFile() throws Exception {
        Path first = Path.of("C:/data/first.json");
        Path second = Path.of("C:/other/second.xml");
        AtomicReference<List<String>> labels = new AtomicReference<>();
        AtomicReference<List<Path>> opened = new AtomicReference<>();

        runOnFxThread(() -> {
            RecentFilesMenu recent = new RecentFilesMenu();
            List<Path> choices = new ArrayList<>();
            recent.refresh(List.of(first, second), choices::add);
            List<MenuItem> items = recent.menu().getItems();
            labels.set(items.stream().map(MenuItem::getText).toList());
            items.get(1).fire();
            opened.set(choices);
        });

        assertEquals(List.of(first.toString(), second.toString()), labels.get(),
                "each item must show the stored path, newest first");
        assertEquals(List.of(second), opened.get(),
                "choosing an item must pass its path to the open action");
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
        assertTrue(done.await(30, TimeUnit.SECONDS), "the JavaFX thread did not finish in time");
        Throwable problem = thrown.get();
        if (problem instanceof AssertionError assertion) {
            throw assertion;
        }
        if (problem != null) {
            throw new AssertionError("the JavaFX thread failed", problem);
        }
    }
}
