package com.spiraleyes.fhirviewer.server.smart;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * One authorized SMART session: what the server granted, in memory only.
 *
 * <p>Kept separate from {@link SmartLaunchConfig} on purpose: the config
 * says what a launch intends, the session says what one attempt received.
 * A config that changed shape on success would make the second run of a
 * working setup behave differently from the first. Tokens are never written
 * to disk, never logged, and {@link #logout()} clears them; Phase 04 reads
 * this session to build its bearer-authenticated client.</p>
 *
 * <p>The tokens are the one part that changes. A session that knows its token
 * endpoint and client id, and was issued a refresh token, can {@link #refresh renew}
 * itself in place: the Workbench, the shared holder and the Scripting Console all hold
 * this same object, so a renewal reaches every one of them without being handed round.
 * The server, the patient and encounter context and the subject never change — they
 * describe the launch, and a renewal is the same launch with a fresh token.</p>
 */
public final class SmartAuthorizationSession {

    private final String fhirBaseUrl;
    private final String patient;
    private final String encounter;
    private final String subject;
    private final String tokenEndpoint;
    private final String clientId;
    private final String revocationEndpoint;
    private final String requestedScope;
    private volatile SmartTokenResponse tokens;
    private volatile String grantedScope;
    private volatile String refreshToken;
    private volatile Instant expiresAt;
    private volatile Instant issuedAt;
    private volatile boolean loggedOut;

    /**
     * A session that cannot renew itself.
     *
     * @param fhirBaseUrl the FHIR base URL this session belongs to
     * @param tokens the grant; never {@code null}
     * @param subject the validated {@code sub} claim, or {@code null} when
     *        no identity scopes were requested
     */
    public SmartAuthorizationSession(String fhirBaseUrl, SmartTokenResponse tokens,
            String subject) {
        this(fhirBaseUrl, tokens, subject, null, null, null);
    }

    /**
     * A session that can renew itself when the grant carried a refresh token.
     *
     * @param fhirBaseUrl the FHIR base URL this session belongs to
     * @param tokens the grant; never {@code null}
     * @param subject the validated {@code sub} claim, or {@code null}
     * @param tokenEndpoint the token endpoint that issued the grant, or {@code null}
     * @param clientId the public client id the grant was issued to, or {@code null}
     */
    public SmartAuthorizationSession(String fhirBaseUrl, SmartTokenResponse tokens,
            String subject, String tokenEndpoint, String clientId) {
        this(fhirBaseUrl, tokens, subject, tokenEndpoint, clientId, null);
    }

    /**
     * A session that can renew itself and, when the server published one, revoke its
     * tokens at logout.
     *
     * @param fhirBaseUrl the FHIR base URL this session belongs to
     * @param tokens the grant; never {@code null}
     * @param subject the validated {@code sub} claim, or {@code null}
     * @param tokenEndpoint the token endpoint that issued the grant, or {@code null}
     * @param clientId the public client id the grant was issued to, or {@code null}
     * @param revocationEndpoint the server's revocation endpoint, or {@code null} when none
     */
    public SmartAuthorizationSession(String fhirBaseUrl, SmartTokenResponse tokens,
            String subject, String tokenEndpoint, String clientId,
            String revocationEndpoint) {
        this(fhirBaseUrl, tokens, subject, tokenEndpoint, clientId, revocationEndpoint, null);
    }

    /**
     * A session that also knows the scope list the launch requested.
     *
     * <p>Kept so the Session panel can show requested scopes beside the granted ones and
     * name what the server did not grant. The server's granted scope is still reported
     * exactly as the token response stated it.</p>
     *
     * @param fhirBaseUrl the FHIR base URL this session belongs to
     * @param tokens the grant; never {@code null}
     * @param subject the validated {@code sub} claim, or {@code null}
     * @param tokenEndpoint the token endpoint that issued the grant, or {@code null}
     * @param clientId the public client id the grant was issued to, or {@code null}
     * @param revocationEndpoint the server's revocation endpoint, or {@code null} when none
     * @param requestedScope the scope list the authorization request asked for, or {@code null}
     */
    public SmartAuthorizationSession(String fhirBaseUrl, SmartTokenResponse tokens,
            String subject, String tokenEndpoint, String clientId,
            String revocationEndpoint, String requestedScope) {
        if (fhirBaseUrl == null || fhirBaseUrl.isBlank()) {
            throw new IllegalArgumentException("A FHIR base URL is required.");
        }
        this.fhirBaseUrl = fhirBaseUrl.strip();
        Objects.requireNonNull(tokens, "tokens");
        this.patient = tokens.patient();
        this.encounter = tokens.encounter();
        this.subject = subject == null || subject.isBlank() ? null : subject.strip();
        this.tokenEndpoint = blankToNull(tokenEndpoint);
        this.clientId = blankToNull(clientId);
        this.revocationEndpoint = blankToNull(revocationEndpoint);
        this.requestedScope = blankToNull(requestedScope);
        this.refreshToken = blankToNull(tokens.refreshToken());
        this.grantedScope = tokens.grantedScope();
        this.expiresAt = tokens.expiresAt().orElse(null);
        this.issuedAt = Instant.now();
        this.tokens = tokens;
    }

    /** The FHIR base URL this session's token may be sent to — and no other. */
    public String fhirBaseUrl() {
        return fhirBaseUrl;
    }

    /** The bearer token, for the Authorization header, or {@code null} after logout. Never logged. */
    public String accessToken() {
        SmartTokenResponse current = tokens;
        return current == null ? null : current.accessToken();
    }

    /** What the server granted, which may differ from what was requested. */
    public String grantedScope() {
        return grantedScope;
    }

    /** The scope list the authorization request asked for, or {@code null} when unrecorded. */
    public String requestedScope() {
        return requestedScope;
    }

    /** The patient context, when the server supplied one with the first grant. */
    public String patient() {
        return patient;
    }

    /** The encounter context, when the server supplied one with the first grant. */
    public String encounter() {
        return encounter;
    }

    /** The validated subject, when identity scopes were requested. */
    public Optional<String> subject() {
        return Optional.ofNullable(subject);
    }

    /** The refresh token currently held, when the server issued one. Never logged. */
    public Optional<String> refreshToken() {
        return Optional.ofNullable(refreshToken);
    }

    /** When the access token stops working, or empty when unstated. */
    public Optional<Instant> expiresAt() {
        return Optional.ofNullable(expiresAt);
    }

    /**
     * When the current access token was received, for the lifetime dashboard.
     *
     * <p>Set again on every successful renewal, so the progress bar shows the renewed
     * token's lifetime rather than the original grant's.</p>
     */
    public Optional<Instant> issuedAt() {
        return Optional.ofNullable(issuedAt);
    }

    /** True once {@link #logout()} has cleared this session. */
    public boolean isLoggedOut() {
        return loggedOut;
    }

    /**
     * True when the access token's stated lifetime has passed. A session
     * with no stated expiry never reports itself expired — the server, not
     * the absence of a claim, decides that.
     */
    public boolean isExpired() {
        return !loggedOut && expiresAt != null && Instant.now().isAfter(expiresAt);
    }

    /**
     * True when the access token's stated lifetime ends within {@code margin}, or already
     * has. A session with no stated expiry is never about to expire.
     */
    public boolean expiresWithin(Duration margin) {
        Objects.requireNonNull(margin, "margin");
        Instant deadline = expiresAt;
        return !loggedOut && deadline != null && Instant.now().plus(margin).isAfter(deadline);
    }

    /**
     * True when this session holds what a renewal needs: a refresh token, the token
     * endpoint and the client id. A refused renewal drops the refresh token, so this turns
     * false rather than inviting the same refusal again.
     */
    public boolean canRefresh() {
        return !loggedOut && refreshToken != null && tokenEndpoint != null && clientId != null;
    }

    /**
     * True when nothing but a new authorization can make this session usable: it was
     * logged out, or its token has expired and it cannot renew itself.
     */
    public boolean needsReauthorization() {
        return loggedOut || (isExpired() && !canRefresh());
    }

    /**
     * Renews the access token with the refresh token, unless another caller already has.
     *
     * <p>Serialized on this session, because a server that rotates refresh tokens accepts
     * each one once: two callers renewing together would spend the same refresh token
     * twice and the second would fail. {@code staleToken} is the access token the caller
     * found wanting; when the session already holds a different one, someone else renewed
     * it meanwhile and this returns {@code true} without contacting the server.</p>
     *
     * <p>A new grant replaces the access token and its expiry. The refresh token and the
     * granted scope are replaced only when the response carries them, since a server may
     * omit either to mean "unchanged". A refusal drops the refresh token, so
     * {@link #canRefresh()} turns false and the caller is told to authorize again.</p>
     *
     * @param exchange the token client to renew through; never {@code null}
     * @param staleToken the access token the caller last used, or {@code null}
     * @return {@code true} when the session now holds a different access token
     * @throws SmartAuthorizationException when the server refuses or cannot be reached
     */
    public synchronized boolean refresh(SmartTokenExchangeService exchange, String staleToken)
            throws SmartAuthorizationException {
        Objects.requireNonNull(exchange, "exchange");
        if (!canRefresh()) {
            return false;
        }
        SmartTokenResponse current = tokens;
        if (staleToken != null && (current == null
                || !staleToken.equals(current.accessToken()))) {
            return true;
        }
        SmartTokenResponse renewed;
        try {
            renewed = exchange.refresh(tokenEndpoint, clientId, refreshToken);
        } catch (SmartAuthorizationException refused) {
            if (refused.kind() == SmartAuthorizationException.Kind.TOKEN_EXCHANGE_FAILED) {
                // The server said no; asking again with the same token will not change
                // its answer. A network failure keeps the token for the next attempt.
                refreshToken = null;
            }
            throw refused;
        }
        if (loggedOut) {
            // Logged out while the renewal was in flight: keep nothing it returned.
            return false;
        }
        if (renewed.hasRefreshToken()) {
            refreshToken = renewed.refreshToken().strip();
        }
        if (renewed.grantedScope() != null && !renewed.grantedScope().isBlank()) {
            grantedScope = renewed.grantedScope();
        }
        expiresAt = renewed.expiresAt().orElse(null);
        issuedAt = Instant.now();
        tokens = renewed;
        return true;
    }

    /**
     * Clears local session state: the access token and refresh token are dropped with it.
     *
     * <p>Not synchronized: a renewal holds the session's lock across a network call, and
     * logging out from the UI thread must not wait for it. A renewal that finishes after
     * this sees {@link #isLoggedOut()} and keeps nothing.</p>
     *
     * @return what to send to the revocation endpoint when the server published one and a
     *         token was held, or {@code null} when nothing can be revoked
     */
    public PendingRevocation logout() {
        if (loggedOut) {
            return null;
        }
        SmartTokenResponse current = tokens;
        String heldRefresh = refreshToken;
        loggedOut = true;
        refreshToken = null;
        tokens = null;
        expiresAt = null;
        issuedAt = null;
        grantedScope = null;
        if (current == null || current.accessToken() == null
                || current.accessToken().isBlank()
                || revocationEndpoint == null || clientId == null) {
            return null;
        }
        return new PendingRevocation(revocationEndpoint, clientId,
                current.accessToken(), heldRefresh);
    }

    /**
     * The tokens a logout removed and the endpoint that can revoke them.
     *
     * <p>Carried out of {@link #logout()} so revocation can happen off the UI thread: the
     * local session is already cleared when this is returned, and the server call is
     * best-effort. Never printed, since it holds the raw tokens.</p>
     */
    public record PendingRevocation(String revocationEndpoint, String clientId,
            String accessToken, String refreshToken) {
        /** Never prints a token. */
        @Override
        public String toString() {
            return "PendingRevocation[endpoint=" + revocationEndpoint + "]";
        }
    }

    /**
     * Revokes the access and refresh tokens a logout dropped, best-effort.
     *
     * <p>Never throws: the local session is gone either way, and a server that refuses or
     * cannot be reached must not turn a completed logout into an error. Each token is tried
     * separately so one refusal does not skip the other.</p>
     */
    public static void revokeQuietly(SmartTokenExchangeService exchange,
            PendingRevocation pending) {
        if (exchange == null || pending == null) {
            return;
        }
        try {
            exchange.revoke(pending.revocationEndpoint(), pending.clientId(),
                    pending.accessToken(), "access_token");
        } catch (SmartAuthorizationException | RuntimeException ignored) {
            // Best effort: the local session is already cleared.
        }
        if (pending.refreshToken() != null && !pending.refreshToken().isBlank()) {
            try {
                exchange.revoke(pending.revocationEndpoint(), pending.clientId(),
                        pending.refreshToken(), "refresh_token");
            } catch (SmartAuthorizationException | RuntimeException ignored) {
                // Best effort: the local session is already cleared.
            }
        }
    }

    /** The revocation endpoint this session can use, or empty when none was published. */
    public Optional<String> revocationEndpoint() {
        return Optional.ofNullable(revocationEndpoint);
    }

    /** A short description; never includes any token or subject. */
    public String describe() {
        SmartTokenResponse current = tokens;
        if (current == null) {
            return "Session cleared (logout)";
        }
        return current.describe() + (loggedOut ? " (logged out)" : "");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Never prints a token, a subject, or patient context. */
    @Override
    public String toString() {
        return "SmartAuthorizationSession[server=" + fhirBaseUrl
                + (loggedOut ? ", logged out" : ", active") + "]";
    }
}
