package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.server.FhirServerPluginRegistry;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.StandardFhirRestPlugin;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Tests the server-side inbound reference search against a stub FHIR server: it runs
 * filtered searches only when called, keeps real references to the target, and says
 * clearly when the server cannot do the search.
 */
class ServerInboundSearchTest {

    private static final String CAPABILITIES_SEARCH = """
            { "resourceType": "CapabilityStatement", "status": "active",
              "date": "2024-01-01", "kind": "instance", "fhirVersion": "4.0.1",
              "format": [ "json" ], "rest": [ { "mode": "server", "resource": [
                { "type": "Observation", "interaction": [ { "code": "search-type" } ],
                  "searchParam": [ { "name": "subject", "type": "reference" },
                                  { "name": "patient", "type": "reference" } ] },
                { "type": "Encounter", "interaction": [ { "code": "search-type" } ],
                  "searchParam": [ { "name": "patient", "type": "reference" } ] },
                { "type": "Patient", "interaction": [ { "code": "read" } ] }
              ] } ] }
            """;

    private static final String CAPABILITIES_NO_SEARCH = """
            { "resourceType": "CapabilityStatement", "status": "active",
              "date": "2024-01-01", "kind": "instance", "fhirVersion": "4.0.1",
              "format": [ "json" ], "rest": [ { "mode": "server", "resource": [
                { "type": "Observation", "interaction": [ { "code": "read" } ],
                  "searchParam": [ { "name": "patient", "type": "reference" } ] }
              ] } ] }
            """;

    private static final String OBSERVATION_BUNDLE = """
            { "resourceType": "Bundle", "type": "searchset", "total": 2,
              "entry": [
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" },
                  "subject": { "reference": "Patient/p1" } } },
                { "resource": { "resourceType": "Observation", "id": "o2",
                  "status": "final", "code": { "text": "Pulse" },
                  "subject": { "reference": "Patient/other" } } }
              ] }
            """;

    private static final String ENCOUNTER_BUNDLE = """
            { "resourceType": "Bundle", "type": "searchset", "total": 1,
              "entry": [
                { "resource": { "resourceType": "Encounter", "id": "e1",
                  "status": "finished", "class": { "code": "AMB" },
                  "subject": { "reference": "Patient/p1" } } }
              ] }
            """;

    private static final String EMPTY_BUNDLE =
            "{ \"resourceType\": \"Bundle\", \"type\": \"searchset\", \"total\": 0 }";

    private final FhirService fhirService = new FhirService();
    private HttpServer server;
    private FhirServerService service;
    private ServerDefinition definition;
    private String baseUrl;
    private final List<String> requested = Collections.synchronizedList(new ArrayList<>());
    private volatile String capabilitiesBody = CAPABILITIES_SEARCH;
    private volatile boolean failCapabilities;
    private volatile boolean failObservation;
    private volatile boolean moreObservationPages;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());
        service = new FhirServerService(registry);
        definition = ServerDefinition.named("Canned", baseUrl).build();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("The search runs only when called, queries by reference and keeps real references")
    void searchFindsReferencesToTheTarget() {
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "Patient/p1");
        ServerCapabilitiesCache cache = new ServerCapabilitiesCache();
        ServerInboundSearch search = new ServerInboundSearch(fhirService, service, definition,
                loaded.getResource(), cache);

        assertTrue(requested.isEmpty(), "nothing is sent before the user asks for the search");

        ReferenceIntegrityDialog.InboundResult result = search.search();

        assertEquals(List.of("Observation/o1", "Encounter/e1"), result.rows().stream()
                .map(Inbound::sourceName).toList(),
                "only resources that really point to Patient/p1 are listed, not Observation/o2");
        Inbound row = result.rows().get(0);
        assertEquals("Observation.subject", row.path());
        assertEquals("Patient/p1", row.target());
        assertTrue(row.sourceEntry() == null,
                "a server row has no loaded Bundle entry, so opening it reads from the server");
        assertEquals("Found 2 references to Patient/p1 on Canned (3 searches on 2 resource types).",
                result.message(),
                "both Observation parameters and the Encounter parameter are searched, no search is left out");
        assertTrue(requested.stream().anyMatch(path ->
                        path.startsWith("/fhir/Observation?") && path.contains("patient=Patient")),
                "paths: " + requested);
        assertTrue(requested.stream().anyMatch(path ->
                        path.startsWith("/fhir/Observation?") && path.contains("subject=Patient")),
                "every advertised reference parameter of the type is searched: " + requested);
        assertTrue(requested.stream().anyMatch(path ->
                        path.startsWith("/fhir/Encounter?") && path.contains("patient=Patient")),
                "paths: " + requested);
        assertTrue(requested.stream().noneMatch(path -> path.startsWith("/fhir/Patient")),
                "a type without search is not queried: " + requested);
        assertTrue(requested.stream().anyMatch(path -> path.startsWith("/fhir/metadata")),
                "capabilities are read when the search runs");
    }

    @Test
    @DisplayName("A server that does not advertise reference search says so and sends no search")
    void serverWithoutSearchSaysSoClearly() {
        capabilitiesBody = CAPABILITIES_NO_SEARCH;
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "Patient/p1");
        ReferenceIntegrityDialog.InboundResult result = new ServerInboundSearch(
                fhirService, service, definition, loaded.getResource(),
                new ServerCapabilitiesCache()).search();

        assertTrue(result.rows().isEmpty());
        assertEquals("Canned cannot search for references to Patient/p1:"
                + " it does not advertise search with a reference parameter to Patient.",
                result.message());
        assertTrue(requested.stream().allMatch(path -> path.startsWith("/fhir/metadata")),
                "no search request is sent when the server cannot do the search: " + requested);
        assertTrue(requested.stream().noneMatch(path -> path.startsWith("/fhir/Observation")),
                "paths: " + requested);
    }

    @Test
    @DisplayName("Capabilities that cannot be read give a clear message and no search")
    void unreadableCapabilitiesSaysSoClearly() {
        failCapabilities = true;
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "Patient/p1");
        ReferenceIntegrityDialog.InboundResult result = new ServerInboundSearch(
                fhirService, service, definition, loaded.getResource(),
                new ServerCapabilitiesCache()).search();

        assertTrue(result.rows().isEmpty());
        assertTrue(result.message().startsWith(
                        "Could not read what Canned supports, so references to Patient/p1"
                                + " were not searched:"),
                result.message());
        assertTrue(requested.stream().noneMatch(path -> path.startsWith("/fhir/Observation")),
                "paths: " + requested);
    }

    @Test
    @DisplayName("A failed search for one type keeps the other results and names the failure")
    void oneFailedSearchKeepsOtherResults() {
        failObservation = true;
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "Patient/p1");
        ReferenceIntegrityDialog.InboundResult result = new ServerInboundSearch(
                fhirService, service, definition, loaded.getResource(),
                new ServerCapabilitiesCache()).search();

        assertEquals(List.of("Encounter/e1"), result.rows().stream()
                .map(Inbound::sourceName).toList());
        assertTrue(result.message().startsWith(
                        "Found 1 reference to Patient/p1 on Canned (1 search on 1 resource type)."),
                result.message());
        assertTrue(result.message().contains("Could not search Observation by patient:"),
                result.message());
        assertTrue(result.message().contains("Observation by subject:"),
                "each failed search is named: " + result.message());
        assertEquals(0, result.remaining(), "nothing was left out by the cap");
        assertTrue(!result.message().contains("planned search"),
                "nothing was left out by the cap: " + result.message());
    }

    @Test
    @DisplayName("A server with more results than one page is reported, and the cache is reused")
    void morePagesAreReportedAndCacheIsReused() {
        moreObservationPages = true;
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "Patient/p1");
        ServerCapabilitiesCache cache = new ServerCapabilitiesCache();
        ServerInboundSearch search = new ServerInboundSearch(fhirService, service, definition,
                loaded.getResource(), cache);
        ReferenceIntegrityDialog.InboundResult first = search.search();
        assertTrue(first.message().contains(
                        "The server reported more results for Observation than the first page."),
                first.message());

        int before = requested.size();
        search.search();
        List<String> secondRun = requested.subList(before, requested.size());
        assertTrue(secondRun.stream().noneMatch(path -> path.endsWith("/metadata")),
                "the second search uses the cached capabilities: " + secondRun);
    }

    @Test
    @DisplayName("A capped search notes the searches left and the next call runs them")
    void leftOutSearchesAreNotedAndRunNext() {
        StringBuilder resources = new StringBuilder();
        List<String> types = List.of("Observation", "Condition", "Encounter", "Procedure",
                "DiagnosticReport", "DocumentReference", "AllergyIntolerance", "Immunization",
                "MedicationRequest", "MedicationStatement", "CarePlan", "CareTeam", "Goal",
                "Appointment", "ServiceRequest", "Specimen", "ImagingStudy",
                "QuestionnaireResponse", "Consent", "DeviceRequest", "NutritionOrder",
                "RiskAssessment", "Flag", "Composition", "AuditEvent", "Claim",
                "ExplanationOfBenefit", "Coverage", "DetectedIssue", "VisionPrescription");
        for (String type : types) {
            if (resources.length() > 0) {
                resources.append(',');
            }
            resources.append("{ \"type\": \"").append(type)
                    .append("\", \"interaction\": [ { \"code\": \"search-type\" } ] }");
        }
        capabilitiesBody = "{ \"resourceType\": \"CapabilityStatement\", \"status\": \"active\","
                + " \"date\": \"2024-01-01\", \"kind\": \"instance\", \"fhirVersion\": \"4.0.1\","
                + " \"format\": [ \"json\" ], \"rest\": [ { \"mode\": \"server\","
                + " \"resource\": [ " + resources + " ] } ] }";
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "Patient/p1");
        ServerInboundSearch search = new ServerInboundSearch(fhirService, service, definition,
                loaded.getResource(), new ServerCapabilitiesCache());
        ReferenceIntegrityDialog.InboundResult result = search.search();

        long searches = requested.stream().filter(path -> !path.contains("/metadata"))
                .count();
        assertTrue(searches <= ServerInboundSearch.MAX_SEARCHES_PER_RUN,
                "one run stays within the cap: " + searches + " searches, paths: " + requested);
        assertTrue(result.remaining() > 0,
                "more searches are planned than one run allows");
        assertTrue(result.message().contains(result.remaining()
                        + " planned searches are left to run."),
                "the note says how many searches are left: " + result.message());

        long metadataReads = requested.stream()
                .filter(path -> path.contains("/metadata")).count();
        int runs = 1;
        while (result.remaining() > 0) {
            int before = requested.size();
            ReferenceIntegrityDialog.InboundResult next = search.search();
            long ran = requested.subList(before, requested.size()).stream()
                    .filter(path -> !path.contains("/metadata")).count();
            assertTrue(ran <= ServerInboundSearch.MAX_SEARCHES_PER_RUN,
                    "each run stays within the cap: " + ran);
            assertTrue(next.remaining() < result.remaining(),
                    "the next run leaves fewer searches: " + next.message());
            result = next;
            runs++;
            assertTrue(runs < 20, "the run loop must end");
        }
        assertEquals(0, result.remaining());
        assertFalse(result.message().contains("planned search"),
                "once every search ran, the note no longer mentions searches left: "
                        + result.message());
        assertTrue(runs > 1, "the whole plan needs more than one run");
        long total = requested.stream().filter(path -> !path.contains("/metadata")).count();
        assertTrue(total > ServerInboundSearch.MAX_SEARCHES_PER_RUN,
                "all planned searches ran across runs: " + total);
        assertEquals(total, new java.util.HashSet<>(requested.stream()
                        .filter(path -> !path.contains("/metadata")).toList()).size(),
                "no search is sent twice: " + requested);
        assertEquals(metadataReads, requested.stream()
                        .filter(path -> path.contains("/metadata")).count(),
                "later runs use the cached capabilities");
    }

    @Test
    @DisplayName("A resource with no id cannot be searched")
    void resourceWithoutIdSaysSoClearly() {
        LoadedResource loaded = fhirService.openText(
                "{ \"resourceType\": \"Patient\" }", "patient.json");
        ReferenceIntegrityDialog.InboundResult result = new ServerInboundSearch(
                fhirService, service, definition, loaded.getResource(),
                new ServerCapabilitiesCache()).search();

        assertTrue(result.rows().isEmpty());
        assertEquals("This Patient has no id, so Canned cannot be searched for references to it.",
                result.message());
        assertTrue(requested.isEmpty(), "no request is made without an id");
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String query = exchange.getRequestURI().getRawQuery();
        requested.add(query == null ? path : path + "?" + query);
        String body;
        int status = 200;
        if (path.endsWith("/metadata")) {
            if (failCapabilities) {
                status = 500;
                body = "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\","
                        + "\"code\":\"exception\",\"diagnostics\":\"metadata is down\"}]}";
            } else {
                body = capabilitiesBody;
            }
        } else if (path.endsWith("/Observation")) {
            if (failObservation) {
                status = 500;
                body = "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\","
                        + "\"code\":\"exception\",\"diagnostics\":\"search is down\"}]}";
            } else if (moreObservationPages) {
                body = OBSERVATION_BUNDLE.replace("\"total\": 2,",
                        "\"total\": 2, \"link\": [ { \"relation\": \"next\","
                                + " \"url\": \"" + baseUrl + "/Observation?page=2\" } ],");
            } else {
                body = OBSERVATION_BUNDLE;
            }
        } else if (path.endsWith("/Encounter")) {
            body = ENCOUNTER_BUNDLE;
        } else {
            body = EMPTY_BUNDLE;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/fhir+json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
