package com.spiraleyes.fhirviewer.server.smart;

import java.util.Objects;

import com.spiraleyes.fhirviewer.service.scripting.api.SmartApi;
import com.spiraleyes.fhirviewer.service.scripting.api.WritePolicy;

/**
 * The live SMART session shared by every script-facing view and the console's undo helper.
 *
 * <p>Each script binding set gets its own {@link SmartApi} with its own write policy,
 * created through {@link #api(WritePolicy)}. All views read the same session from here,
 * so an update, logout or clear is seen by every view without sharing a mutable write
 * policy between them.</p>
 */
public final class SmartSessionSource {

    private volatile SmartAuthorizationSession session;
    private volatile SmartFhirAccess access;

    public SmartSessionSource() {
    }

    public SmartSessionSource(SmartAuthorizationSession session, SmartFhirAccess access) {
        update(session, access);
    }

    /** Makes {@code session} current for every view, or clears it when {@code null}. */
    public void update(SmartAuthorizationSession session, SmartFhirAccess access) {
        this.session = session;
        this.access = access;
    }

    /** The current session, or {@code null}. */
    public SmartAuthorizationSession session() {
        return session;
    }

    /** The accessor for the current session, or {@code null}. */
    public SmartFhirAccess access() {
        return access;
    }

    /**
     * A script-facing facade over this source with its own write policy. The source is
     * not exposed to scripts, so this is called only by the session holder and console.
     */
    public SmartApi api(WritePolicy policy) {
        return new SmartApi(this, Objects.requireNonNull(policy, "policy"));
    }
}
