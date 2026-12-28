package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ResourceFormat;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirService;

/**
 * Pure tests for the reference trail: Back and Forward move through followed places, and
 * a cancelled restore keeps the position.
 */
class ReferenceTrailTest {

    private final FhirService fhirService = new FhirService();
    private final FakeHost host = new FakeHost();
    private final ReferenceTrail trail = new ReferenceTrail();

    @Test
    @DisplayName("Back and Forward walk through the followed references")
    void backAndForwardWalkTheTrail() {
        LoadedResource bundle = bundle();
        ReferenceTrail.Place whole = place(bundle, -1, null);
        ReferenceTrail.Place observation = place(bundle, 1, "Observation/o1");
        host.current = whole;

        trail.followed(whole, observation);
        host.current = observation;

        assertTrue(trail.canGoBack());
        assertFalse(trail.canGoForward());

        ReferenceTrail.Place back = trail.back(host, "going back");
        assertEquals(whole, back);
        assertEquals("going back", host.askedAction,
                "Back uses the same unsaved-changes wording rule as Open");
        assertFalse(trail.canGoBack());
        assertTrue(trail.canGoForward());

        host.current = whole;
        ReferenceTrail.Place forward = trail.forward(host, "going forward");
        assertEquals(observation, forward);
        assertEquals("going forward", host.askedAction);
        assertTrue(trail.canGoBack());
        assertFalse(trail.canGoForward());
    }

    @Test
    @DisplayName("A cancelled restore keeps the current resource and the trail position")
    void cancelledRestoreKeepsPosition() {
        LoadedResource bundle = bundle();
        ReferenceTrail.Place whole = place(bundle, -1, null);
        ReferenceTrail.Place observation = place(bundle, 1, "Observation/o1");
        host.current = whole;
        trail.followed(whole, observation);
        host.current = observation;
        host.restoreAnswer = false;

        assertNull(trail.back(host, "going back"),
                "a cancelled prompt must not report a completed Back");
        assertEquals("going back", host.askedAction);
        assertTrue(trail.canGoBack(), "Back is still offered after the cancel");
        assertEquals(observation, host.current, "the current resource stays");
    }

    @Test
    @DisplayName("Following a new reference after Back drops the old Forward entries")
    void newFollowDropsForwardEntries() {
        LoadedResource bundle = bundle();
        ReferenceTrail.Place whole = place(bundle, -1, null);
        ReferenceTrail.Place observation = place(bundle, 1, "Observation/o1");
        ReferenceTrail.Place patient = place(bundle, 0, "Patient/p1");
        host.current = whole;

        trail.followed(whole, observation);
        host.current = observation;
        trail.followed(observation, patient);
        host.current = patient;
        assertEquals(observation, trail.back(host, "going back"));
        host.current = observation;
        assertEquals(whole, trail.back(host, "going back"));
        host.current = whole;
        assertEquals(observation, trail.forward(host, "going forward"));
        host.current = observation;

        trail.followed(observation, patient);
        host.current = patient;
        assertFalse(trail.canGoForward(), "the old forward entry is replaced");

        assertEquals(observation, trail.back(host, "going back"));
        host.current = observation;
        assertEquals(whole, trail.back(host, "going back"));
    }

    @Test
    @DisplayName("A trail that does not match the viewer starts again instead of crossing resources")
    void staleTrailStartsAgain() {
        LoadedResource bundle = bundle();
        LoadedResource other = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p9\" }", "other.json");
        ReferenceTrail.Place whole = place(bundle, -1, null);
        ReferenceTrail.Place observation = place(bundle, 1, "Observation/o1");
        ReferenceTrail.Place elsewhere = place(other, -1, null);
        host.current = whole;
        trail.followed(whole, observation);
        host.current = observation;

        // The user opened another file outside the trail, then followed a reference there.
        ReferenceTrail.Place arrived = new ReferenceTrail.Place(other, null, -1, null, null,
                "Patient/p9");
        trail.followed(elsewhere, arrived);
        host.current = arrived;

        assertEquals(elsewhere, trail.back(host, "going back"),
                "Back returns to the file the chain started from");
        host.current = elsewhere;
        assertFalse(trail.canGoBack(), "the old Bundle chain is not crossed");
    }

    @Test
    @DisplayName("Back and Forward do nothing when there is nowhere to go")
    void emptyTrailHasNoSteps() {
        assertFalse(trail.canGoBack());
        assertFalse(trail.canGoForward());
        assertNull(trail.back(host, "going back"));
        assertNull(trail.forward(host, "going forward"));
        assertTrue(host.restored.isEmpty());
    }

    @Test
    @DisplayName("Sync drops the trail when the viewer shows something else")
    void syncDropsStaleTrail() {
        LoadedResource bundle = bundle();
        ReferenceTrail.Place whole = place(bundle, -1, null);
        ReferenceTrail.Place observation = place(bundle, 1, "Observation/o1");
        host.current = whole;
        trail.followed(whole, observation);
        host.current = observation;
        trail.sync(host);
        assertTrue(trail.canGoBack(), "still in sync");

        host.current = place(bundle, 2, "Observation/o3");
        trail.sync(host);
        assertFalse(trail.canGoBack());
        assertFalse(trail.canGoForward());
    }

    private LoadedResource bundle() {
        return fhirService.openSample(FhirService.SAMPLE_BUNDLE);
    }

    private static ReferenceTrail.Place place(LoadedResource loaded, int entryIndex,
            String entryName) {
        return new ReferenceTrail.Place(loaded, null, entryIndex, entryName, null,
                entryName == null ? loaded.getDisplayName() : entryName);
    }

    /** Remembers places and answers the restore question the way the document would. */
    private static final class FakeHost implements ReferenceTrail.Host {

        private ReferenceTrail.Place current;
        private boolean restoreAnswer = true;
        private String askedAction;
        private final List<ReferenceTrail.Place> restored = new ArrayList<>();

        @Override
        public ReferenceTrail.Place place() {
            return current;
        }

        @Override
        public boolean restore(ReferenceTrail.Place place, String action) {
            askedAction = action;
            if (!restoreAnswer) {
                return false;
            }
            restored.add(place);
            current = place;
            return true;
        }
    }
}
