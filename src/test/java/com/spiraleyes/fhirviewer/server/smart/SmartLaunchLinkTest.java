package com.spiraleyes.fhirviewer.server.smart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Reads the {@code fhirviewer://} links an EHR opens to start a launch. */
class SmartLaunchLinkTest {

    @Test
    @DisplayName("A well-formed link yields the normalized issuer and the exact launch token")
    void parsesValidLink() {
        String link = SmartLaunchLink.format("https://ehr.example.com/fhir/", "ctx+1/abc==");
        SmartLaunchLink parsed = SmartLaunchLink.parse(link);
        assertEquals("https://ehr.example.com/fhir", parsed.issuer(),
                "the issuer is normalized like any FHIR base URL");
        assertEquals("ctx+1/abc==", parsed.launch(),
                "the launch token must survive encoding unchanged, plus sign included");
        assertEquals("EHR launch - ehr.example.com", parsed.suggestedName());
    }

    @Test
    @DisplayName("The scheme and launch target are recognized case-insensitively")
    void looksLikeAndSchemeAreCaseInsensitive() {
        assertTrue(SmartLaunchLink.looksLike("fhirviewer://launch?iss=x&launch=y"));
        assertTrue(SmartLaunchLink.looksLike(" FHIRVIEWER://launch?iss=x "));
        assertFalse(SmartLaunchLink.looksLike("https://example.org"));
        assertFalse(SmartLaunchLink.looksLike(null));

        SmartLaunchLink parsed = SmartLaunchLink.parse(
                "FHIRVIEWER://LAUNCH?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=tok");
        assertEquals("https://ehr.example.com/fhir", parsed.issuer());
        assertEquals("tok", parsed.launch());
    }

    @Test
    @DisplayName("The triple-slash form accepted by some desktop launchers also parses")
    void acceptsTripleSlashLaunchPath() {
        SmartLaunchLink parsed = SmartLaunchLink.parse(
                "fhirviewer:///launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=tok");
        assertEquals("tok", parsed.launch());
    }

    @Test
    @DisplayName("Extra query parameters from the EHR are ignored")
    void ignoresExtraParameters() {
        SmartLaunchLink parsed = SmartLaunchLink.parse(
                "fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=tok&extra=1");
        assertEquals("tok", parsed.launch());
    }

    @Test
    @DisplayName("A missing iss is refused with a clear message")
    void missingIssuerIsRefused() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse("fhirviewer://launch?launch=tok"));
        assertTrue(error.getMessage().contains("iss"), error.getMessage());
    }

    @Test
    @DisplayName("A missing launch is refused with a clear message")
    void missingLaunchIsRefused() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse(
                        "fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch="));
        assertTrue(error.getMessage().contains("launch"), error.getMessage());
    }

    @Test
    @DisplayName("Another scheme or another target is refused")
    void wrongSchemeOrTargetIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse("https://ehr.example.com/launch?iss=x&launch=y"));
        assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse(
                        "fhirviewer://other?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=y"));
        assertThrows(IllegalArgumentException.class, () -> SmartLaunchLink.parse(""));
        assertThrows(IllegalArgumentException.class, () -> SmartLaunchLink.parse(null));
    }

    @Test
    @DisplayName("An iss that is not a usable FHIR base URL is refused")
    void invalidIssuerIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse(
                        "fhirviewer://launch?iss=not-a-url&launch=tok"));
        assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse(
                        "fhirviewer://launch?iss=ftp%3A%2F%2Fehr.example.com&launch=tok"));
        assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse(
                        "fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir%23frag"
                                + "&launch=tok"));
        assertThrows(IllegalArgumentException.class,
                () -> SmartLaunchLink.parse(SmartLaunchLink.format(
                        "https://user:secret@ehr.example.com/fhir", "tok")),
                "an issuer with embedded credentials must be refused");
    }

    @Test
    @DisplayName("The launch token never appears in the text form")
    void toStringHidesLaunchToken() {
        SmartLaunchLink parsed = SmartLaunchLink.parse(
                "fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=secret-launch");
        assertFalse(parsed.toString().contains("secret-launch"),
                "diagnostics and logs must not carry the launch token: " + parsed);
        assertEquals(parsed, SmartLaunchLink.parse(
                "fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=secret-launch"));
    }
}
