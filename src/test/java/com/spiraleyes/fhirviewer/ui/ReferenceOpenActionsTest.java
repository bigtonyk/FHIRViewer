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
import com.spiraleyes.fhirviewer.service.ReferenceBundleIssueFinder.Issue;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenKind;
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

    private static final String EXTERNAL_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" },
                  "encounter": { "reference": "http://other.example.org/fhir/Encounter/e1" } } }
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
    @DisplayName("Rows of a displayed Bundle entry open sibling entries and contained nodes")
    void displayedEntryRowsOpenBundleTargets() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        IBaseResource patient = entryResource(loaded, "Patient");
        Map<String, Entry> rows = fhirService
                .checkReferences(loaded.getResource(), patient, null).entries().stream()
                .collect(Collectors.toMap(Entry::path, Function.identity()));
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService, patient, document,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                null, statuses::add);

        Entry link = rows.get("Patient.link[0].other");
        ReferenceOpenActions.Result opened = actions.open(link,
                fhirService.openTarget(loaded.getResource(), patient, link));
        assertEquals(ReferenceOpenActions.Kind.OPENED, opened.kind());
        assertEquals("Observation/o1", document.shownEntry.displayName(),
                "the sibling Bundle entry must be the one shown");

        Entry contained = rows.get("Patient.managingOrganization");
        ReferenceOpenActions.Result selected = actions.open(contained,
                fhirService.openTarget(loaded.getResource(), patient, contained));
        assertEquals(ReferenceOpenActions.Kind.OPENED, selected.kind());
        assertEquals("Patient.contained[0]", document.selectedPath,
                "the contained node path is relative to the displayed entry");
        assertEquals("Opened contained resource #org1 in the resource tree.", selected.message());
    }

    @Test
    @DisplayName("A contained target of a whole-Bundle row shows the whole Bundle when an entry is open")
    void bundleScopeContainedTargetShowsWholeBundle() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        IBaseResource bundle = loaded.getResource();
        Entry row = fhirService.checkReferences(bundle, null).entries().stream()
                .filter(entry -> entry.path().equals("Bundle.entry[0].resource.managingOrganization"))
                .findFirst().orElseThrow();
        OpenTarget target = fhirService.openTarget(bundle, row);
        document.wholeBundleAvailable = true;
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService, bundle, document,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                null, statuses::add);

        ReferenceOpenActions.Result result = actions.open(row, target);

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertTrue(document.wholeBundleShown, "the tree must switch to the whole Bundle first");
        assertEquals("Bundle.entry[0].resource.contained[0]", document.selectedPath);
        assertEquals("Opened contained resource #org1 in the resource tree.", result.message());
    }

    @Test
    @DisplayName("A Bundle issue row opens its entry and selects the reference element")
    void bundleIssueRowOpensItsEntry() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        BundleEntryInfo patient = fhirService.bundleEntries(loaded.getResource()).stream()
                .filter(candidate -> candidate.hasResource()
                        && "Patient".equals(candidate.resource().fhirType()))
                .findFirst().orElseThrow();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService, loaded.getResource(),
                document, (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                null, statuses::add);

        ReferenceOpenActions.Result result = actions.openReference(patient,
                patient.displayName(), "Patient.generalPractitioner[0]");

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertEquals(patient, document.shownEntry, "the entry that holds the reference is shown");
        assertEquals("Patient.generalPractitioner[0]", document.selectedPath,
                "the reference element is selected inside the entry tree");
        assertEquals("Opened " + patient.displayName()
                + " and selected Patient.generalPractitioner[0].", result.message());
        assertEquals(List.of(result.message()), statuses);
        assertNull(actions.openReference(null, "x", "y").message(),
                "no entry means nothing opens");
    }

    @Test
    @DisplayName("A Bundle issue row without a matching server opens the entry that holds it")
    void bundleIssueWithoutMatchingServerOpensItsEntry() {
        LoadedResource loaded = fhirService.openText(EXTERNAL_BUNDLE, "bundle.json");
        Issue issue = fhirService.bundleReferenceIssues(loaded.getResource(), null).stream()
                .filter(candidate -> candidate.reference().status()
                        == com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status.EXTERNAL)
                .findFirst().orElseThrow();
        ReferenceOpenActions actions = actions(loaded,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); });
        List<String> opened = new ArrayList<>();

        BackgroundTasks.Running running = actions.openBundleIssue(issue, List.of(),
                new ReferenceOpenActions.ServerOpenListener() {
                    @Override
                    public void opened(ReferenceOpenActions.Result result) {
                        opened.add(result.message());
                    }
                });

        assertNull(running, "no server read should start");
        assertEquals(List.of("Opened Observation/o1 and selected Observation.encounter."), opened,
                "without a matching server the holding entry opens and the reference is selected");
        assertEquals("Observation/o1", document.shownEntry.displayName());
        assertEquals("Observation.encounter", document.selectedPath);
    }

    @Test
    @DisplayName("A Bundle issue row on a matching server asks before any read and reuses the prompt")
    void bundleIssueOnMatchingServerAsksFirst() {
        LoadedResource loaded = fhirService.openText(EXTERNAL_BUNDLE, "bundle.json");
        Issue issue = fhirService.bundleReferenceIssues(loaded.getResource(), null).get(0);
        FhirServerConfiguration other =
                ServerDefinition.named("Other", "http://other.example.org/fhir/").build();
        document.confirmAnswer = false;
        ReferenceOpenActions actions = actions(loaded,
                (srv, type, id) -> { throw new AssertionError("no read may start"); });

        BackgroundTasks.Running running = actions.openBundleIssue(issue, List.of(other),
                new ReferenceOpenActions.ServerOpenListener() { });
        assertNull(running, "a cancelled prompt stops the open before the read");
        assertEquals("opening Encounter/e1 from Other", document.askedAction,
                "the prompt uses the same wording as the Reference Integrity dialog");
        assertNull(document.shownEntry, "the holding entry must not open either");
        assertNull(document.shownResource);
    }

    @Test
    @DisplayName("A picked server opens an unmatched external target by reading its type and id from the URL")
    void pickedServerTargetsTheUnmatchedExternalUrl() {
        Entry external = new Entry("Patient.generalPractitioner[0]",
                "http://unknown.example.org/fhir/Practitioner/p9",
                com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status.EXTERNAL,
                "Points to another server, so it was not checked.", null, null);
        FhirServerConfiguration other =
                ServerDefinition.named("Other", "http://other.example.org/fhir").build();
        ReferenceOpenActions actions = actions(null,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); });

        OpenTarget target = actions.targetOnServer(external, other);
        assertEquals(OpenKind.ON_SERVER, target.kind());
        assertEquals("Practitioner", target.targetType());
        assertEquals("p9", target.targetId());
        assertEquals("http://other.example.org/fhir", target.serverBaseUrl(),
                "the picked server's base URL is carried on the open target");
        assertTrue(target.canOpen());
        assertNull(actions.targetOnServer(external, null),
                "without a picked server there is nothing to read from");
    }

    @Test
    @DisplayName("A server target finds its configured server by base URL, ignoring a trailing slash")
    void serverForFindsTheConfiguredServer() {
        FhirServerConfiguration other =
                ServerDefinition.named("Other", "http://other.example.org/fhir/").build();
        List<FhirServerConfiguration> servers = List.of(server, other);
        OpenTarget external = new OpenTarget(OpenKind.ON_SERVER, null, null,
                "Encounter", "e1", null, "http://other.example.org/fhir");
        assertEquals(other, ReferenceOpenActions.serverFor(external, server, servers),
                "an external target resolves to the server whose base matches");
        assertEquals(server,
                ReferenceOpenActions.serverFor(serverTarget(), server, servers),
                "a target without its own base uses the open resource's server");
        assertEquals(server,
                ReferenceOpenActions.serverFor(serverTarget(), server, List.of(server)),
                "the open resource's server is a fallback when it is not in the list");
        OpenTarget unknown = new OpenTarget(OpenKind.ON_SERVER, null, null,
                "Encounter", "e1", null, "http://unknown.example.org/fhir");
        assertNull(ReferenceOpenActions.serverFor(unknown, server, servers),
                "no match and another base means no server");
        assertNull(ReferenceOpenActions.serverFor(null, server, servers));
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
    @DisplayName("A server response with the wrong type or id is refused")
    void mismatchedServerResourceIsRefused() {
        IBaseResource wrongType = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p9\" }", "patient.json")
                .getResource();
        OpenTarget target = serverTarget();
        ReferenceOpenActions wrongTypeActions = actions(null, (srv, type, id) -> wrongType);

        ReferenceOpenActions.ServerRead read =
                wrongTypeActions.readServerTarget(server, target);
        assertNull(read.resource());
        assertFalse(read.notFound());
        assertTrue(read.failure().contains("Patient/p9"), read.failure());
        assertTrue(read.failure().contains("instead of Practitioner/found"), read.failure());

        IBaseResource wrongId = fhirService.openText(
                "{ \"resourceType\": \"Practitioner\", \"id\": \"other\" }",
                "practitioner.json").getResource();
        ReferenceOpenActions wrongIdActions = actions(null, (srv, type, id) -> wrongId);
        ReferenceOpenActions.ServerRead idRead =
                wrongIdActions.readServerTarget(server, target);
        assertNull(idRead.resource());
        assertTrue(idRead.failure().contains("Practitioner/other"), idRead.failure());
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
        OpenTarget target = serverTarget();

        assertFalse(actions.allowServerOpen(target, server),
                "a cancelled prompt must stop the open");
        assertEquals("opening Practitioner/found from Canned", document.askedAction,
                "the prompt must use the same wording as Open from Server");

        document.confirmAnswer = true;
        assertTrue(actions.allowServerOpen(target, server));
        assertFalse(actions.allowServerOpen(target, null),
                "without a server there is nothing to read from");
    }

    @Test
    @DisplayName("An inbound reference opens the resource that holds it and selects the reference")
    void inboundReferenceOpensTheSourceResource() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        IBaseResource observation = fhirService.findBundleEntry(loaded.getResource(),
                "Observation", "o1", null).resource();
        Inbound inbound = fhirService.inboundReferences(loaded.getResource(), observation, null)
                .stream()
                .filter(item -> "Patient/p1".equals(item.sourceName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No inbound reference from Patient/p1"));
        ReferenceOpenActions actions = actions(loaded,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); });

        ReferenceOpenActions.Result result = actions.openInbound(inbound);

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertEquals("Patient/p1", document.shownEntry.displayName());
        assertEquals("Patient.link[0].other", document.selectedPath,
                "the reference path is relative to the entry that was opened");
        assertEquals("Opened Patient/p1 and selected Patient.link[0].other.", result.message());
        assertEquals(List.of(result.message()), statuses);
    }

    @Test
    @DisplayName("Following a reference records the departure and the arrival in the trail")
    void followingRecordsTheMoveInTheTrail() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        Entry row = byPath(loaded).get("Bundle.entry[0].resource.link[0].other");
        OpenTarget target = fhirService.openTarget(loaded.getResource(), row);
        EmbeddedDocument embedded = new EmbeddedDocument(loaded);
        ReferenceTrail trail = new ReferenceTrail();
        ReferenceOpenActions actions = new ReferenceOpenActions(fhirService,
                loaded.getResource(), embedded,
                (srv, type, id) -> { throw new AssertionError("no server read expected"); },
                trail, statuses::add);

        ReferenceOpenActions.Result result = actions.open(row, target);

        assertEquals(ReferenceOpenActions.Kind.OPENED, result.kind());
        assertTrue(trail.canGoBack(), "the whole Bundle is now one step back");
        assertFalse(trail.canGoForward());
        ReferenceTrail.Place back = trail.back(embedded, "going back");
        assertEquals(-1, back.entryIndex(), "Back returns to the whole Bundle");
        assertTrue(trail.canGoForward());
        ReferenceTrail.Place forward = trail.forward(embedded, "going forward");
        assertEquals("Observation/o1", forward.entryName());
    }

    private OpenTarget serverTarget() {
        return new OpenTarget(
                com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenKind.ON_SERVER, null,
                null, "Practitioner", "found", null);
    }

    private ReferenceOpenActions actions(LoadedResource loaded,
            ReferenceOpenActions.ServerReader reader) {
        return new ReferenceOpenActions(fhirService,
                loaded == null ? null : loaded.getResource(), document, reader, null,
                statuses::add);
    }

    private Map<String, Entry> byPath(LoadedResource loaded) {
        return fhirService.checkReferences(loaded.getResource(), null).entries().stream()
                .collect(Collectors.toMap(Entry::path, Function.identity()));
    }

    private IBaseResource entryResource(LoadedResource loaded, String type) {
        return fhirService.bundleEntries(loaded.getResource()).stream()
                .map(BundleEntryInfo::resource)
                .filter(resource -> type.equals(resource.fhirType()))
                .findFirst().orElseThrow();
    }

    /** A small document that keeps the place and the shown entry for trail tests. */
    private static final class EmbeddedDocument implements ReferenceOpenActions.Document {

        private final LoadedResource loaded;
        private ReferenceTrail.Place place;
        private BundleEntryInfo entry;
        private String selectedPath;

        EmbeddedDocument(LoadedResource loaded) {
            this.loaded = loaded;
            this.place = new ReferenceTrail.Place(loaded, null, -1, null, null,
                    loaded.getDisplayName());
        }

        @Override
        public boolean confirmDiscard(String action) {
            return true;
        }

        @Override
        public boolean displayBundleEntry(BundleEntryInfo newEntry) {
            entry = newEntry;
            place = new ReferenceTrail.Place(loaded, null, newEntry.index(),
                    newEntry.displayName(), null, newEntry.displayName());
            return true;
        }

        @Override
        public boolean selectPath(String path) {
            selectedPath = path;
            return true;
        }

        @Override
        public void show(LoadedResource resource, ServerOrigin origin) {
        }

        @Override
        public ReferenceTrail.Place place() {
            return place;
        }

        @Override
        public boolean restore(ReferenceTrail.Place target, String action) {
            if (target.entryIndex() < 0) {
                entry = null;
                place = new ReferenceTrail.Place(loaded, null, -1, null, null,
                        loaded.getDisplayName());
            } else {
                for (BundleEntryInfo candidate
                        : new FhirService().flattenBundleEntries(loaded.getResource())) {
                    if (candidate.index() == target.entryIndex()
                            && candidate.displayName().equals(target.entryName())) {
                        entry = candidate;
                        place = new ReferenceTrail.Place(loaded, null, candidate.index(),
                                candidate.displayName(), null, candidate.displayName());
                        break;
                    }
                }
            }
            return true;
        }
    }

    /** Records what the document was asked to do instead of driving a real window. */
    private static final class FakeDocument implements ReferenceOpenActions.Document {

        private boolean confirmAnswer = true;
        private String askedAction;
        private boolean entryAnswer = true;
        private BundleEntryInfo shownEntry;
        private boolean selectAnswer = true;
        private boolean wholeBundleAvailable;
        private boolean wholeBundleShown;
        private String selectedPath;
        private LoadedResource shownResource;
        private ServerOrigin shownOrigin;
        private ReferenceTrail.Place place;
        private boolean restoreAnswer = true;
        private String restoredAction;
        private ReferenceTrail.Place restoredPlace;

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
            if (path.startsWith("Bundle.") && wholeBundleAvailable && !wholeBundleShown) {
                return false;
            }
            selectedPath = path;
            return true;
        }

        @Override
        public boolean showWholeBundle() {
            wholeBundleShown = true;
            return wholeBundleAvailable;
        }

        @Override
        public void show(LoadedResource resource, ServerOrigin origin) {
            shownResource = resource;
            shownOrigin = origin;
        }

        @Override
        public ReferenceTrail.Place place() {
            return place;
        }

        @Override
        public boolean restore(ReferenceTrail.Place place, String action) {
            restoredAction = action;
            restoredPlace = place;
            return restoreAnswer;
        }
    }
}
