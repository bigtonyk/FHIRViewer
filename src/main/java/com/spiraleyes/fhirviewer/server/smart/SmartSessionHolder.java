package com.spiraleyes.fhirviewer.server.smart;

import com.spiraleyes.fhirviewer.service.scripting.api.SmartApi;
import com.spiraleyes.fhirviewer.service.scripting.api.SmartSessionUndo;
import com.spiraleyes.fhirviewer.service.scripting.api.WritePolicy;

/**
 * The one authorized SMART session the application currently holds, shared by the
 * Workbench and the Scripting Console.
 *
 * <p>The Workbench is modal, so a console cannot be open at the same time as it. Keeping
 * the session here is what lets a script run after the Workbench closes: the token stays in
 * memory for the life of the application, is never written to disk, and is replaced or
 * cleared as the Workbench authorizes or logs out.</p>
 *
 * <p>Each caller gets its own policy-scoped {@link SmartApi} over the shared session, so a
 * read-only suite never shares the console's write-enabled facade. Undo is a separate
 * helper that is never bound to scripts.</p>
 */
public final class SmartSessionHolder {

    private final SmartSessionSource source = new SmartSessionSource();
    private final SmartSessionUndo undo = new SmartSessionUndo(source);

    /** Makes {@code session} the current one and exposes it to scripts. */
    public synchronized void set(SmartAuthorizationSession session, SmartFhirAccess access) {
        source.update(session, access);
    }

    /** Drops the current session, so scripts see no active SMART session. */
    public synchronized void clear() {
        set(null, null);
    }

    /** The current session, or {@code null}. */
    public synchronized SmartAuthorizationSession session() {
        return source.session();
    }

    /** The accessor that may read through {@link #session()}, or {@code null}. */
    public synchronized SmartFhirAccess access() {
        return source.access();
    }

    /** A read-only script-facing facade over the current session. */
    public SmartApi api() {
        return source.api(WritePolicy.READ_ONLY);
    }

    /** A script-facing facade over the current session with its own write policy. */
    public SmartApi api(WritePolicy policy) {
        return source.api(policy);
    }

    /** Local undo of journalled SMART writes; never bound to scripts. */
    public SmartSessionUndo undo() {
        return undo;
    }
}
