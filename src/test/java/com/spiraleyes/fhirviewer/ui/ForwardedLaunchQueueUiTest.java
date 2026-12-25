package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.SingleInstance.Request;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

/**
 * Checks on the real JavaFX toolkit that a showing dialog is seen as a dialog and that a
 * forwarded request waits for it to close before opening. Skipped when no display is
 * available.
 */
class ForwardedLaunchQueueUiTest {

    private static final Request LAUNCH =
            Request.launch("fhirviewer://launch?iss=https%3A%2F%2Fehr.example%2Ffhir&launch=queued");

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
    @DisplayName("A showing dialog is detected, and a forwarded launch link opens after it closes")
    void forwardedLinkWaitsForAlertToClose() throws Exception {
        runOnFxThread(() -> {
            Stage owner = new Stage();
            owner.setScene(new Scene(new StackPane(), 200, 100));
            owner.show();
            try {
                assertFalse(DialogWindows.isDialogShowing(owner),
                        "the main window alone is not a dialog");

                List<Request> opened = new ArrayList<>();
                ForwardedRequestQueue queue =
                        new ForwardedRequestQueue(() -> DialogWindows.isDialogShowing(owner),
                                opened::add);

                Alert alert = new Alert(Alert.AlertType.INFORMATION);
                alert.initOwner(owner);
                alert.setHeaderText(null);
                alert.setContentText("Already open");
                alert.show();
                try {
                    assertTrue(DialogWindows.isDialogShowing(owner),
                            "a showing Alert must count as a dialog");
                    assertEquals(ForwardedRequestQueue.Outcome.QUEUED, queue.offer(LAUNCH));
                    assertTrue(opened.isEmpty(),
                            "the launch must wait while the Alert is showing");
                } finally {
                    alert.close();
                }

                assertFalse(DialogWindows.isDialogShowing(owner));
                assertEquals(Optional.of(LAUNCH), queue.drainIfIdle());
                assertEquals(List.of(LAUNCH), opened,
                        "the queued launch must open once the dialog is gone");
            } finally {
                owner.close();
            }
        });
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
