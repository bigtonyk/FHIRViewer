package com.spiraleyes.fhirviewer.server.smart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The countdown and progress rules behind the token lifetime dashboard. */
class SmartTokenLifetimeTest {

    @Test
    @DisplayName("The countdown shows minutes and seconds under an hour, and hours above")
    void formatsCountdown() {
        assertEquals("00:59 remaining", SmartTokenLifetime.countdown(Duration.ofSeconds(59)));
        assertEquals("02:05 remaining", SmartTokenLifetime.countdown(Duration.ofSeconds(125)));
        assertEquals("1:02:03 remaining",
                SmartTokenLifetime.countdown(Duration.ofSeconds(3723)));
        assertEquals("10:00 remaining", SmartTokenLifetime.countdown(Duration.ofMinutes(10)));
    }

    @Test
    @DisplayName("Zero or negative remaining time reads as Expired")
    void expiredIsExplicit() {
        assertEquals("Expired", SmartTokenLifetime.countdown(Duration.ZERO));
        assertEquals("Expired", SmartTokenLifetime.countdown(Duration.ofSeconds(-5)));
    }

    @Test
    @DisplayName("The progress bar reports the share of the lifetime left, clamped to 0..1")
    void fractionRemaining() {
        Instant issued = Instant.parse("2026-01-01T00:00:00Z");
        Instant expires = issued.plusSeconds(100);

        assertEquals(1.0, SmartTokenLifetime.fractionRemaining(issued, expires, issued), 0.0001);
        assertEquals(0.25,
                SmartTokenLifetime.fractionRemaining(issued, expires, issued.plusSeconds(75)),
                0.0001);
        assertEquals(0.0,
                SmartTokenLifetime.fractionRemaining(issued, expires, expires.plusSeconds(5)),
                0.0001);
        assertEquals(1.0, SmartTokenLifetime.fractionRemaining(null, expires, issued),
                "no issue time gets a full bar while live rather than a guessed lifetime");
        assertEquals(0.0,
                SmartTokenLifetime.fractionRemaining(null, expires, expires.plusSeconds(1)));
        assertEquals(0.0, SmartTokenLifetime.fractionRemaining(issued, issued, issued),
                "a zero lifetime has no remainder");
    }

    @Test
    @DisplayName("Expiring soon covers the last two minutes of a live token only")
    void expiringSoon() {
        assertFalse(SmartTokenLifetime.expiringSoon(Duration.ofMinutes(3)));
        assertTrue(SmartTokenLifetime.expiringSoon(Duration.ofMinutes(2)));
        assertTrue(SmartTokenLifetime.expiringSoon(Duration.ofSeconds(1)));
        assertFalse(SmartTokenLifetime.expiringSoon(Duration.ZERO));
        assertFalse(SmartTokenLifetime.expiringSoon(Duration.ofSeconds(-1)));
    }
}
