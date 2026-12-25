package com.spiraleyes.fhirviewer;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;

/**
 * Holds forwarded start requests that arrive before the main window is ready.
 *
 * <p>The listener starts before the (slow) window build. Requests received in that
 * window wait here in arrival order, so the first request is not lost and the window
 * sees them once it exists. After {@link #markReady()}, later requests pass straight
 * through to the caller.</p>
 */
final class StartupForwarding {

    private final Object lock = new Object();
    private final ArrayDeque<SingleInstance.Request> pending = new ArrayDeque<>();
    private boolean ready;

    /**
     * Offers one request received on the listener thread.
     *
     * @return {@code true} when the window is ready and the caller should deliver it,
     *         or {@code false} when it was queued for delivery after startup
     */
    boolean accept(SingleInstance.Request request) {
        Objects.requireNonNull(request, "request");
        synchronized (lock) {
            if (!ready) {
                pending.addLast(request);
                return false;
            }
            return true;
        }
    }

    /**
     * Marks the window ready and returns the queued requests in arrival order.
     *
     * @return the requests that arrived before the window was ready
     */
    List<SingleInstance.Request> markReady() {
        synchronized (lock) {
            ready = true;
            List<SingleInstance.Request> waiting = List.copyOf(pending);
            pending.clear();
            return waiting;
        }
    }
}
