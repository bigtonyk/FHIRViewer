package com.spiraleyes.fhirviewer.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ca.uhn.fhir.context.FhirContext;

/**
 * Tests the standard REST plugin's history and version-read calls against a local canned
 * server. Covers Bundle parsing, paging, deleted versions and version-read failures.
 */
class ServerHistoryTest {

    private static final String PATIENT_V2 = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"meta\": { \"versionId\": \"2\", \"lastUpdated\": \"2024-02-01T10:00:00Z\" },"
            + " \"name\": [ { \"family\": \"New\" } ] }";
    private static final String PATIENT_V1 = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"meta\": { \"versionId\": \"1\", \"lastUpdated\": \"2024-01-01T10:00:00Z\" },"
            + " \"name\": [ { \"family\": \"Old\" } ] }";

    private static final String HISTORY_PAGE_ONE = "{ \"resourceType\": \"Bundle\","
            + " \"type\": \"history\", \"link\": [ { \"relation\": \"next\","
            + " \"url\": \"NEXT_URL\" } ], \"entry\": ["
            + " { \"resource\": " + PATIENT_V2 + ","
            + "   \"request\": { \"method\": \"PUT\", \"url\": \"Patient/p1\" },"
            + "   \"response\": { \"status\": \"200\" } },"
            + " { \"request\": { \"method\": \"DELETE\", \"url\": \"Patient/p1/_history/1\" },"
            + "   \"response\": { \"status\": \"204\", \"lastModified\": \"2024-01-15T09:00:00Z\" } }"
            + " ] }";

    private static final String HISTORY_PAGE_TWO = "{ \"resourceType\": \"Bundle\","
            + " \"type\": \"history\", \"entry\": [ {"
            + "   \"request\": { \"method\": \"POST\", \"url\": \"Patient/p1/_history/0\" },"
            + "   \"response\": { \"status\": \"201\" } } ] }";

    private HttpServer server;
    private String baseUrl;
    private StandardFhirRestPlugin plugin;
    private ServerDefinition definition;
    private ServerSession session;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    /** When set, the canned first page advertises this next link instead of the default. */
    private final AtomicReference<String> nextLink = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";
        plugin = new StandardFhirRestPlugin(FhirContext.forR4());
        definition = ServerDefinition.named("Canned", baseUrl).build();
        session = new ServerSession(definition, AnonymousServerAuthentication.INSTANCE);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("History parses resources and deleted entries, and keeps the server's next link")
    void historyParsesBundleAndDeletedEntry() throws Exception {
        ResourceHistoryPage page = plugin.history(session, "Patient", "p1");

        assertEquals(2, page.versions().size());
        ResourceVersion newest = page.versions().get(0);
        assertEquals("2", newest.versionId());
        assertEquals("2024-02-01T10:00:00Z", newest.lastUpdated());
        assertEquals("PUT", newest.method());
        assertFalse(newest.deleted());
        assertTrue(newest.created() == false);
        assertNotNull(newest.resource());

        ResourceVersion deleted = page.versions().get(1);
        assertEquals("1", deleted.versionId(), "version id comes from the request URL when no resource exists");
        assertEquals("DELETE", deleted.method());
        assertEquals("2024-01-15T09:00:00Z", deleted.lastUpdated());
        assertTrue(deleted.deleted());
        assertNull(deleted.resource());

        assertTrue(page.hasNextPage());
        assertEquals(baseUrl + "/Patient/p1/_history?page=2", page.nextPageToken());

        assertTrue(lastPath.get().endsWith("/fhir/Patient/p1/_history"));
        assertNotNull(lastQuery.get());
        assertNotNull(lastQuery.get());
        // History is defined newest-first by FHIR; _sort is not a standard history
        // parameter and some servers reject it.
        assertFalse(lastQuery.get().contains("_sort"),
                "history must not send a non-standard _sort parameter: " + lastQuery.get());
        assertTrue(lastQuery.get().contains("_count=50"));
    }

    @Test
    @DisplayName("The next history page is fetched from the server's own link")
    void nextPageUsesServerLink() throws Exception {
        ResourceHistoryPage first = plugin.history(session, "Patient", "p1");
        ResourceHistoryPage second = plugin.historyNextPage(session, first.nextPageToken());

        assertEquals(1, second.versions().size());
        assertEquals("0", second.versions().get(0).versionId());
        assertEquals("POST", second.versions().get(0).method());
        assertTrue(second.versions().get(0).created());
        assertFalse(second.hasNextPage());
        assertTrue(lastQuery.get().contains("page=2"));
    }

    @Test
    @DisplayName("A history next link on another origin is dropped and cannot be followed")
    void dropsCrossOriginHistoryNextLink() throws Exception {
        nextLink.set("http://127.0.0.1:1/elsewhere?page=2");

        ResourceHistoryPage page = plugin.history(session, "Patient", "p1");

        assertEquals(2, page.versions().size(), "the page itself still loads");
        assertFalse(page.hasNextPage(), "a link to another host must not be offered");
        assertNull(page.nextPageToken());

        ServerOperationException failure = assertThrows(ServerOperationException.class,
                () -> plugin.historyNextPage(session,
                        "http://127.0.0.1:1/elsewhere?page=2"));
        assertEquals(ServerOperationException.Kind.BAD_REQUEST, failure.kind());
        assertTrue(failure.getMessage().contains("another server"),
                "the refusal must say why: " + failure.getMessage());
    }

    @Test
    @DisplayName("Version read fetches one exact version and maps a missing version to NOT_FOUND")
    void vreadReadsVersionAndMapsMissing() throws Exception {
        org.hl7.fhir.instance.model.api.IBaseResource version =
                plugin.vread(session, "Patient", "p1", "1");

        assertEquals("1", version.getMeta().getVersionId());
        assertTrue(lastPath.get().endsWith("/fhir/Patient/p1/_history/1"));

        ServerOperationException failure = assertThrows(ServerOperationException.class,
                () -> plugin.vread(session, "Patient", "p1", "99"));
        assertEquals(ServerOperationException.Kind.NOT_FOUND, failure.kind());
        assertEquals(Integer.valueOf(404), failure.httpStatus());
    }

    @Test
    @DisplayName("The service exposes history and vread through the plugin")
    void serviceDelegatesHistory() throws Exception {
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(plugin);
        FhirServerService service = new FhirServerService(registry);

        assertEquals(2, service.history(definition, "Patient", "p1").versions().size());
        assertEquals("1", service.vread(definition, "Patient", "p1", "1")
                .getMeta().getVersionId());
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String query = exchange.getRequestURI().getRawQuery();
        lastPath.set(path);
        lastQuery.set(query == null ? "" : query);
        String body;
        int status = 200;
        if (path.endsWith("/Patient/p1/_history")) {
            if (query != null && query.contains("page=2")) {
                body = HISTORY_PAGE_TWO;
            } else {
                String link = nextLink.get();
                body = HISTORY_PAGE_ONE.replace("NEXT_URL",
                        link == null ? baseUrl + "/Patient/p1/_history?page=2" : link);
            }
        } else if (path.endsWith("/Patient/p1/_history/1")) {
            body = PATIENT_V1;
        } else if (path.endsWith("/Patient/p1/_history/2")) {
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
}
