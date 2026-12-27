package com.spiraleyes.fhirviewer;

import java.io.IOException;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.spiraleyes.fhirviewer.server.smart.SmartLaunchLink;
import com.spiraleyes.fhirviewer.ui.MainWindow;
import com.spiraleyes.fhirviewer.ui.ThemeManager;

import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/**
 * Application entry point.
 *
 * <p>Creates the JavaFX window and hands over to {@link MainWindow}. All FHIR work
 * happens behind <code>com.spiraleyes.fhirviewer.service.FhirService</code>.</p>
 *
 * <p>An optional first command line argument names a FHIR file to open at startup,
 * which also makes the application usable from a file association.</p>
 */
public class Main extends Application {

    private static final double INITIAL_WIDTH = 1180;
    private static final double INITIAL_HEIGHT = 760;
    private static final double MINIMUM_WIDTH = 860;
    private static final double MINIMUM_HEIGHT = 520;

    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    /** Listens for launch links forwarded by a later process; closed when the app stops. */
    private SingleInstance singleInstance;

    /** Requests that arrived before the window was ready, kept in arrival order. */
    private final StartupForwarding startupForwarding = new StartupForwarding();
    private volatile MainWindow readyWindow;
    private volatile Stage readyStage;

    /** When this application object was created, for the startup timing log. */
    private final long processStartNanos = System.nanoTime();
    private long initStartNanos;
    private long initEndNanos;

    @Override
    public void init() {
        // Take the listener before the window is built. A second start during the (slow)
        // window build then queues its request here instead of timing out and opening a
        // second window while this process still owns the lock.
        initStartNanos = System.nanoTime();
        try {
            SingleInstance.start(this::onForwarded).ifPresent(listener -> singleInstance = listener);
        } catch (IOException | RuntimeException unavailable) {
            LOGGER.warn("New starts will open a new window: {}", unavailable.getMessage());
        } finally {
            initEndNanos = System.nanoTime();
        }
    }

    @Override
    public void start(Stage stage) {
        // Show the window at once with a small loading view. The real content needs several
        // seconds to build and style, so build it after the first frame has been drawn.
        ThemeManager.Theme startupTheme = ThemeManager.Theme.fromName(new AppPreferences().theme());
        Scene scene = new Scene(loadingRoot(startupTheme), INITIAL_WIDTH, INITIAL_HEIGHT);
        stage.setTitle("FHIR Resource Viewer");
        applyWindowIcon(stage);
        stage.setScene(scene);
        stage.setMinWidth(MINIMUM_WIDTH);
        stage.setMinHeight(MINIMUM_HEIGHT);
        long showStart = System.nanoTime();
        stage.show();
        long showMillis = millisSince(showStart);
        LOGGER.info("Window shown in {} ms", millisSince(processStartNanos));

        // Wait for two pulses so the loading window paints before the build blocks the FX thread.
        AnimationTimer firstFrame = new AnimationTimer() {
            private int frames;

            @Override
            public void handle(long now) {
                if (frames++ == 0) {
                    LOGGER.info("Window first frame in {} ms", millisSince(processStartNanos));
                }
                if (frames < 2) {
                    return;
                }
                stop();
                Platform.runLater(() -> buildMainWindow(stage, scene, showMillis));
            }
        };
        firstFrame.start();
    }

    /**
     * A cheap view that can be shown before the main window content exists. It uses the
     * colours of the saved theme inline, so the loading window already matches the theme
     * and a dark theme does not flash light at startup.
     */
    static Parent loadingRoot(ThemeManager.Theme theme) {
        Label title = new Label("FHIR Viewer");
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: "
                + theme.getTextColor() + ";");
        Label loading = new Label("Loading...");
        loading.setStyle("-fx-font-size: 14px; -fx-text-fill: " + theme.getMutedTextColor() + ";");
        VBox root = new VBox(10, title, loading);
        root.setAlignment(Pos.CENTER);
        root.setStyle("-fx-background-color: " + theme.getBackgroundColor() + ";");
        return root;
    }

    private void buildMainWindow(Stage stage, Scene scene, long showMillis) {
        // The window opens the previous session's workspace itself: it owns the workspace,
        // and the service once created here was discarded before the window was built, so
        // nothing it restored was ever visible.
        long buildStart = System.nanoTime();
        MainWindow mainWindow = new MainWindow(stage, getHostServices());
        long buildMillis = millisSince(buildStart);

        scene.setRoot(mainWindow.getRoot());
        long stylingStart = System.nanoTime();
        mainWindow.applyStartupTheme();
        scene.getRoot().applyCss();
        long stylingMillis = millisSince(stylingStart);
        long layoutStart = System.nanoTime();
        scene.getRoot().layout();
        long layoutMillis = millisSince(layoutStart);

        readyWindow = mainWindow;
        readyStage = stage;
        List<SingleInstance.Request> waiting = startupForwarding.markReady();
        openRequestedResource(mainWindow);
        for (SingleInstance.Request request : waiting) {
            Platform.runLater(() -> showForwarded(request));
        }
        LOGGER.info("Window ready in {} ms (listener init {} ms, build {} ms)",
                millisSince(processStartNanos),
                (initEndNanos - initStartNanos) / 1_000_000L,
                buildMillis + stylingMillis + layoutMillis + showMillis);
        LOGGER.info("Startup phases: engine {} ms, tree {} ms, styling {} ms, layout {} ms, first show {} ms",
                mainWindow.startupEngineMillis(), mainWindow.startupTreeMillis(),
                stylingMillis, layoutMillis, showMillis);
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    /** Called on the listener thread; hands the request to the window once it exists. */
    private void onForwarded(SingleInstance.Request request) {
        if (!startupForwarding.accept(request)) {
            return;
        }
        Platform.runLater(() -> showForwarded(request));
    }

    private void showForwarded(SingleInstance.Request request) {
        MainWindow window = readyWindow;
        Stage stage = readyStage;
        if (window == null || stage == null) {
            return;
        }
        stage.setIconified(false);
        stage.toFront();
        stage.requestFocus();
        window.openForwarded(request);
    }

    @Override
    public void stop() {
        if (singleInstance != null) {
            singleInstance.close();
            singleInstance = null;
        }
    }

    /** The upper-left window icon, exported from FHIRViewer.ico (JavaFX cannot read .ico). */
    private void applyWindowIcon(Stage stage) {
        try (java.io.InputStream in = Main.class.getResourceAsStream("/FHIRViewer-icon-64.png")) {
            if (in != null) {
                stage.getIcons().add(new Image(in));
            }
        } catch (java.io.IOException | RuntimeException ignored) {
            // Branding is a nicety; a missing icon must never stop startup.
        }
    }

    /**
     * Opens the file or EHR launch link named on the command line, if one was supplied.
     *
     * <p>An operating-system URL handler starts the application with the link as its
     * argument. A {@code fhirviewer://} link goes to the SMART Launch Workbench; any other
     * argument is still treated as a FHIR file to open.</p>
     */
    private void openRequestedResource(MainWindow mainWindow) {
        List<String> arguments = getParameters().getRaw();
        for (String argument : arguments) {
            if (argument == null || argument.isBlank()) {
                continue;
            }
            if (SmartLaunchLink.looksLike(argument)) {
                mainWindow.openSmartLaunchOnStartup(argument.trim());
                return;
            }
            mainWindow.openOnStartup(argument);
            return;
        }
    }

    /**
     * Starts the application when JavaFX runs {@link Main} from the module path.
     * Forwarding to a running window lives in {@link Launcher} only.
     */
    public static void main(String[] args) {
        Launcher.main(args);
    }
}
