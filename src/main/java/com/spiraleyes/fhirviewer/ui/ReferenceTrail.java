package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.server.ServerOrigin;

/**
 * Small in-memory trail of the places followed through references in one window session.
 *
 * <p>The trail keeps no workspace data and is never saved. Each step is a place the
 * viewer showed: the loaded resource, its server origin and the Bundle entry. Back and
 * Forward ask the document to restore a place, so the unsaved-changes rule lives in
 * one place and a cancelled prompt keeps the current resource.</p>
 */
final class ReferenceTrail {

    /** One place the viewer showed. */
    record Place(LoadedResource loaded, ServerOrigin origin, int entryIndex, String entryName,
            String path, String label) {
    }

    /** What the trail needs from the document to record and restore places. */
    interface Host {

        /** The place the viewer is at now, or {@code null} when nothing is open. */
        Place place();

        /**
         * Shows a place again.
         *
         * @param place  the place to restore
         * @param action the wording for the unsaved-changes question
         * @return {@code false} when the user kept the current resource
         */
        boolean restore(Place place, String action);
    }

    /** How many steps the trail keeps; older steps drop off the start. */
    static final int MAX_STEPS = 20;

    private final List<Place> places = new ArrayList<>();
    private int index = -1;

    /** True when there is an earlier place to go back to. */
    boolean canGoBack() {
        return index > 0;
    }

    /** True when there is a later place to go forward to. */
    boolean canGoForward() {
        return index >= 0 && index < places.size() - 1;
    }

    /**
     * Records a move from the current place to a followed reference target. When the
     * viewer is not where the trail last recorded, for example after another file was
     * opened, the trail starts again from {@code from}.
     */
    void followed(Place from, Place to) {
        if (to == null) {
            return;
        }
        if (index >= 0 && samePlace(places.get(index), to)) {
            return;
        }
        if (from == null) {
            places.clear();
            places.add(to);
            index = 0;
            return;
        }
        if (index < 0 || !samePlace(places.get(index), from)) {
            places.clear();
            places.add(from);
            index = 0;
        }
        while (places.size() > index + 1) {
            places.remove(places.size() - 1);
        }
        places.add(to);
        if (places.size() > MAX_STEPS + 1) {
            places.remove(0);
        }
        index = places.size() - 1;
    }

    /**
     * Goes back one step when the host allows it.
     *
     * @return the place now shown, or {@code null} when there is nowhere to go back to
     *         or the user kept the current resource
     */
    Place back(Host host, String action) {
        if (host == null || !canGoBack()) {
            return null;
        }
        Place target = places.get(index - 1);
        if (!host.restore(target, action)) {
            return null;
        }
        index--;
        return target;
    }

    /**
     * Goes forward one step when the host allows it.
     *
     * @return the place now shown, or {@code null} when there is nowhere to go forward to
     *         or the user kept the current resource
     */
    Place forward(Host host, String action) {
        if (host == null || !canGoForward()) {
            return null;
        }
        Place target = places.get(index + 1);
        if (!host.restore(target, action)) {
            return null;
        }
        index++;
        return target;
    }

    /** Drops the trail when the viewer is not at the place the trail last recorded. */
    void sync(Host host) {
        if (host == null || index < 0) {
            return;
        }
        Place current = host.place();
        if (current == null || !samePlace(places.get(index), current)) {
            places.clear();
            index = -1;
        }
    }

    /** True when two places mean the same viewer location. Selection changes do not count. */
    private static boolean samePlace(Place first, Place second) {
        if (first == second) {
            return true;
        }
        if (first == null || second == null) {
            return false;
        }
        return first.loaded() == second.loaded()
                && Objects.equals(first.origin(), second.origin())
                && first.entryIndex() == second.entryIndex()
                && Objects.equals(first.entryName(), second.entryName());
    }
}
