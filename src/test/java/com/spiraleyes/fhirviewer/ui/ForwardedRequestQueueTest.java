package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.SingleInstance.Request;
import com.spiraleyes.fhirviewer.SingleInstance.RequestKind;

class ForwardedRequestQueueTest {

    private static final Request FIRST_LINK =
            Request.launch("fhirviewer://launch?iss=https%3A%2F%2Fehr.example%2Ffhir&launch=first");
    private static final Request SECOND_LINK =
            Request.launch("fhirviewer://launch?iss=https%3A%2F%2Fehr.example%2Ffhir&launch=second");
    private static final Request FILE =
            Request.file("C:\\data\\patient.json");

    @Test
    void opensImmediatelyWhenNoDialogIsShowing() {
        AtomicBoolean dialogOpen = new AtomicBoolean(false);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        assertEquals(ForwardedRequestQueue.Outcome.OPENED, queue.offer(FIRST_LINK));
        assertEquals(List.of(FIRST_LINK), opened);
        assertFalse(queue.hasPending());
    }

    @Test
    void queuesWhileADialogIsShowing() {
        AtomicBoolean dialogOpen = new AtomicBoolean(true);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        assertEquals(ForwardedRequestQueue.Outcome.QUEUED, queue.offer(FIRST_LINK));
        assertTrue(queue.hasPending());
        assertTrue(opened.isEmpty(), "nothing may open while a dialog is showing");
    }

    @Test
    void opensTheWaitingRequestOnlyAfterTheDialogCloses() {
        AtomicBoolean dialogOpen = new AtomicBoolean(true);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        queue.offer(FIRST_LINK);
        assertEquals(Optional.empty(), queue.drainIfIdle());
        assertTrue(opened.isEmpty(), "a drain while the dialog is showing must wait");
        assertTrue(queue.hasPending());

        dialogOpen.set(false);
        assertEquals(Optional.of(FIRST_LINK), queue.drainIfIdle());
        assertEquals(List.of(FIRST_LINK), opened);
        assertFalse(queue.hasPending());
        assertEquals(Optional.empty(), queue.drainIfIdle(), "a request opens only once");
        assertEquals(List.of(FIRST_LINK), opened);
    }

    @Test
    void newerLinkReplacesTheWaitingOne() {
        AtomicBoolean dialogOpen = new AtomicBoolean(true);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        assertEquals(ForwardedRequestQueue.Outcome.QUEUED, queue.offer(FIRST_LINK));
        assertEquals(ForwardedRequestQueue.Outcome.REPLACED, queue.offer(SECOND_LINK),
                "a new request while one waits must report that it replaced it");
        dialogOpen.set(false);
        queue.drainIfIdle();

        assertEquals(List.of(SECOND_LINK), opened,
                "only the newest launch link should open after the dialog closes");
        assertFalse(queue.hasPending());
    }

    @Test
    void fileRequestWaitsBehindADialogAndNewerRequestWins() {
        AtomicBoolean dialogOpen = new AtomicBoolean(true);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        assertEquals(ForwardedRequestQueue.Outcome.QUEUED, queue.offer(FILE));
        assertEquals(ForwardedRequestQueue.Outcome.REPLACED, queue.offer(SECOND_LINK));
        dialogOpen.set(false);
        queue.drainIfIdle();

        assertEquals(List.of(SECOND_LINK), opened);
        assertEquals(RequestKind.LAUNCH, opened.get(0).kind());
    }

    @Test
    void immediateRequestDropsAStaleWaitingOne() {
        AtomicBoolean dialogOpen = new AtomicBoolean(true);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        assertEquals(ForwardedRequestQueue.Outcome.QUEUED, queue.offer(FIRST_LINK));
        dialogOpen.set(false);
        assertEquals(ForwardedRequestQueue.Outcome.OPENED, queue.offer(SECOND_LINK));

        assertEquals(List.of(SECOND_LINK), opened);
        assertFalse(queue.hasPending());
    }

    @Test
    void clearDropsTheWaitingRequest() {
        AtomicBoolean dialogOpen = new AtomicBoolean(true);
        List<Request> opened = new ArrayList<>();
        ForwardedRequestQueue queue = new ForwardedRequestQueue(dialogOpen::get, opened::add);

        queue.offer(FILE);
        queue.clear();
        dialogOpen.set(false);

        assertFalse(queue.hasPending());
        assertEquals(Optional.empty(), queue.drainIfIdle());
        assertTrue(opened.isEmpty());
    }
}
