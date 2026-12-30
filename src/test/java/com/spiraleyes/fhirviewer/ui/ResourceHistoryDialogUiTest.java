package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.server.AnonymousServerAuthentication;
import com.spiraleyes.fhirviewer.server.FhirServerPluginRegistry;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.server.StandardFhirRestPlugin;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.ChangeKind;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javafx.application.Platform;

/**
 * Drives the version history dialog on a real JavaFX toolkit against a local stub server.
 * Checks version ordering, version selection, a deleted version, the field diff table, and
 * the capability message when history is not advertised.
 */
class ResourceHistoryDialogUiTest {

    private static final String PATIENT_V3 = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"meta\": { \"versionId\": \"3\", \"lastUpdated\": \"2024-03-01T10:00:00Z\" },"
            + " \"active\": true, \"name\": [ { \"family\": \"New\" } ] }";
    private static final String PATIENT_V2 = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"meta\": { \"versionId\": \"2\", \"lastUpdated\": \"2024-02-01T10:00:00Z\" },"
            + " \"birthDate\": \"1980-01-01\", \"name\": [ { \"family\": \"Old\" } ] }";

    private static final String HISTORY_JSON = "{ \"resourceType\": \"Bundle\","
            + " \"type\": \"history\", \"entry\": ["
            + " { \"resource\": " + PATIENT_V3 + ","
            + "   \"request\": { \"method\": \"PUT\", \"url\": \"Patient/p1\" },"
            + "   \"response\": { \"status\": \"200\" } },"
            + " { \"resource\": " + PATIENT_V2 + ","
            + "   \"request\": { \"method\": \"PUT\", \"url\": \"Patient/p1\" },"
            + "   \"response\": { \"status\": \"200\" } },"
            + " { \"request\": { \"method\": \"DELETE\", \"url\": \"Patient/p1/_history/1\" },"
            + "   \"response\": { \"status\": \"204\", \"lastModified\": \"2024-01-15T09:00:00Z\" } }"
            + " ] }";

    private static final String PAGE_ONE_JSON = "{ \"resourceType\": \"Bundle\","
            + " \"type\": \"history\", \"link\": [ { \"relation\": \"next\","
            + " \"url\": \"NEXT_URL\" } ], \"entry\": ["
            + " { \"resource\": " + PATIENT_V3 + ","
            + "   \"request\": { \"method\": \"PUT\", \"url\": \"Patient/p1\" },"
            + "   \"response\": { \"status\": \"200\" } },"
            + " { \"resource\": " + PATIENT_V2 + ","
            + "   \"request\": { \"method\": \"PUT\", \"url\": \"Patient/p1\" },"
            + "   \"response\": { \"status\": \"200\" } }"
            + " ] }";

    private static final String PAGE_TWO_JSON = "{ \"resourceType\": \"Bundle\","
            + " \"type\": \"history\", \"entry\": ["
            + " { \"request\": { \"method\": \"DELETE\", \"url\": \"Patient/p1/_history/1\" },"
            + "   \"response\": { \"status\": \"204\", \"lastModified\": \"2024-01-15T09:00:00Z\" } }"
            + " ] }";

    private static final String HISTORY_CAPABILITIES = "{ \"resourceType\": \"CapabilityStatement\","
            + " \"status\": \"active\", \"date\": \"2024-01-01\", \"kind\": \"instance\","
            + " \"fhirVersion\": \"4.0.1\", \"format\": [ \"json\" ], \"rest\": [ {"
            + " \"mode\": \"server\", \"resource\": [ { \"type\": \"Patient\", \"interaction\": ["
            + " { \"code\": \"read\" }, { \"code\": \"search-type\" },"
            + " { \"code\": \"history-instance\" } ] } ] } ] }";

    private static final String READ_ONLY_CAPABILITIES = "{ \"resourceType\": \"CapabilityStatement\","
            + " \"status\": \"active\", \"date\": \"2024-01-01\", \"kind\": \"instance\","
            + " \"fhirVersion\": \"4.0.1\", \"format\": [ \"json\" ], \"rest\": [ {"
            + " \"mode\": \"server\", \"resource\": [ { \"type\": \"Patient\", \"interaction\": ["
            + " { \"code\": \"read\" }, { \"code\": \"search-type\" } ] } ] } ] }";

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

    private HttpServer server;
    private FhirServerService service;
    private ServerDefinition definition;
    private ServerOrigin origin;
    private final List<String> requestedPaths = Collections.synchronizedList(new ArrayList<>());
    private volatile String metadata = HISTORY_CAPABILITIES;
    private volatile boolean failVersionTwo;
    private volatile boolean paged;
    private String baseUrl;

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
    void setUp() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "No display available for the JavaFX toolkit.");
        org.junit.jupiter.api.Assumptions.assumeTrue(TOOLKIT_FAILURE.get() == null,
                "The JavaFX toolkit did not start: " + TOOLKIT_FAILURE.get());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());
        service = new FhirServerService(registry);
        definition = ServerDefinition.named("Canned", baseUrl).build();
        origin = ServerOrigin.of(StandardFhirRestPlugin.PLUGIN_ID, baseUrl, "Patient", "p1", "3");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("The history dialog lists versions, shows a version, diffs it and handles deletion")
    void listsSelectsAndDiffsVersions() throws Exception {
        ResourceHistoryDialog dialog = showDialog();
        try {
            awaitFx(() -> dialog.versionList().getItems().size() == 3
                    && dialog.diffTable().getItems().size() >= 2);

            runOnFxThread(() -> {
                assertEquals("3", dialog.versionList().getItems().get(0).versionId(),
                        "history is listed newest first");
                assertEquals("2", dialog.versionList().getItems().get(1).versionId());
                assertEquals("1", dialog.versionList().getItems().get(2).versionId());
                assertTrue(dialog.versionList().getItems().get(2).deleted());
                assertEquals("3", dialog.newerBox().getValue().versionId());
                assertEquals("2", dialog.olderBox().getValue().versionId(),
                        "the previous version is preselected for comparison");
                List<FieldChange> rows = new ArrayList<>(dialog.diffTable().getItems());
                assertTrue(rows.contains(new FieldChange("Patient.name[0].family",
                        ChangeKind.CHANGED, "Old", "New")), "rows: " + rows);
                assertTrue(rows.contains(new FieldChange("Patient.active",
                        ChangeKind.ADDED, "", "true")), "rows: " + rows);
                assertTrue(rows.contains(new FieldChange("Patient.birthDate",
                        ChangeKind.REMOVED, "1980-01-01", "")), "rows: " + rows);
                assertTrue(dialog.previewArea().getText().contains("New"),
                        "the selected version is shown read-only");
                assertFalse(dialog.previewArea().isEditable(),
                        "the preview must never be editable");
            });

            runOnFxThread(() -> dialog.versionList().getSelectionModel().select(2));
            awaitFx(() -> dialog.previewArea().getText().contains("was deleted"));
            runOnFxThread(() -> {
                assertTrue(dialog.previewArea().getText().contains("DELETE"));
                assertTrue(dialog.previewArea().getText().contains("2024-01-15T09:00:00Z"));
                assertTrue(dialog.diffTable().getItems().isEmpty(),
                        "a deleted version has no resource to compare");
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("History loads even when the server does not advertise vread separately")
    void historyWithoutVreadCapabilityStillLoads() throws Exception {
        ResourceHistoryDialog dialog = showDialog();
        try {
            awaitFx(() -> dialog.versionList().getItems().size() == 3
                    && !dialog.statusLabel().getText().contains("Comparing"));
            runOnFxThread(() -> {
                assertFalse(dialog.statusLabel().getText().contains("not available"),
                        "status: " + dialog.statusLabel().getText());
                assertTrue(dialog.diffTable().getItems().size() >= 2,
                        "the versions and their diff still load without a separate vread capability");
            });
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("Load more appends the next history page from the server's next link")
    void loadMoreAppendsNextPageFromServerLink() throws Exception {
        paged = true;
        ResourceHistoryDialog dialog = showDialog();
        try {
            awaitFx(() -> dialog.versionList().getItems().size() == 2
                    && dialog.diffTable().getItems().size() >= 2);
            runOnFxThread(() -> {
                assertFalse(dialog.loadMoreButton().isDisabled(),
                        "a next link must make Load more available");
                assertTrue(dialog.versionList().getItems().get(0).toString().contains("3"),
                        "the first page is shown newest first");
            });

            runOnFxThread(() -> dialog.loadMoreButton().fire());
            awaitFx(() -> dialog.versionList().getItems().size() == 3);

            runOnFxThread(() -> {
                assertEquals("3", dialog.versionList().getItems().get(0).versionId(),
                        "the first page stays at the top");
                assertEquals("2", dialog.versionList().getItems().get(1).versionId());
                assertEquals("1", dialog.versionList().getItems().get(2).versionId(),
                        "the next page is appended after the first page");
                assertTrue(dialog.versionList().getItems().get(2).deleted());
                assertTrue(dialog.loadMoreButton().isDisabled(),
                        "no next link remains after the last page");
                assertEquals("3", dialog.versionList().getSelectionModel()
                        .getSelectedItem().versionId(),
                        "loading more must keep the open version selected");
                assertFalse(dialog.diffTable().getItems().isEmpty(),
                        "loading more must keep the open diff");
            });
            assertTrue(requestedPaths.stream().anyMatch(path -> path.endsWith("/_history")),
                    "the first page is fetched from the history endpoint: " + requestedPaths);
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("A failed version read shows its own error in the preview")
    void failedVersionReadShowsItsOwnError() throws Exception {
        failVersionTwo = true;
        ResourceHistoryDialog dialog = showDialog();
        try {
            awaitFx(() -> dialog.versionList().getItems().size() == 3);
            runOnFxThread(() -> dialog.versionList().getSelectionModel().select(1));
            awaitFx(() -> dialog.previewArea().getText().contains("Could not load version 2"));
            runOnFxThread(() -> assertTrue(dialog.previewArea().getText().contains("no such version"),
                    "preview: " + dialog.previewArea().getText()));
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    @Test
    @DisplayName("A server that does not advertise history gets a clear message and no history call")
    void unsupportedCapabilityShowsMessageWithoutHistoryRequest() throws Exception {
        metadata = READ_ONLY_CAPABILITIES;
        ResourceHistoryDialog dialog = showDialog();
        try {
            awaitFx(() -> dialog.statusLabel().getText().contains("not available"));
            runOnFxThread(() -> {
                assertTrue(dialog.versionList().getItems().isEmpty());
                assertTrue(dialog.statusLabel().getText().contains("does not list history"),
                        "status: " + dialog.statusLabel().getText());
            });
            assertTrue(requestedPaths.stream().noneMatch(path -> path.endsWith("/_history")),
                    "no history request may be sent when capabilities refuse it: " + requestedPaths);
        } finally {
            runOnFxThread(dialog::close);
        }
    }

    private ResourceHistoryDialog showDialog() throws Exception {
        AtomicReference<ResourceHistoryDialog> holder = new AtomicReference<>();
        runOnFxThread(() -> {
            ResourceHistoryDialog dialog = new ResourceHistoryDialog(service, definition, origin);
            holder.set(dialog);
            dialog.show();
        });
        return holder.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        requestedPaths.add(path);
        String body;
        int status = 200;
        if (path.endsWith("/metadata")) {
            body = metadata;
        } else if (path.endsWith("/Patient/p1/_history")) {
            if (paged) {
                String query = exchange.getRequestURI().getRawQuery();
                body = query != null && query.contains("page=2")
                        ? PAGE_TWO_JSON
                        : PAGE_ONE_JSON.replace("NEXT_URL", baseUrl + "/Patient/p1/_history?page=2");
            } else {
                body = HISTORY_JSON;
            }
        } else if (path.endsWith("/Patient/p1/_history/3")) {
            body = PATIENT_V3;
        } else if (path.endsWith("/Patient/p1/_history/2") && !failVersionTwo) {
            body = PATIENT_V2;
        } else {
            status = 404;
            body = "{ \"resourceType\": \"OperationOutcome\", \"issue\": [ { \"severity\": \"error\","
                    + " \"diagnostics\": \"no such version\" } ] }";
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
