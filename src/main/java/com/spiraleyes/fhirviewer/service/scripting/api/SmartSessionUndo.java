package com.spiraleyes.fhirviewer.service.scripting.api;

import java.util.Objects;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.smart.SmartAuthorizationSession;
import com.spiraleyes.fhirviewer.server.smart.SmartFhirAccess;
import com.spiraleyes.fhirviewer.server.smart.SmartSessionSource;
import com.spiraleyes.fhirviewer.server.smart.SmartUrls;

/**
 * Local undo of a journalled SMART write, used only by the console's Undo Last Write action.
 *
 * <p>This is deliberately not part of {@link SmartApi}: the script-facing facade is bound to
 * scripts, and a script must not be able to build an undo plan and write through the
 * session's bearer while the console's write opt-in is off. This helper is never bound in
 * {@code ScriptBindings}; the console checks its write grant and asks for confirmation
 * before calling it.</p>
 */
public final class SmartSessionUndo {

    private final SmartSessionSource source;

    public SmartSessionUndo(SmartSessionSource source) {
        this.source = Objects.requireNonNull(source, "source");
    }

    /**
     * Puts a captured before-image back, as the console's Undo Last Write does.
     *
     * <p>Local recovery only: this is not a script operation, and it deliberately ignores the
     * grant's operation and resource scope so narrowing the scope cannot strand a reversal. It
     * still needs an active session -- the bearer is the only credential -- and only ever
     * writes to the URL that session was granted for, which must be the URL the entry names:
     * a later session for another server must not receive this before-image. The two URLs are
     * compared after normalization, so the same server written with a trailing slash is not
     * mistaken for a different one.</p>
     *
     * <p>An update or patch is reverted with {@code If-Match} naming the version that write
     * produced, because the before-image's own version predates it. A delete is reverted by a
     * restore carrying {@code If-None-Match: *} after trying to check the id is still free, so a
     * resource recreated later is never overwritten; a session that may write but not read
     * still sends that conditional restore, and the server's refusal is what stops it.</p>
     *
     * @param serverBaseUrl the URL the journalled write was made against
     * @param plan the recorded plan, which must carry a before-image
     * @throws ScriptApiException when the session is gone or different, the plan has no
     *         before-image, or the server refuses the recovery write
     */
    public void restoreBeforeImage(String serverBaseUrl, WriteJournal.Undo plan) {
        Objects.requireNonNull(plan, "plan");
        IBaseResource before = plan.before();
        if (before == null) {
            throw new ScriptApiException("No before-image was captured for this write.");
        }
        if (plan.resourceType() == null || plan.resourceId() == null) {
            throw new ScriptApiException("The write has no resource id to restore.");
        }
        SmartAuthorizationSession current = undoSession(serverBaseUrl);
        SmartFhirAccess access = source.access();
        String type = plan.resourceType();
        String id = plan.resourceId();
        boolean restoring = "delete".equals(plan.operation());
        if (restoring) {
            requireStillAbsent(current, type, id);
        }
        try {
            if (restoring) {
                access.restore(current, before);
            } else {
                access.update(current, before, plan.versionId());
            }
        } catch (ServerOperationException refused) {
            if (restoring && refused.kind() == ServerOperationException.Kind.CONFLICT) {
                throw new ScriptApiException(type + "/" + id + " was taken by a new resource"
                        + " before the restore arrived (" + refused.getMessage() + "), so the"
                        + " undo wrote nothing and will not overwrite it.", refused);
            }
            throw new ScriptApiException("Undo failed: " + refused.getMessage(), refused);
        }
    }

    /**
     * Removes the resource a create made, as the console's Undo Last Write does.
     *
     * <p>The counterpart of {@link #restoreBeforeImage} for the one write with no
     * before-image: local recovery rather than a script operation, so it ignores the grant's
     * operation and resource scope, and it needs an active session for the URL the create went
     * through because that bearer is the only credential. The delete carries the version the
     * create produced as {@code If-Match}, so a resource someone has replaced at that id since
     * is left alone and the server's refusal is reported instead of removing it.</p>
     *
     * @param serverBaseUrl the URL the journalled create was made against
     * @param plan the recorded plan, which must carry the id the create returned
     * @throws ScriptApiException when the session is gone or different, the plan has no id,
     *         or the server refuses the delete
     */
    public void deleteCreated(String serverBaseUrl, WriteJournal.Undo plan) {
        Objects.requireNonNull(plan, "plan");
        if (plan.resourceType() == null || plan.resourceId() == null) {
            throw new ScriptApiException("The created resource id is unknown.");
        }
        SmartAuthorizationSession current = undoSession(serverBaseUrl);
        try {
            source.access().delete(current, plan.resourceType(), plan.resourceId(),
                    plan.versionId());
        } catch (ServerOperationException refused) {
            if (refused.kind() == ServerOperationException.Kind.CONFLICT) {
                throw new ScriptApiException(plan.resourceType() + "/" + plan.resourceId()
                        + " changed after the create (" + refused.getMessage() + "), so the"
                        + " undo deleted nothing and will not remove a newer resource.", refused);
            }
            throw new ScriptApiException("Undo failed: " + refused.getMessage(), refused);
        }
    }

    /**
     * The session an undo may use: the one the journalled write was made through, still
     * active, for the same server. A session since authorized for another URL never receives
     * this write's recovery request.
     */
    private SmartAuthorizationSession undoSession(String serverBaseUrl) {
        SmartAuthorizationSession current = source.session();
        String currentUrl = current != null && !current.needsReauthorization()
                ? current.fhirBaseUrl() : null;
        if (currentUrl == null || source.access() == null) {
            throw new ScriptApiException(
                    "No active SMART session, so its write cannot be undone here.");
        }
        if (!sameServer(currentUrl, serverBaseUrl)) {
            throw new ScriptApiException("The active SMART session is not the one that made this"
                    + " write (it is authorized for " + currentUrl + "), so this write cannot be"
                    + " undone here.");
        }
        return current;
    }

    /**
     * Cancels restoring a deleted resource when a readable id is already occupied again.
     *
     * <p>The boundary is the conditional write, not this read: the restore carries
     * {@code If-None-Match: *}, so the server refuses an id that something took between the
     * read and the write -- the one gap a read alone can only narrow. The read therefore only
     * makes the usual answer readable instead of a bare {@code 412}; it must never be able to
     * block the restore. A session may hold write scope without read scope, and a delete such
     * a session could have made must stay revertible, so a refused or failed read falls
     * through to the conditional write and the server decides.</p>
     */
    private void requireStillAbsent(SmartAuthorizationSession current, String type, String id) {
        boolean present;
        try {
            present = source.access().read(current, type, id).isPresent();
        } catch (ServerOperationException unreadable) {
            // Not permitted, or not answered: the token may still write, so the conditional
            // restore is sent. Diagnostics already recorded the failed read.
            return;
        }
        if (present) {
            throw new ScriptApiException(type + "/" + id + " exists again, so restoring the"
                    + " before-image would overwrite a resource created after the delete."
                    + " Nothing was sent.");
        }
    }

    /**
     * True when both base URLs name the same server, compared after the normalization the
     * bearer's destination goes through. A URL that cannot be normalized matches nothing.
     */
    private static boolean sameServer(String one, String other) {
        try {
            return SmartUrls.normalizeFhirBase(one).equals(SmartUrls.normalizeFhirBase(other));
        } catch (IllegalArgumentException unusable) {
            return false;
        }
    }
}
