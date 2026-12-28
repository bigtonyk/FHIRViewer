package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenTarget;

/**
 * Pure tests for opening a reference target: loaded Bundle entries, contained nodes, and
 * server targets with their origin. No JavaFX toolkit and no live server.
 */
class ReferenceOpenActionsTest {

    private static final String BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1",
                  "contained": [
                    { "resourceType": "Organization", "id": "org1", "name": "Clinic" }
                  ],
                  "managingOrganization": { "reference": "#org1" },
                  "link": [ { "other": { "reference": "Observation/o1" } } ] } },
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" } } }
              ]
            }
            """;

    private final FhirService fhirService = new FhirService();
    private final List<String> statuses = new ArrayList<>();
    private final FakeDocument document = new FakeDocument();
    private final FhirServerConfiguration server =
            ServerDefinition.named("Canned", "http://example.org/fhir").build();

    @Test
    @DisplayName("A resolved Bundle reference shows the matching entry and says so")
    void loadedBundleTargetShowsTheEntry() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        Entry row = byPath(loaded).get("Bundle.entry[0].resource.link[0].other");
        OpenTarget target = fhirService.openTarget(loaded.getResource(), row);
        ReferenceOpenActions actions = actions(loaded,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); });

        ReferenceOpenActions.Result result = actions.open(row, target);

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertEquals("Opened Observation/o1 from the loaded Bundle.", result.message());
        assertEquals(List.of(result.message()), statuses);
        assertEquals("Observation/o1", document.shownEntry.displayName(),
                "the matching Bundle entry must be the one shown");
    }

    @Test
    @DisplayName("A Bundle entry is not shown when the user keeps unapplied text")
    void loadedBundleTargetStopsWhenCancelled() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        Entry row = byPath(loaded).get("Bundle.entry[0].resource.link[0].other");
        OpenTarget target = fhirService.openTarget(loaded.getResource(), row);
        document.entryAnswer = false;
        ReferenceOpenActions actions = actions(loaded,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); });

        ReferenceOpenActions.Result result = actions.open(row, target);

        assertEquals(ReferenceOpenActions.Kind.CANCELLED, result.kind());
        assertNull(result.message());
        assertTrue(statuses.isEmpty(), "nothing opened, so the status bar stays quiet");
    }

    @Test
    @DisplayName("A contained reference selects the contained node in the tree")
    void containedTargetSelectsTheContainedNode() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        Entry row = byPath(loaded).get("Bundle.entry[0].resource.managingOrganization");
        OpenTarget target = fhirService.openTarget(loaded.getResource(), row);
        ReferenceOpenActions actions = actions(loaded,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); });

        ReferenceOpenActions.Result result = actions.open(row, target);

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertEquals("Bundle.entry[0].resource.contained[0]", document.selectedPath);
        assertEquals("Opened contained resource #org1 in the resource tree.", result.message());
        assertNull(document.shownResource, "selecting a contained node must not reload");
    }

    @Test
    @DisplayName("A server target read and shown carries the origin of the right server")
    void serverTargetSetsTheOrigin() {
        String practitioner = "{ \"resourceType\": \"Practitioner\", \"id\": \"found\","
                + " \"meta\": { \"versionId\": \"3\" } }";
        IBaseResource resource = fhirService.openText(practitioner, "practitioner.json")
                .getResource();
        OpenTarget target = serverTarget();
        ReferenceOpenActions actions = actions(null, (srv, type, id) -> resource);

        ReferenceOpenActions.ServerRead read = actions.readServerTarget(server, target);
        assertTrue(read.resource() != null && read.failure() == null && !read.notFound(),
                "the read should succeed with the resource");

        ReferenceOpenActions.Result result =
                actions.showServerTarget(target, server, read.resource());

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertEquals("Opened Practitioner/found from Canned.", result.message());
        assertEquals(ServerOrigin.of(server.pluginId(), server.baseUrl(), "Practitioner",
                "found", "3"), document.shownOrigin,
                "Save and Reload must keep acting on the server the target came from");
        assertEquals("Practitioner/found", document.shownResource.getDisplayName());
        assertEquals(List.of(result.message()), statuses);
    }

    @Test
    @DisplayName("A missing server target is reported as not found, not as an error")
    void serverNotFoundIsItsOwnOutcome() {
        ReferenceOpenActions actions = actions(null, (srv, type, id) -> {
            throw new ServerOperationException(ServerOperationException.Kind.NOT_FOUND,
                    "The server has no such resource.", 404);
        });

        ReferenceOpenActions.ServerRead read = actions.readServerTarget(server, serverTarget());

        assertTrue(read.notFound());
        assertNull(read.resource());
        assertNull(read.failure());
    }

    @Test
    @DisplayName("A server failure keeps the readable message from ServerErrors")
    void otherServerFailuresKeepTheReadableMessage() {
        ReferenceOpenActions refused = actions(null, (srv, type, id) -> {
            throw new ServerOperationException(ServerOperationException.Kind.SERVER_ERROR,
                    "The server refused.", 500);
        });
        ReferenceOpenActions.ServerRead refusedRead =
                refused.readServerTarget(server, serverTarget());
        assertFalse(refusedRead.notFound());
        assertTrue(refusedRead.failure().contains("The server refused."), refusedRead.failure());
        assertTrue(refusedRead.failure().contains("HTTP 500"), refusedRead.failure());

        ReferenceOpenActions broken = actions(null, (srv, type, id) -> {
            throw new IllegalStateException("connection reset");
        });
        ReferenceOpenActions.ServerRead brokenRead =
                broken.readServerTarget(server, serverTarget());
        assertTrue(brokenRead.failure().contains("connection reset"), brokenRead.failure());
    }

    @Test
    @DisplayName("A cancelled unsaved-changes prompt stops a server open before the read")
    void cancelledDirtyCheckStopsTheOpen() {
        document.confirmAnswer = false;
        ReferenceOpenActions actions = actions(null,
                (srv, type, id) -> { throw new AssertionError("no read may start"); });
        Entry row = serverEntry();

        assertFalse(actions.allowServerOpen(row, server),
                "a cancelled prompt must stop the open");
        assertEquals("opening Practitioner/found from Canned", document.askedAction,
                "the prompt must use the same wording as Open from Server");

        document.confirmAnswer = true;
        assertTrue(actions.allowServerOpen(row, server));
        assertFalse(actions.allowServerOpen(row, null),
                "without a server there is nothing to read from");
    }

    private Entry serverEntry() {
        return new Entry("Patient.generalPractitioner[0]", "Practitioner/found",
                com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status.FOUND_ON_SERVER,
                "The server has Practitioner/found.", "Practitioner", "found");
    }

    private OpenTarget serverTarget() {
        return new OpenTarget(
                com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenKind.ON_SERVER, null,
                null, "Practitioner", "found", null);
    }

    private ReferenceOpenActions actions(LoadedResource loaded,
            ReferenceOpenActions.ServerReader reader) {
        return new ReferenceOpenActions(fhirService,
                loaded == null ? null : loaded.getResource(), document, reader, statuses::add);
    }

    private Map<String, Entry> byPath(LoadedResource loaded) {
        return fhirService.checkReferences(loaded.getResource(), null).entries().stream()
                .collect(Collectors.toMap(Entry::path, Function.identity()));
    }

    /** Records what the document was asked to do instead of driving a real window. */
    private static final class FakeDocument implements ReferenceOpenActions.Document {

        private boolean confirmAnswer = true;
        private String askedAction;
        private boolean entryAnswer = true;
        private BundleEntryInfo shownEntry;
        private boolean selectAnswer = true;
        private String selectedPath;
        private LoadedResource shownResource;
        private ServerOrigin shownOrigin;

        @Override
        public boolean confirmDiscard(String action) {
            askedAction = action;
            return confirmAnswer;
        }

        @Override
        public boolean displayBundleEntry(BundleEntryInfo entry) {
            if (!entryAnswer) {
                return false;
            }
            shownEntry = entry;
            return true;
        }

        @Override
        public boolean selectPath(String path) {
            if (!selectAnswer) {
                return false;
            }
            selectedPath = path;
            return true;
        }

        @Override
        public void show(LoadedResource resource, ServerOrigin origin) {
            shownResource = resource;
            shownOrigin = origin;
        }
    }
}
