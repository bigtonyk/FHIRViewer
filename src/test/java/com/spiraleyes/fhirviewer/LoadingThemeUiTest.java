package com.spiraleyes.fhirviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.prefs.Preferences;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.ui.ThemeManager.Theme;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

/**
 * Checks that the early loading screen paints with the colours of the saved theme, so a
 * dark theme does not flash a light window at startup.
 */
class LoadingThemeUiTest {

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
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "No display available for the JavaFX toolkit.");
        Assumptions.assumeTrue(TOOLKIT_FAILURE.get() == null,
                "The JavaFX toolkit did not start: " + TOOLKIT_FAILURE.get());
    }

    @Test
    @DisplayName("The loading screen paints with the colours of the given theme")
    void loadingScreenUsesThemeColours() throws Exception {
        for (Theme theme : Theme.values()) {
            runOnFxThread(() -> {
                VBox root = (VBox) Main.loadingRoot(theme);
                assertTrue(root.getStyle().contains(theme.getBackgroundColor()),
                        theme + " loading background: " + root.getStyle());
                Label title = (Label) root.getChildren().get(0);
                Label loading = (Label) root.getChildren().get(1);
                assertTrue(title.getStyle().contains(theme.getTextColor()),
                        theme + " title colour: " + title.getStyle());
                assertTrue(loading.getStyle().contains(theme.getMutedTextColor()),
                        theme + " loading text colour: " + loading.getStyle());
            });
        }
        // A dark theme must never show the light background of the default theme.
        runOnFxThread(() -> {
            VBox dark = (VBox) Main.loadingRoot(Theme.DRACULA);
            VBox light = (VBox) Main.loadingRoot(Theme.PRIMER_LIGHT);
            assertTrue(!dark.getStyle().contains(Theme.PRIMER_LIGHT.getBackgroundColor()),
                    "Dracula loading screen must not use the light background");
            assertTrue(!dark.getStyle().equals(light.getStyle()));
        });
    }

    @Test
    @DisplayName("The saved theme decides the loading colours at startup")
    void savedThemeDrivesLoadingScreen() throws Exception {
        Preferences node = Preferences.userRoot().node(
                "com/spiraleyes/fhirviewer/test-" + UUID.randomUUID());
        try {
            AppPreferences preferences = new AppPreferences(node);
            assertEquals(Theme.PRIMER_LIGHT, Theme.fromName(preferences.theme()),
                    "an empty store must give the light default");

            preferences.setTheme(Theme.NORD_DARK.name());
            Theme startupTheme = Theme.fromName(preferences.theme());
            assertEquals(Theme.NORD_DARK, startupTheme);
            runOnFxThread(() -> {
                VBox root = (VBox) Main.loadingRoot(startupTheme);
                assertTrue(root.getStyle().contains(Theme.NORD_DARK.getBackgroundColor()),
                        "saved dark theme must colour the loading screen: " + root.getStyle());
            });
        } finally {
            node.removeNode();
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
