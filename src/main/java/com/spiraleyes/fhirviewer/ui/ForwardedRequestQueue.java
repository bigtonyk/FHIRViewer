package com.spiraleyes.fhirviewer.ui;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.spiraleyes.fhirviewer.SingleInstance;

/**
 * Holds a forwarded start request while a dialog is showing, so a second start does not
 * stack another dialog on top of the first.
 *
 * <p>Only the newest waiting request is kept: a user who starts again means the latest
 * file or launch link. When the dialog closes, the caller drains the queue and opens that
 * request.</p>
 */
final class ForwardedRequestQueue {

    /** What happened to a request offered to the queue. */
    enum Outcome {
        /** No dialog was open, so the request was opened immediately. */
        OPENED,
        /** A dialog was open, so the request waits for it to close. */
        QUEUED,
        /** A dialog was open and an older waiting request was replaced by this one. */
        REPLACED
    }

    private final BooleanSupplier dialogOpen;
    private final Consumer<SingleInstance.Request> opener;
    private SingleInstance.Request pending;

    ForwardedRequestQueue(BooleanSupplier dialogOpen, Consumer<SingleInstance.Request> opener) {
        this.dialogOpen = Objects.requireNonNull(dialogOpen, "dialogOpen");
        this.opener = Objects.requireNonNull(opener, "opener");
    }

    /**
     * Offers an incoming request. It opens now when no dialog is showing. Otherwise it is
     * queued, replacing an older waiting request; a request still waiting from before is
     * discarded when the new one opens immediately.
     */
    Outcome offer(SingleInstance.Request request) {
        Objects.requireNonNull(request, "request");
        if (dialogOpen.getAsBoolean()) {
            boolean replaced = pending != null;
            pending = request;
            return replaced ? Outcome.REPLACED : Outcome.QUEUED;
        }
        pending = null;
        opener.accept(request);
        return Outcome.OPENED;
    }

    /**
     * Opens the waiting request when a dialog is no longer showing.
     *
     * @return the request opened, or empty when nothing waited or a dialog is still showing
     */
    Optional<SingleInstance.Request> drainIfIdle() {
        if (pending == null || dialogOpen.getAsBoolean()) {
            return Optional.empty();
        }
        SingleInstance.Request request = pending;
        pending = null;
        opener.accept(request);
        return Optional.of(request);
    }

    /** True while one request waits for its dialog to close. */
    boolean hasPending() {
        return pending != null;
    }

    /** Drops a waiting request, for example when the main window is closing. */
    void clear() {
        pending = null;
    }
}
