package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ResourceNode;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceEditorService;
import com.spiraleyes.fhirviewer.service.SourceEditorService;

import javafx.application.Platform;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;

/**
 * Drives a real {@link DocumentSession} over a real sample and asserts the three things the M1
 * split moved without being able to watch: the dirty flag, the title asterisk and the undo cap.
 *
 * <p>Those were the known gap after steps 5 and 6 - the window was launched and loaded a
 * sample, but nothing edited, so nothing proved that an edit marks the document, that the
 * title says so, or that the history stops where it is documented to. This test closes that
 * gap without a human: the session is built on a real toolkit with its real views, a value is
 * edited, and the state and the title rule the window uses are asserted on the result.</p>
 *
 * <p>Skipped automatically when no display is available, like the server smoke test, so a
 * headless build keeps passing.</p>
 */
class DocumentSessionCheckTest {

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

    private static final String FAMILY_PATH = "Patient.name[0].family";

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
            // Another UI test class started the toolkit first. That is the state this class
            // wants, not a reason to skip.
            Platform.runLater(() -> Platform.setImplicitExit(false));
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

    @Test
    @DisplayName("An edit dirties the document and puts the asterisk in the title")
    void anEditDirtiesTheDocumentAndTitlesIt() throws Exception {
        AtomicInteger editCallbacks = new AtomicInteger();
        AtomicReference<String> failure = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(editCallbacks);
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);

            assertFalse(harness.session.isDirty(),
                    "a freshly loaded sample must not look edited");
            String cleanTitle = harness.session.windowTitle();
            assertFalse(cleanTitle.endsWith("*"),
                    "the title of an unedited resource must not carry an asterisk: " + cleanTitle);
            assertTrue(cleanTitle.contains(harness.session.label()),
                    "the title must name the displayed resource: " + cleanTitle);

            String original = harness.familyValue();
            harness.session.applyValueEdit(harness.node(), "Changed");

            assertTrue(harness.session.isDirty(),
                    "editing a value must mark the document, or Save and the asterisk both lie");
            String dirtyTitle = harness.session.windowTitle();
            assertTrue(dirtyTitle.endsWith(" *"),
                    "the title must mark unsaved changes: " + dirtyTitle);
            assertTrue(editCallbacks.get() > 0,
                    "the edit must fire the enable-state callback, or Undo stays greyed out");
            assertNotEquals(original, harness.familyValue(),
                    "the edit did not reach the displayed resource");

            harness.session.undoEdit();

            assertFalse(harness.session.isDirty(),
                    "undoing the only edit must return the document to clean");
            assertFalse(harness.session.canUndo(), "the history should be empty again");
            assertEquals(original, harness.familyValue(), "undo must restore the value");
            assertFalse(harness.session.windowTitle().endsWith("*"),
                    "the asterisk must go when the document is clean again");
            failure.set("ok");
        });

        assertEquals("ok", failure.get());
    }

    @Test
    @DisplayName("Undo stops at the twenty-edit cap instead of growing without bound")
    void undoStopsAtTheCap() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);
            String original = harness.familyValue();

            for (int edit = 1; edit <= 25; edit++) {
                harness.session.applyValueEdit(harness.node(), "Value" + edit);
            }

            int undos = 0;
            while (harness.session.canUndo() && undos < 100) {
                harness.session.undoEdit();
                undos++;
            }

            assertEquals(20, undos,
                    "the documented depth is twenty, so twenty undos must exhaust the history");
            assertFalse(harness.session.canUndo(), "nothing may remain to undo");
            assertNotEquals(original, harness.familyValue(),
                    "the five oldest snapshots are dropped, so exhausting the history must leave "
                            + "the fifth edit in place rather than the loaded value");
            outcome.set("ok");
        });

        assertEquals("ok", outcome.get());
    }

    @Test
    @DisplayName("Undo keeps the server origin, so the resource can still be written back")
    void undoKeepsTheServerOrigin() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            ServerOrigin origin = ServerOrigin.of("plug", "http://localhost:8080/fhir",
                    "Patient", "sample-patient", "1");
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), origin);
            harness.session.applyValueEdit(harness.node(), "Changed");

            harness.session.undoEdit();

            assertEquals(origin, harness.session.origin(),
                    "undoing an edit must not make a resource loaded from a server look local");
            assertFalse(harness.session.isDirty(),
                    "undoing the only edit must return the document to clean");
            outcome.set("ok");
        });

        assertEquals("ok", outcome.get());
    }

    @Test
    @DisplayName("Undo returns to the Bundle entry that was being edited")
    void undoKeepsTheDisplayedBundleEntry() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_BUNDLE), null);
            BundleEntryInfo observation = harness.fhirService
                    .bundleEntries(harness.session.loaded().getResource()).stream()
                    .filter(entry -> "Observation".equals(entry.resourceType()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the sample has no Observation entry"));
            harness.session.displayBundleEntry(observation);
            assertTrue(harness.session.showingEntry(), "the test needs an entry on screen");

            harness.session.applyValueEdit(harness.nodeOnDisplayed("Observation.status"), "amended");
            assertTrue(harness.session.isDirty(), "editing the entry must dirty the document");

            harness.session.undoEdit();

            assertTrue(harness.session.showingEntry(),
                    "undo must not throw the user out of the Bundle entry they were editing");
            assertEquals("final", harness.nodeOnDisplayed("Observation.status").getValueText(),
                    "undo must restore the value of the entry that is shown");
            assertFalse(harness.session.isDirty(),
                    "undoing the only edit must return the document to clean");
            outcome.set("ok");
        });

        assertEquals("ok", outcome.get());
    }

    @Test
    @DisplayName("Unapplied JSON and XML edits show a mark and are kept unless discard is confirmed")
    void unappliedSourceEditsAreMarkedAndProtected() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);

            String jsonText = harness.json.getText();
            assertFalse(jsonText.isBlank(), "the JSON tab must show the sample");
            assertFalse(harness.json.hasUnappliedEdits(), "fresh text must not be marked");
            assertFalse(harness.json.isEditMarkShown(), "no mark before an edit");
            assertFalse(harness.xml.hasUnappliedEdits(), "fresh XML must not be marked");

            harness.json.setEditorText(jsonText + "\n");
            assertTrue(harness.json.hasUnappliedEdits(), "edited JSON must be marked");
            assertTrue(harness.json.isEditMarkShown(), "the toolbar must show the unapplied mark");
            assertFalse(harness.session.isDirty(), "unapplied text is not an applied edit yet");

            String[] asked = new String[1];
            boolean[] answer = new boolean[1];
            harness.session.setSourceEditConfirmation(action -> {
                asked[0] = action;
                return answer[0];
            });

            // A cancelled prompt on tab switch keeps the text and the tab.
            assertFalse(harness.session.confirmTabSwitch(harness.jsonTab));
            assertEquals("switching tabs", asked[0]);
            assertTrue(harness.json.hasUnappliedEdits(), "a cancelled prompt must keep the text");

            // A cancelled open keeps the resource and the text.
            harness.session.openSample(FhirService.SAMPLE_BUNDLE);
            assertEquals("opening a sample", asked[0]);
            assertEquals("Patient", harness.session.resource().fhirType(),
                    "a cancelled open must not replace the resource");
            assertTrue(harness.json.hasUnappliedEdits(), "a cancelled open must keep the text");

            // A cancelled close keeps the document and the text.
            harness.session.close();
            assertTrue(harness.session.loaded() != null, "a cancelled close must keep the document");
            assertTrue(harness.json.hasUnappliedEdits(), "a cancelled close must keep the text");

            // A confirmed discard on tab switch restores the resource text and drops the mark.
            answer[0] = true;
            assertTrue(harness.session.confirmTabSwitch(harness.jsonTab));
            assertEquals(jsonText, harness.json.getText(),
                    "discarding must restore the resource text");
            assertFalse(harness.json.hasUnappliedEdits());
            assertFalse(harness.json.isEditMarkShown(), "the mark must go when the text matches again");

            // The XML editor gets the same mark and the same protection.
            String xmlText = harness.xml.getText();
            harness.xml.setEditorText(xmlText + "\n");
            assertTrue(harness.xml.hasUnappliedEdits());
            assertTrue(harness.xml.isEditMarkShown());
            answer[0] = false;
            assertFalse(harness.session.confirmTabSwitch(harness.xmlTab));
            assertTrue(harness.xml.hasUnappliedEdits(), "a cancelled switch must keep the XML text");

            // A confirmed discard on close drops the text and closes the document.
            answer[0] = true;
            harness.session.close();
            assertTrue(harness.session.loaded() == null, "close must finish after the discard");
            assertFalse(harness.xml.hasUnappliedEdits());
            assertFalse(harness.xml.isEditMarkShown());
            outcome.set("ok");
        });

        assertEquals("ok", outcome.get());
    }

    @Test
    @DisplayName("Restoring a place in the same Bundle switches entries and keeps edits")
    void restoreInSameBundleKeepsEdits() throws Exception {
        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_BUNDLE), null);
            ReferenceTrail.Place whole = harness.session.place();
            BundleEntryInfo observation = harness.fhirService
                    .bundleEntries(harness.session.loaded().getResource()).stream()
                    .filter(entry -> "Observation".equals(entry.resourceType()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the sample has no Observation entry"));
            harness.session.displayBundleEntry(observation);
            ReferenceTrail.Place entryPlace = harness.session.place();
            harness.session.applyValueEdit(harness.nodeOnDisplayed("Observation.status"),
                    "amended");
            assertTrue(harness.session.isDirty());

            assertTrue(harness.session.restore(whole, "going back"));
            assertFalse(harness.session.showingEntry());
            assertTrue(harness.session.isDirty(),
                    "switching the Bundle entry must keep the edits");

            assertTrue(harness.session.restore(entryPlace, "going forward"));
            assertTrue(harness.session.showingEntry());
            assertEquals("amended",
                    harness.nodeOnDisplayed("Observation.status").getValueText(),
                    "the edited entry is still the edited entry after Back and Forward");
        });
    }

    @Test
    @DisplayName("The Bundle navigator marks the entry on screen after an entry switch or restore")
    void bundleNavigatorFollowsShownEntry() throws Exception {
        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_BUNDLE), null);
            assertNull(harness.bundle.selectedEntry(),
                    "the whole Bundle is on screen at first");
            ReferenceTrail.Place whole = harness.session.place();
            BundleEntryInfo observation = harness.fhirService
                    .bundleEntries(harness.session.loaded().getResource()).stream()
                    .filter(entry -> "Observation".equals(entry.resourceType()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the sample has no Observation entry"));

            harness.session.displayBundleEntry(observation);
            assertNotNull(harness.bundle.selectedEntry(),
                    "the navigator must mark the entry the viewer shows");
            assertEquals("Observation/sample-observation",
                    harness.bundle.selectedEntry().displayName());
            ReferenceTrail.Place entryPlace = harness.session.place();

            assertTrue(harness.session.restore(whole, "going back"));
            assertNull(harness.bundle.selectedEntry(),
                    "Back to the whole Bundle clears the entry mark");
            assertTrue(harness.session.restore(entryPlace, "going forward"));
            assertNotNull(harness.bundle.selectedEntry(),
                    "Forward marks the entry again");
            assertEquals("Observation/sample-observation",
                    harness.bundle.selectedEntry().displayName());
        });
    }

    @Test
    @DisplayName("Restoring another resource asks about unsaved edits and respects the answer")
    void restoreOtherResourceAsksAboutUnsavedEdits() throws Exception {
        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            LoadedResource patient = harness.fhirService.openSample(FhirService.SAMPLE_PATIENT);
            harness.session.show(patient, null);
            ReferenceTrail.Place patientPlace = harness.session.place();
            LoadedResource other = harness.fhirService.openText(
                    "{ \"resourceType\": \"Patient\", \"id\": \"p2\","
                            + " \"name\": [ { \"family\": \"Other\" } ] }", "p2.json");
            harness.session.show(other, null);
            harness.session.applyValueEdit(harness.node(), "Changed");
            assertTrue(harness.session.isDirty());
            List<String> asked = new ArrayList<>();
            boolean[] answer = {false};
            harness.session.setResourceChangeConfirmation(action -> {
                asked.add(action);
                return answer[0];
            });

            assertFalse(harness.session.restore(patientPlace, "going back"));
            assertEquals(List.of("going back"), asked,
                    "the same unsaved-changes rule runs before another resource is shown");
            assertSame(other, harness.session.loaded(), "a cancelled prompt keeps the resource");
            assertTrue(harness.session.isDirty(), "a cancelled prompt keeps the edits");

            answer[0] = true;
            assertTrue(harness.session.restore(patientPlace, "going back"));
            assertSame(patient, harness.session.loaded());
            assertFalse(harness.session.isDirty(),
                    "the earlier resource comes back as it was left");
        });
    }

    @Test
    @DisplayName("The validation source label shows a file name, Unsaved or the server")
    void validationSourceLabelHidesFullPaths() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            harness.session.show(harness.fhirService.openSample(FhirService.SAMPLE_PATIENT), null);
            harness.session.loaded().setSourceName("C:\\Users\\me\\patient.json");
            assertEquals("patient.json", harness.session.validationSourceLabel(),
                    "only the file name is kept, never the full path");

            harness.session.applyValueEdit(harness.node(), "Changed");
            assertEquals("Unsaved", harness.session.validationSourceLabel(),
                    "an edited resource is reported as unsaved");

            Harness serverHarness = new Harness(new AtomicInteger());
            ServerOrigin origin = ServerOrigin.of("plug", "http://localhost:8080/fhir",
                    "Patient", "sample-patient", "1");
            serverHarness.session.show(
                    serverHarness.fhirService.openSample(FhirService.SAMPLE_PATIENT), origin);
            assertEquals("Server " + serverHarness.session.label(),
                    serverHarness.session.validationSourceLabel(),
                    "a server resource names the server resource it came from");
            outcome.set("ok");
        });

        assertEquals("ok", outcome.get());
    }

    private static final String REFERENCE_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "resource": { "resourceType": "Patient", "id": "p1",
                  "contained": [
                    { "resourceType": "Organization", "id": "org1", "name": "Clinic" }
                  ],
                  "managingOrganization": { "reference": "#org1" },
                  "generalPractitioner": [
                    { "reference": "Practitioner/missing" },
                    { "reference": "http://example.org/fhir/Observation/o1" },
                    { "reference": "http://other.example.org/fhir/Practitioner/p3" }
                  ],
                  "link": [ { "other": { "reference": "Observation/o1" } } ] } },
                { "resource": { "resourceType": "Observation", "id": "o1",
                  "status": "final", "code": { "text": "Weight" } } }
              ]
            }
            """;

    @Test
    @DisplayName("Reference elements in the tree carry the status the dialog checks give")
    void referenceElementsInTheTreeShowTheirStatus() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>();

        runOnFxThread(() -> {
            Harness harness = new Harness(new AtomicInteger());
            ServerOrigin origin = ServerOrigin.of("plug", "http://example.org/fhir",
                    "Bundle", "b1", "1");
            harness.session.show(
                    harness.fhirService.openText(REFERENCE_BUNDLE, "bundle.json"), origin);
            BundleEntryInfo patientEntry = harness.fhirService
                    .bundleEntries(harness.session.loaded().getResource()).get(0);
            assertTrue(harness.session.displayBundleEntry(patientEntry),
                    "the Patient entry must be shown before its references can be checked");

            assertEquals(new ResourceTreeView.ReferenceMark("Contained",
                    ResourceTreeView.ReferenceMark.Kind.OK),
                    harness.tree.referenceMark("Patient.managingOrganization"),
                    "a contained reference is marked as contained");
            assertEquals(new ResourceTreeView.ReferenceMark("Missing",
                    ResourceTreeView.ReferenceMark.Kind.ERROR),
                    harness.tree.referenceMark("Patient.generalPractitioner[0]"),
                    "a target that is not in the loaded data is marked as missing");
            assertEquals(new ResourceTreeView.ReferenceMark("In loaded data",
                    ResourceTreeView.ReferenceMark.Kind.OK),
                    harness.tree.referenceMark("Patient.generalPractitioner[1]"),
                    "an absolute reference on the origin server resolves in the loaded data");
            assertEquals(new ResourceTreeView.ReferenceMark("Another server",
                    ResourceTreeView.ReferenceMark.Kind.WARNING),
                    harness.tree.referenceMark("Patient.generalPractitioner[2]"),
                    "a target on another server is marked as external");
            assertEquals(new ResourceTreeView.ReferenceMark("In loaded data",
                    ResourceTreeView.ReferenceMark.Kind.OK),
                    harness.tree.referenceMark("Patient.link[0].other"),
                    "a relative target found in the Bundle entry is marked as resolved");
            assertNull(harness.tree.referenceMark("Patient.id"),
                    "a value that is not a reference gets no mark");

            harness.tree.applyFilter("managingOrganization");
            assertEquals("Contained",
                    harness.tree.referenceMark("Patient.managingOrganization").label(),
                    "filtering the tree must keep the reference marks");
            harness.tree.applyFilter("");

            String text = ResourceTreeView.withReferenceMark("managingOrganization: #org1",
                    new ResourceTreeView.ReferenceMark("Contained",
                            ResourceTreeView.ReferenceMark.Kind.OK));
            assertEquals("managingOrganization: #org1  [Contained]", text,
                    "the cell text must show the status mark next to the reference");
            assertEquals("gender: female",
                    ResourceTreeView.withReferenceMark("gender: female", null),
                    "an element without a mark keeps its plain text");

            assertTrue(harness.session.displayBundleEntry(null),
                    "the whole Bundle can be shown again");
            assertEquals("Missing", harness.tree
                    .referenceMark("Bundle.entry[0].resource.generalPractitioner[0]").label(),
                    "the whole Bundle view marks references with whole-Bundle paths");
            outcome.set("ok");
        });

        assertEquals("ok", outcome.get());
    }

    /** A session over real views and a real sample, with the window's callbacks recorded. */
    private static final class Harness {

        private final FhirService fhirService = new FhirService();
        private final ResourceTreeView tree = new ResourceTreeView();
        private final DetailsView details = new DetailsView();
        private final JsonView json = new JsonView();
        private final XmlView xml = new XmlView();
        private final PrettyView pretty = new PrettyView();
        private final StatusView status = new StatusView();
        private final BundleView bundle = new BundleView();
        private final FhirPathView fhirPath = new FhirPathView();
        private final TabPane documentTabs = new TabPane();
        private final TabPane structureTabs = new TabPane();
        private final Tab treeTab = new Tab("Resource Tree");
        private final Tab bundleTab = new Tab("Bundle");
        private final Tab prettyTab = new Tab("Pretty");
        private final Tab detailsTab = new Tab("Details");
        private final Tab jsonTab = new Tab("JSON");
        private final Tab xmlTab = new Tab("XML");
        private final Tab fhirPathTab = new Tab("FHIRPath");
        private final CheckMenuItem showUnpopulated = new CheckMenuItem("Show unpopulated");

        private final DocumentSession session;

        Harness(AtomicInteger editCallbacks) {
            DocumentViews views = new DocumentViews() {
                @Override
                public ResourceTreeView tree() {
                    return tree;
                }

                @Override
                public DetailsView details() {
                    return details;
                }

                @Override
                public JsonView json() {
                    return json;
                }

                @Override
                public XmlView xml() {
                    return xml;
                }

                @Override
                public PrettyView pretty() {
                    return pretty;
                }

                @Override
                public StatusView status() {
                    return status;
                }

                @Override
                public BundleView bundle() {
                    return bundle;
                }

                @Override
                public FhirPathView fhirPath() {
                    return fhirPath;
                }

                @Override
                public TabPane documentTabs() {
                    return documentTabs;
                }

                @Override
                public TabPane structureTabs() {
                    return structureTabs;
                }

                @Override
                public Tab treeTab() {
                    return treeTab;
                }

                @Override
                public Tab bundleTab() {
                    return bundleTab;
                }

                @Override
                public Tab prettyTab() {
                    return prettyTab;
                }

                @Override
                public Tab detailsTab() {
                    return detailsTab;
                }

                @Override
                public Tab jsonTab() {
                    return jsonTab;
                }

                @Override
                public Tab xmlTab() {
                    return xmlTab;
                }

                @Override
                public Tab fhirPathTab() {
                    return fhirPathTab;
                }

                @Override
                public boolean showUnpopulated() {
                    return showUnpopulated.isSelected();
                }
            };
            session = new DocumentSession(new Stage(), fhirService, new ResourceEditorService(),
                    new SourceEditorService(), new ThemeManager(), views, message -> { },
                    (message, problem) -> {
                        throw new AssertionError(message, problem);
                    },
                    () -> { }, editCallbacks::incrementAndGet, () -> { }, busy -> { }, path -> { });
        }

        /** The family-name node of the sample, found by path in a fresh tree. */
        ResourceNode node() {
            return find(fhirService.buildTree(session.loaded(), true), FAMILY_PATH);
        }

        /** A node of the resource on screen, found by path in a fresh tree. */
        ResourceNode nodeOnDisplayed(String path) {
            return find(fhirService.buildTree(session.resource(), true), path);
        }

        /** The family name the displayed resource currently holds. */
        String familyValue() {
            ResourceNode node = node();
            return node == null ? null : node.getValueText();
        }

        private static ResourceNode find(ResourceNode node, String path) {
            if (node == null) {
                return null;
            }
            if (path.equals(node.getElementInfo().getPath())) {
                return node;
            }
            for (ResourceNode child : node.getChildren()) {
                ResourceNode found = find(child, path);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
    }

    /** Runs the body on the JavaFX thread and rethrows whatever it threw. */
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
        assertTrue(done.await(60, TimeUnit.SECONDS), "the JavaFX thread did not finish in time");
        Throwable problem = thrown.get();
        if (problem instanceof AssertionError assertion) {
            throw assertion;
        }
        if (problem != null) {
            throw new AssertionError("the JavaFX thread failed", problem);
        }
    }
}
