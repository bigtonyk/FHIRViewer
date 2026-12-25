package com.spiraleyes.fhirviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.SingleInstance.Request;
import com.spiraleyes.fhirviewer.SingleInstance.RequestKind;

/**
 * Checks the startup handoff between the listener and the window: a request that arrives
 * before the window is ready waits in arrival order, and a request after readiness passes
 * straight through.
 */
class StartupForwardingTest {

    private static final String LINK =
            "fhirviewer://launch?iss=https%3A%2F%2Fehr.example%2Ffhir&launch=startup";

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Requests received before the window is ready wait in arrival order")
    void listenerQueuesRequestsUntilTheWindowIsReady() throws Exception {
        Path instanceFile = tempDir.resolve("instance");
        Path file = tempDir.resolve("patient.json");
        Files.writeString(file, "{}");
        StartupForwarding forwarding = new StartupForwarding();
        List<Request> deliveredAfterReady = new ArrayList<>();
        try (SingleInstance running = SingleInstance.start(instanceFile, request -> {
            if (forwarding.accept(request)) {
                deliveredAfterReady.add(request);
            }
        }).orElseThrow()) {
            assertTrue(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {file.toString()}), "the first process must forward the file");
            assertTrue(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {LINK}), "the first process must forward the launch link");
            assertTrue(deliveredAfterReady.isEmpty(),
                    "nothing may be delivered before the window is ready");

            List<Request> waiting = forwarding.markReady();
            assertEquals(2, waiting.size(), "both early requests must be kept");
            assertEquals(RequestKind.FILE, waiting.get(0).kind(), "the file arrived first");
            assertEquals(file.toAbsolutePath().normalize().toString(), waiting.get(0).value());
            assertEquals(Request.launch(LINK), waiting.get(1), "the link arrived second");

            assertTrue(SingleInstance.sendToRunning(instanceFile,
                    Request.file(file.toAbsolutePath().normalize().toString())));
            assertEquals(1, deliveredAfterReady.size(),
                    "a request after readiness must pass straight through");
        }
    }

    @Test
    @DisplayName("A request after readiness passes straight through without waiting")
    void requestAfterReadyPassesStraightThrough() {
        StartupForwarding forwarding = new StartupForwarding();
        assertTrue(forwarding.markReady().isEmpty());

        Request link = Request.launch(LINK);
        assertTrue(forwarding.accept(link));
    }

    @Test
    @DisplayName("An early request is not lost when the window becomes ready")
    void earlyRequestIsNotLost() {
        StartupForwarding forwarding = new StartupForwarding();
        Request file = Request.file("C:\\data\\patient.json");

        assertFalse(forwarding.accept(file));
        assertEquals(List.of(file), forwarding.markReady());
        assertTrue(forwarding.markReady().isEmpty(), "a queued request is returned only once");
    }
}
