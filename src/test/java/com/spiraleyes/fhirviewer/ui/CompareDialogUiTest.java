package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerPluginRegistry;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.server.StandardFhirRestPlugin;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.ChangeKind;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javafx.application.Platform;

/**
 * Drives the compare dialog on a real JavaFX toolkit: against another local file and
 * against the resource's copy on a local stub FHIR server. Checks the field rows and the
 * status line in each case, and that comparing with the same content reports no change.
 */
class CompareDialogUiTest {

    private static final String LOCAL_JSON = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"name\": [ { \"family\": \"Old\" } ], \"birthDate\": \"1980-01-01\" }";
    private static final String OTHER_JSON = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"name\": [ { \"family\": \"New\" } ], \"active\": true }";
    private static final String SERVER_JSON = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"name\": [ { \"family\": \"Server\" } ], \"gender\": \"female\" }";
    private static final String CAPABILITIES = "{ \"resourceType\": \"CapabilityStatement\","
            + " \"status\": \"active\", \"date\": \"2024-01-01\", \"kind\": \"instance\","
            + " \"fhirVersion\": \"4.0.1\", \"format\": [ \"json\" ], \"rest\": [ {"
            + " \"mode\": \"server\", \"resource\": [ { \"type\": \"Patient\", \"interaction\": ["
            + " { \"code\": \"read\" } ] } ] } ] }";

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

    private HttpServer server;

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

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("A local file compares field by field with the resource in the window")
    void comparesWithLocalFile(@TempDir Path tempDir) throws Exception {
        Path local = tempDir.resolve("local.json");
        Files.writeString(local, LOCAL_JSON);
        Path other = tempDir.resolve("other.json");
        Files.writeString(other, OTHER_JSON);

        FhirService fhirService = new FhirService();
        IBaseResource current = fhirService.openFile(local).getResource();
        CompareDialog dialog = showDialog(fhirService, new FhirServerService(new FhirServerPluginRegistry()),
                List.of(), null, current, "local.json", null);
        try {
            runOnFxThread(() -> {
                assertTrue(dialog.fileChoice().isSelected(), "the local file side starts selected");
                dialog.fileField().setText(other.toString());
                dialog.compareButton().fire();
            });
            awaitFx(() -> !dialog.diffTable().getItems().isEmpty());
            runOnFxThread(() -> {
                List<FieldChange> rows = new ArrayList<>(dialog.diffTable().getItems());
                assertTrue(rows.contains(new FieldChange("Patient.name[0].family",
                        ChangeKind.CHANGED, "Old", "New")), "rows: " + rows);
                assertTrue(rows.contains(new FieldChange("Patient.birthDate",
                        ChangeKind.REMOVED, "1980-01-01", "")), "rows: " + rows);
                assertTrue(rows.contains(new FieldChange("Patient.active",
                        ChangeKind.ADDED, "", "true")), "rows: " + rows);
                assertEquals(3, rows.size(), "rows: " + rows);
                assertTrue(dialog.statusLabel().getText().contains("3 fields differ"),
                        "status: " + dialog.statusLabel().getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("Comparing with identical content reports that no field differs")
    void identicalFileReportsNoDifference(@TempDir Path tempDir) throws Exception {
        Path local = tempDir.resolve("local.json");
        Files.writeString(local, LOCAL_JSON);
        Path copy = tempDir.resolve("copy.json");
        Files.writeString(copy, "{ \"resourceType\" : \"Patient\", \"id\" : \"p1\",\n"
                + "  \"name\" : [ { \"family\" : \"Old\" } ],\n"
                + "  \"birthDate\" : \"1980-01-01\"\n}");

        FhirService fhirService = new FhirService();
        IBaseResource current = fhirService.openFile(local).getResource();
        CompareDialog dialog = showDialog(fhirService, new FhirServerService(new FhirServerPluginRegistry()),
                List.of(), null, current, "local.json", null);
        try {
            runOnFxThread(() -> {
                dialog.fileField().setText(copy.toString());
                dialog.compareButton().fire();
            });
            awaitFx(() -> dialog.statusLabel().getText().contains("No field differs"));
            runOnFxThread(() -> {
                assertTrue(dialog.diffTable().getItems().isEmpty(),
                        "reformatted identical content must produce no rows");
                assertFalse(dialog.compareButton().isDisabled(),
                        "the button must be usable again after the comparison");
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("The dialog reads the server copy and lists field differences")
    void comparesWithServerCopy() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";

        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());
        FhirServerService serverService = new FhirServerService(registry);
        ServerDefinition definition = ServerDefinition.named("Canned", baseUrl).build();
        ServerOrigin origin = ServerOrigin.of(StandardFhirRestPlugin.PLUGIN_ID, baseUrl,
                "Patient", "p1", "1");

        FhirService fhirService = new FhirService();
        IBaseResource current = fhirService.openFile(writePatient()).getResource();
        CompareDialog dialog = showDialog(fhirService, serverService, List.of(definition), definition,
                current, "Patient/p1", origin);
        try {
            runOnFxThread(() -> {
                assertEquals(definition, dialog.serverBox().getValue(),
                        "the server the resource came from must be preselected");
                assertEquals("Patient", dialog.typeField().getText());
                assertEquals("p1", dialog.idField().getText());
                dialog.serverChoice().setSelected(true);
                assertTrue(dialog.fileField().isDisabled(),
                        "the local file field must be off on the server side");
                assertFalse(dialog.serverBox().isDisabled());
                dialog.compareButton().fire();
            });
            awaitFx(() -> !dialog.diffTable().getItems().isEmpty()
                    || !dialog.statusLabel().getText().startsWith("Comparing"));
            runOnFxThread(() -> {
                assertFalse(dialog.statusLabel().getText().startsWith("Could not compare"),
                        "status: " + dialog.statusLabel().getText());
                List<FieldChange> rows = new ArrayList<>(dialog.diffTable().getItems());
                assertTrue(rows.contains(new FieldChange("Patient.name[0].family",
                        ChangeKind.CHANGED, "Old", "Server")), "rows: " + rows + " status: "
                        + dialog.statusLabel().getText());
                assertTrue(rows.contains(new FieldChange("Patient.birthDate",
                        ChangeKind.REMOVED, "1980-01-01", "")), "rows: " + rows);
                assertTrue(rows.contains(new FieldChange("Patient.gender",
                        ChangeKind.ADDED, "", "female")), "rows: " + rows);
                assertEquals(3, rows.size(), "rows: " + rows);
                assertTrue(dialog.statusLabel().getText().contains("Patient/p1 on Canned"),
                        "the status must name the server copy: " + dialog.statusLabel().getText());
                assertTrue(dialog.statusLabel().getText().contains("3 fields differ"),
                        "status: " + dialog.statusLabel().getText());
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    private static Path writePatient() throws IOException {
        Path file = Files.createTempFile("compare-local-", ".json");
        file.toFile().deleteOnExit();
        Files.writeString(file, LOCAL_JSON);
        return file;
    }

    private CompareDialog showDialog(FhirService fhirService, FhirServerService serverService,
            List<? extends FhirServerConfiguration> servers, FhirServerConfiguration preselect,
            IBaseResource current, String label, ServerOrigin origin) throws Exception {
        AtomicReference<CompareDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            CompareDialog dialog = new CompareDialog(fhirService, serverService,
                    new ArrayList<FhirServerConfiguration>(servers), preselect, current, label,
                    origin);
            holder.set(dialog);
            dialog.show();
        });
        return holder.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String body;
        int status = 200;
        if (path.endsWith("/metadata")) {
            body = CAPABILITIES;
        } else if (path.endsWith("/Patient/p1")) {
            body = SERVER_JSON;
        } else {
            status = 404;
            body = "{ \"resourceType\": \"OperationOutcome\", \"issue\": [ { \"severity\": \"error\","
                    + " \"diagnostics\": \"no such resource\" } ] }";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/fhir+json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void awaitFx(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            boolean[] met = {false};
            runOnFxThread(() -> met[0] = condition.getAsBoolean());
            if (met[0]) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The JavaFX condition did not become true in time.");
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
