package com.spiraleyes.fhirviewer.server.smart;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Turns a token's issue time, expiry and the current time into the words and numbers the
 * token lifetime dashboard shows.
 *
 * <p>Pure static functions with no I/O and no JavaFX, so the countdown rules can be tested
 * without a display or a network. The dashboard reads the session every second and asks
 * this class what to say.</p>
 */
public final class SmartTokenLifetime {

    /** A token this close to expiry is called out as running out. */
    public static final Duration EXPIRING_SOON = Duration.ofMinutes(2);

    private SmartTokenLifetime() {
    }

    /**
     * The countdown text for the time left on the access token.
     *
     * @param remaining time until expiry; zero or negative means the token has expired
     * @return "05:09 remaining", "1:02:03 remaining", or "Expired"
     */
    public static String countdown(Duration remaining) {
        Objects.requireNonNull(remaining, "remaining");
        if (remaining.isZero() || remaining.isNegative()) {
            return "Expired";
        }
        long totalSeconds = remaining.getSeconds();
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format("%d:%02d:%02d remaining", hours, minutes, seconds);
        }
        return String.format("%02d:%02d remaining", minutes, seconds);
    }

    /**
     * How much of the token's lifetime is left, from 0 to 1, for the progress bar.
     *
     * <p>A session with no issue time, or an issue time that is not before the expiry, gets
     * a full bar when the token is live and an empty bar when it has expired, rather than
     * a guess at a lifetime the server never stated.</p>
     */
    public static double fractionRemaining(Instant issuedAt, Instant expiresAt, Instant now) {
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(now, "now");
        if (!now.isBefore(expiresAt)) {
            return 0.0;
        }
        if (issuedAt == null || !issuedAt.isBefore(expiresAt)) {
            return 1.0;
        }
        double lifetime = Duration.between(issuedAt, expiresAt).toNanos();
        double left = Duration.between(now, expiresAt).toNanos();
        if (lifetime <= 0) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, left / lifetime));
    }

    /** True when the remaining lifetime is positive and inside {@link #EXPIRING_SOON}. */
    public static boolean expiringSoon(Duration remaining) {
        Objects.requireNonNull(remaining, "remaining");
        return !remaining.isZero() && !remaining.isNegative()
                && remaining.compareTo(EXPIRING_SOON) <= 0;
    }
}
