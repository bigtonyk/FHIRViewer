package com.spiraleyes.fhirviewer.server.smart;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.server.FhirServerPlugin;
import com.spiraleyes.fhirviewer.server.FhirServerPluginRegistry;
import com.spiraleyes.fhirviewer.server.PatchFormat;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.server.ServerSession;
import com.spiraleyes.fhirviewer.server.ServerWriteResult;
import com.spiraleyes.fhirviewer.ui.ServerErrors;

/**
 * The authorized FHIR reads and writes a SMART session enables, and only ever against the
 * server that granted the session.
 *
 * <p>This is Phase 04's operation surface. It sends no token of its own: every call
 * builds a fresh {@link ServerSession} whose base URL is derived from the
 * {@link SmartAuthorizationSession}'s own {@code fhirBaseUrl} — never from user input and
 * never from any other configured server — and whose authentication is a
 * {@link SmartBearerAuthorization} carved out of that same session. The session, the URL
 * and the token therefore travel together as one unit, which is what makes "the token
 * only reaches the intended server" a structural property rather than a rule someone has
 * to remember.</p>
 *
 * <p>The session is never stored here: this object is stateless and reusable, two
 * sessions never share state, and nothing survives a logout because the session itself
 * holds the token. A logged-out session is refused before a socket opens. A token that
 * has expired, or is about to, is renewed first when the session holds a refresh token,
 * and refused otherwise, so a stale token is never sent and a failure is reported as
 * "authorize again" rather than as a confusing 401. A 401 from the server is answered
 * with one renewal and one retry, since a token can be revoked before its stated expiry;
 * any further 401, and every 403, passes through as its own
 * {@link ServerOperationException.Kind} with the server's explanation.</p>
 *
 * <p>Reads go through the application's existing {@link FhirServerPlugin} registry, so
 * an authorized read and an unauthenticated one differ in exactly one respect: which
 * authentication the session carries. No second FHIR client stack exists.</p>
 */
public final class SmartFhirAccess {

    /**
     * How close to its stated expiry a token is renewed rather than sent: enough to cover
     * a slow request and modest clock skew, short against Smile CDR's sixty-second tokens.
     */
    static final Duration RENEWAL_MARGIN = Duration.ofSeconds(15);

    /** FHIR resource type names start uppercase and continue with letters. */
    private static final java.util.regex.Pattern RESOURCE_TYPE =
            java.util.regex.Pattern.compile("[A-Z][A-Za-z]+");

    /** FHIR resource ids: 1 to 64 characters from letters, digits, hyphen and dot. */
    private static final java.util.regex.Pattern RESOURCE_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9\\-.]{1,64}");


    private final FhirServerPluginRegistry registry;
    private final SmartDiagnostics diagnostics;
    private final SmartTokenExchangeService tokenExchange;

    /**
     * @param registry the plugin registry that serves the session's server; never
     *                 {@code null}. The application's real registry is used in
     *                 production, so a vendor plugin still answers its own servers.
     */
    public SmartFhirAccess(FhirServerPluginRegistry registry) {
        this(registry, new SmartDiagnostics());
    }

    /**
     * @param registry the plugin registry that serves the session's server; never
     *                 {@code null}
     * @param diagnostics the diagnostic recorder; never {@code null}
     */
    SmartFhirAccess(FhirServerPluginRegistry registry, SmartDiagnostics diagnostics) {
        this(registry, diagnostics, new SmartTokenExchangeService());
    }

    /**
     * @param registry the plugin registry that serves the session's server; never
     *                 {@code null}
     * @param diagnostics the diagnostic recorder; never {@code null}
     * @param tokenExchange the token client sessions renew through; never {@code null}
     */
    SmartFhirAccess(FhirServerPluginRegistry registry, SmartDiagnostics diagnostics,
            SmartTokenExchangeService tokenExchange) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.tokenExchange = Objects.requireNonNull(tokenExchange, "tokenExchange");
    }

    /**
     * Reads the patient context the server put in the token, when there is one.
     *
     * <p>This is the Phase 04 minimal operation: a launch that granted a patient context
     * can fetch that patient directly. A launch with no patient context is not a failure
     * and not an error — standalone launches and launches with only identity scopes
     * legitimately have none — so that case returns empty without opening a socket, and
     * the caller is expected to say so rather than imply something is broken.</p>
     *
     * @param session the authorized session; never {@code null}
     * @return the granted patient, or empty when the launch carried no patient context
     * @throws ServerOperationException when the read fails: an expired or logged-out
     *         session, a {@code 401} meaning the token is no longer accepted, a
     *         {@code 403} meaning the scopes do not cover this read, or a transport
     *         failure
     */
    public Optional<IBaseResource> patient(SmartAuthorizationSession session)
            throws ServerOperationException {
        Objects.requireNonNull(session, "session");
        requireUsable(session);
        String patientId = session.patient();
        if (patientId == null || patientId.isBlank()) {
            return Optional.empty();
        }
        String validId = requireId(patientId);
        return recorded(session, "Reading the patient context through the authorized session",
                "GET " + session.fhirBaseUrl() + "/Patient/" + validId,
                () -> readGranted(session, "Patient", validId));
    }

    /**
     * Reads one resource by type and id through the authorized session.
     *
     * <p>The general form of {@link #patient(SmartAuthorizationSession)}, offered so an
     * identity-scoped launch can fetch its {@code sub} or any other resource the granted
     * scopes cover. The scopes decide, not this class: a {@code 403} is reported exactly
     * as the server gave it, never retried and never worked around.</p>
     *
     * @param session the authorized session; never {@code null}
     * @param resourceType the FHIR resource type, for example {@code Patient}
     * @param resourceId the server-assigned id
     * @return the resource, or empty when the server says it does not exist
     * @throws ServerOperationException when the read fails; a {@code 404} is empty
     *         rather than thrown because "no such resource" is an answer, not a fault
     */
    public Optional<IBaseResource> read(SmartAuthorizationSession session,
            String resourceType, String resourceId) throws ServerOperationException {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(resourceType, "resourceType");
        Objects.requireNonNull(resourceId, "resourceId");
        String type = requireType(resourceType);
        String id = requireId(resourceId);
        requireUsable(session);
        return recorded(session, "Reading " + type + " through the authorized session",
                "GET " + session.fhirBaseUrl() + "/" + type + "/" + id,
                () -> readGranted(session, type, id));
    }

    /**
     * Creates a resource through the authorized session.
     *
     * <p>The session's scopes decide whether its token may create this type: a refusal is
     * the server's {@code 403}, reported unchanged. Nothing here retries or works around a
     * scope, and the request can only go to the session's own FHIR base URL.</p>
     *
     * @param session the authorized session; never {@code null}
     * @param resource the resource to create, with its type set
     * @return the id and version the server assigned
     * @throws ServerOperationException when the session cannot be used, the scopes refuse
     *         the create, or the transport fails
     */
    public ServerWriteResult create(SmartAuthorizationSession session, IBaseResource resource)
            throws ServerOperationException {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(resource, "resource");
        String type = requireType(resource.fhirType());
        requireUsable(session);
        return recorded(session, "Creating " + type + " through the authorized session",
                "POST " + session.fhirBaseUrl() + "/" + type, () -> {
                    ServerSession serverSession = sessionFor(session);
                    return pluginFor(serverSession, session).create(serverSession, resource);
                });
    }

    /**
     * Replaces a resource through the authorized session.
     *
     * @param session the authorized session; never {@code null}
     * @param resource the resource to update; its id is required and decides the URL
     * @param versionId the {@code meta.versionId} last seen, or {@code null} for no
     *                  {@code If-Match}
     * @return the id and version the server now reports
     * @throws ServerOperationException when the session cannot be used, the scopes refuse
     *         the update, the server reports a conflict, or the transport fails
     */
    public ServerWriteResult update(SmartAuthorizationSession session, IBaseResource resource,
            String versionId) throws ServerOperationException {
        return replace(session, resource, "Updating", versionId, false);
    }

    /**
     * Applies a partial update through the authorized session.
     *
     * @param session the authorized session; never {@code null}
     * @param resourceType the FHIR resource type
     * @param resourceId the server-assigned id
     * @param body the patch document, already written in {@code format}
     * @param format the patch format the body is written in
     * @param versionId the {@code meta.versionId} last seen, or {@code null} for no
     *                  {@code If-Match}
     * @return the id and version the server now reports
     * @throws ServerOperationException when the session cannot be used, the scopes refuse
     *         the patch, the server reports a conflict, or the transport fails
     */
    public ServerWriteResult patch(SmartAuthorizationSession session, String resourceType,
            String resourceId, String body, PatchFormat format, String versionId)
            throws ServerOperationException {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(format, "format");
        String type = requireType(resourceType);
        String id = requireId(resourceId);
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("A patch body is required and must not be blank.");
        }
        requireUsable(session);
        return recorded(session, "Patching " + type + "/" + id + " through the authorized session",
                "PATCH " + session.fhirBaseUrl() + "/" + type + "/" + id, () -> {
                    ServerSession serverSession = sessionFor(session);
                    return pluginFor(serverSession, session).patch(serverSession,
                            originFor(serverSession, type, id, versionId), body, format);
                });
    }

    /**
     * Deletes a resource through the authorized session.
     *
     * @param session the authorized session; never {@code null}
     * @param resourceType the FHIR resource type
     * @param resourceId the server-assigned id
     * @param versionId the {@code meta.versionId} last seen, or {@code null} for no
     *                  {@code If-Match}
     * @throws ServerOperationException when the session cannot be used, the scopes refuse
     *         the delete, or the transport fails
     */
    public void delete(SmartAuthorizationSession session, String resourceType, String resourceId,
            String versionId) throws ServerOperationException {
        Objects.requireNonNull(session, "session");
        String type = requireType(resourceType);
        String id = requireId(resourceId);
        requireUsable(session);
        recorded(session, "Deleting " + type + "/" + id + " through the authorized session",
                "DELETE " + session.fhirBaseUrl() + "/" + type + "/" + id, () -> {
                    ServerSession serverSession = sessionFor(session);
                    pluginFor(serverSession, session).delete(serverSession,
                            originFor(serverSession, type, id, versionId));
                    return null;
                });
    }

    /**
     * Puts a resource a delete removed back through the authorized session.
     *
     * <p>The write carries {@code If-None-Match: *} instead of an {@code If-Match}: the
     * version the delete removed no longer exists, so the only safe condition is that the id
     * is still free. A server that has recreated something under it answers {@code 412},
     * reported unchanged, so this recovery write never overwrites a newer resource.</p>
     *
     * @param session the authorized session; never {@code null}
     * @param resource the resource to put back, with the type and id it had before the delete
     * @return the id and version the server now reports
     * @throws ServerOperationException when the session cannot be used, the scopes refuse the
     *         write, the id is occupied, or the transport fails
     */
    public ServerWriteResult restore(SmartAuthorizationSession session, IBaseResource resource)
            throws ServerOperationException {
        return replace(session, resource, "Restoring", null, true);
    }

    /**
     * PUTs a resource through the authorized session and records the attempt.
     *
     * <p>An update and a restore differ only in their precondition: an update names the version
     * it replaces with {@code If-Match}, and a restore carries {@code If-None-Match: *} because
     * the version it puts back no longer exists on the server.</p>
     *
     * @param activity the verb the diagnostics name, "Updating" or "Restoring"
     * @param versionId the version to match, or {@code null} for no {@code If-Match}
     * @param requireAbsence whether the write may only apply to an unused id
     */
    private ServerWriteResult replace(SmartAuthorizationSession session, IBaseResource resource,
            String activity, String versionId, boolean requireAbsence)
            throws ServerOperationException {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(resource, "resource");
        String type = requireType(resource.fhirType());
        IIdType id = resource.getIdElement();
        if (id == null || !id.hasIdPart()) {
            throw new IllegalArgumentException("A write needs a resource with a server id.");
        }
        String resourceId = requireId(id.getIdPart());
        requireUsable(session);
        return recorded(session, activity + " " + type + "/" + resourceId
                + " through the authorized session",
                "PUT " + session.fhirBaseUrl() + "/" + type + "/" + resourceId, () -> {
                    ServerSession serverSession = sessionFor(session);
                    ServerOrigin origin = originFor(serverSession, type, resourceId, versionId);
                    return pluginFor(serverSession, session).update(serverSession, resource,
                            requireAbsence ? origin.requiringAbsence() : origin);
                });
    }

    private static String requireType(String resourceType) {
        if (resourceType == null || resourceType.isBlank()) {
            throw new IllegalArgumentException("A resource type is required.");
        }
        String type = resourceType.strip();
        if (!RESOURCE_TYPE.matcher(type).matches()) {
            throw new IllegalArgumentException("The resource type \"" + type
                    + "\" is not a FHIR resource type name, for example Patient.");
        }
        return type;
    }

    private static String requireId(String resourceId) {
        if (resourceId == null || resourceId.isBlank()) {
            throw new IllegalArgumentException("A resource id is required.");
        }
        String id = resourceId.strip();
        if (!RESOURCE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("The resource id \"" + id
                    + "\" is not a valid FHIR id (letters, digits, hyphen and dot only).");
        }
        return id;
    }

    /** The origin a write is addressed to, always on this session's own server. */
    private static ServerOrigin originFor(ServerSession serverSession, String resourceType,
            String resourceId, String versionId) {
        return ServerOrigin.of(serverSession.server().pluginId(), serverSession.server().baseUrl(),
                resourceType, resourceId,
                versionId == null || versionId.isBlank() ? null : versionId.strip());
    }

    /**
     * The plugin that serves this session's server, or a clear refusal: a build without one
     * cannot send the session's token anywhere, which is not the session's fault.
     */
    private FhirServerPlugin pluginFor(ServerSession serverSession,
            SmartAuthorizationSession session) throws ServerOperationException {
        FhirServerPlugin plugin = registry.pluginFor(serverSession.server());
        if (plugin == null) {
            throw new ServerOperationException(ServerOperationException.Kind.UNSUPPORTED,
                    "No plugin in this build can talk to " + session.fhirBaseUrl()
                            + ", so the authorized request cannot be sent.");
        }
        return plugin;
    }

    /**
     * Runs one authorized call, recording that it started and how it ended.
     *
     * <p>Only the method, the URL and the status are recorded: request bodies and tokens
     * never reach the diagnostics, which are shown on screen.</p>
     */
    private <T> T recorded(SmartAuthorizationSession session, String activity, String detail,
            GrantedCall<T> call) throws ServerOperationException {
        Instant started = Instant.now();
        diagnostics.record(SmartDiagnosticsEvent.Phase.FHIR_ACCESS,
                SmartDiagnosticsEvent.Kind.REQUEST_STARTED, activity, detail);
        try {
            T result;
            String sent = session.accessToken();
            try {
                result = call.call();
            } catch (ServerOperationException refused) {
                // A 401 means the request was not processed, so one retry with a renewed
                // token is safe for a write as well as a read. Only one: a second 401 is
                // the server's answer, not a stale token.
                if (refused.kind() != ServerOperationException.Kind.UNAUTHORIZED
                        || !session.canRefresh()) {
                    throw refused;
                }
                renew(session, sent, "the server refused the access token (HTTP 401)");
                result = call.call();
            }
            long elapsedMillis = Duration.between(started, Instant.now()).toMillis();
            diagnostics.record(SmartDiagnosticsEvent.Phase.FHIR_ACCESS,
                    SmartDiagnosticsEvent.Kind.REQUEST_COMPLETED, activity,
                    "elapsed=" + elapsedMillis + "ms");
            return result;
        } catch (ServerOperationException failure) {
            long elapsedMillis = Duration.between(started, Instant.now()).toMillis();
            diagnostics.record(SmartDiagnosticsEvent.Phase.FHIR_ACCESS,
                    SmartDiagnosticsEvent.Kind.FAILED,
                    activity + " failed: " + ServerErrors.redact(failure.getMessage()),
                    "status=" + failure.httpStatus() + ", elapsed=" + elapsedMillis + "ms");
            throw failure;
        }
    }

    /** One authorized request, so a caller can supply a lambda that may throw. */
    @FunctionalInterface
    private interface GrantedCall<T> {
        T call() throws ServerOperationException;
    }

    /**
     * Refuses a session that must not send its token, before any socket opens.
     *
     * <p>Two cases, each with its own message, because they call for different actions:
     * a logged-out session has no token at all and must be re-authorized, and an expired
     * one still holds a token the server will reject — sending it would produce a 401
     * that looks like a permissions problem when the truth is "authorize again". Saying
     * it here is also what keeps the failure off any wire: nothing is transmitted.</p>
     */
    private void requireUsable(SmartAuthorizationSession session)
            throws ServerOperationException {
        if (session.isLoggedOut()) {
            throw new ServerOperationException(ServerOperationException.Kind.UNAUTHORIZED,
                    "This session was logged out, so it has no access token to send. "
                            + "Authorize again before reading.");
        }
        if (session.expiresWithin(RENEWAL_MARGIN) && session.canRefresh()) {
            renew(session, session.accessToken(), "the access token "
                    + (session.isExpired() ? "has expired" : "is about to expire"));
        }
        if (session.isExpired()) {
            throw new ServerOperationException(ServerOperationException.Kind.UNAUTHORIZED,
                    "The access token has expired. Authorize again to get a new session."
                            + (session.refreshToken().isEmpty()
                                    ? " The server issued no refresh token; request the "
                                            + "offline_access or online_access scope to let "
                                            + "the session renew itself."
                                    : ""));
        }
    }

    /**
     * Renews the session's access token, recording why and how it went.
     *
     * <p>A refusal becomes {@code UNAUTHORIZED} with "authorize again", since the session
     * has dropped its refresh token and only a new authorization can help; a network
     * failure keeps its own kind, because the same renewal may work once the server can
     * be reached.</p>
     *
     * @param staleToken the access token found wanting, so a renewal another thread
     *                   already made is not repeated
     * @param reason why the renewal is needed, for the diagnostics
     */
    private void renew(SmartAuthorizationSession session, String staleToken, String reason)
            throws ServerOperationException {
        diagnostics.record(SmartDiagnosticsEvent.Phase.SESSION,
                SmartDiagnosticsEvent.Kind.REFRESH_STARTED,
                "Renewing the session with its refresh token", reason);
        try {
            if (!session.refresh(tokenExchange, staleToken)) {
                throw new ServerOperationException(ServerOperationException.Kind.UNAUTHORIZED,
                        "The session could not be renewed. Authorize again.");
            }
        } catch (SmartAuthorizationException failed) {
            diagnostics.record(SmartDiagnosticsEvent.Phase.SESSION,
                    SmartDiagnosticsEvent.Kind.REFRESH_FAILED,
                    "Session renewal failed: " + ServerErrors.redact(failed.getMessage()), null);
            boolean refused =
                    failed.kind() == SmartAuthorizationException.Kind.TOKEN_EXCHANGE_FAILED;
            throw new ServerOperationException(refused
                    ? ServerOperationException.Kind.UNAUTHORIZED
                    : ServerOperationException.Kind.UNREACHABLE,
                    "The session could not be renewed: " + failed.getMessage()
                            + (refused ? " Authorize again." : ""), failed);
        }
        diagnostics.record(SmartDiagnosticsEvent.Phase.SESSION,
                SmartDiagnosticsEvent.Kind.REFRESHED,
                "Session renewed with a new access token",
                session.expiresAt().map(at -> "expires " + at).orElse("expiry not stated"));
    }

    /**
     * Performs one granted read through the existing plugin registry.
     *
     * <p>The server configuration handed to the plugin is built from the session's own
     * base URL and nothing else — this is the single point where the token's destination
     * is decided, and it cannot name a different server. A plugin that does not support
     * the configuration is a clear message rather than a null pointer: it means this
     * build cannot talk to that server, not that the session is bad.</p>
     *
     * <p>A {@code 404} becomes empty because a missing resource is an answer; every
     * other failure — {@code 401}, {@code 403}, transport — is thrown untouched so its
     * kind and the server's own diagnostics reach the caller.</p>
     */
    private Optional<IBaseResource> readGranted(SmartAuthorizationSession session,
            String resourceType, String resourceId) throws ServerOperationException {
        ServerSession serverSession = sessionFor(session);
        try {
            return Optional.ofNullable(pluginFor(serverSession, session)
                    .read(serverSession, resourceType, resourceId));
        } catch (ServerOperationException failure) {
            if (failure.kind() == ServerOperationException.Kind.NOT_FOUND) {
                return Optional.empty();
            }
            throw failure;
        }
    }

    /**
     * Builds the per-call session: the session's server plus the session's bearer.
     *
     * <p>A new {@link ServerSession} per call rather than a shared one, so concurrent
     * reads through two different SMART sessions can never pick up each other's
     * authentication — isolation is structural, not remembered. The base URL comes from
     * {@link SmartAuthorizationSession#fhirBaseUrl()}, which Phase 03 recorded as "the
     * URL this session's token may be sent to — and no other", and the plugin id and
     * FHIR version follow this build so the registry resolves the same plugin an
     * unauthenticated connection would get.</p>
     */
    private static ServerSession sessionFor(SmartAuthorizationSession session)
            throws ServerOperationException {
        String baseUrl;
        try {
            // The URL rule the whole SMART package shares: one scheme, path intact,
            // never a downgrade — a scheme-less issuer gets https, not a silent http.
            baseUrl = SmartUrls.normalizeFhirBase(session.fhirBaseUrl());
        } catch (IllegalArgumentException refused) {
            throw new ServerOperationException(ServerOperationException.Kind.BAD_REQUEST,
                    "This session's FHIR base URL cannot be used: " + refused.getMessage());
        }
        ServerDefinition server = ServerDefinition
                .named("SMART session", baseUrl)
                .fhirVersion("R4")
                .pluginId("standard-rest")
                .build();
        return new ServerSession(server, new SmartBearerAuthorization(session));
    }
}
