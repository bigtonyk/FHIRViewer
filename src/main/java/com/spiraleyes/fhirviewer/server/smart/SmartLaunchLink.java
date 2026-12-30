package com.spiraleyes.fhirviewer.server.smart;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An EHR launch link opened through the {@code fhirviewer://} URL scheme.
 *
 * <p>An EHR starts a SMART launch by opening {@code fhirviewer://launch?iss=...&launch=...}.
 * The link carries the two parameters the SMART specification defines for an EHR launch:
 * {@code iss}, the EHR's FHIR base URL, and {@code launch}, the opaque context token the
 * EHR assigns to this launch. This class reads that link and nothing more: it does not
 * contact the server, and the launch token is never logged.</p>
 *
 * <p>Parsing is strict. A missing or malformed {@code iss}, a missing {@code launch}, or
 * any scheme other than {@code fhirviewer} is refused with a message the user can act on,
 * because a launch that starts from a bad link would fail later in the browser with a much
 * less clear error.</p>
 */
public final class SmartLaunchLink {

    /** The URL scheme the operating system is asked to route to this application. */
    public static final String SCHEME = "fhirviewer";

    /** The authority (or path) that marks a link as a launch request. */
    public static final String LAUNCH_TARGET = "launch";

    /** A generous cap, so a hostile link cannot fill memory or a text field. */
    private static final int MAX_FIELD_LENGTH = 4096;

    private final String issuer;
    private final String launch;

    private SmartLaunchLink(String issuer, String launch) {
        this.issuer = issuer;
        this.launch = launch;
    }

    /** The normalized FHIR base URL the launch is for. */
    public String issuer() {
        return issuer;
    }

    /** The opaque launch context token from the EHR. Never logged. */
    public String launch() {
        return launch;
    }

    /**
     * A readable default name for a configuration seeded from this link.
     *
     * <p>The host is enough to tell two launches apart in the workbench list, and it avoids
     * putting the launch token, which is a context secret, in a name that is saved to disk.</p>
     */
    public String suggestedName() {
        try {
            URI uri = URI.create(issuer);
            String host = uri.getHost();
            if (host != null && !host.isBlank()) {
                return "EHR launch - " + host;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to the generic name.
        }
        return "EHR launch";
    }

    /** True when a command line argument or URI has the {@code fhirviewer} scheme. */
    public static boolean looksLike(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return trimmed.regionMatches(true, 0, SCHEME + ":", 0, SCHEME.length() + 1);
    }

    /**
     * Reads one launch link.
     *
     * @param raw the full link, for example
     *        {@code fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=abc}
     * @return the parsed link
     * @throws IllegalArgumentException with a message a user can act on when the link is
     *         not a valid EHR launch link
     */
    public static SmartLaunchLink parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("The launch link is empty.");
        }
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("The launch link is not a valid URL.");
        }
        if (uri.getScheme() == null || !SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException(
                    "The launch link must start with " + SCHEME + "://.");
        }
        boolean launchTarget = LAUNCH_TARGET.equalsIgnoreCase(uri.getHost())
                || (uri.getHost() == null && uri.getPath() != null
                        && uri.getPath().replace("/", "").equalsIgnoreCase(LAUNCH_TARGET));
        if (!launchTarget) {
            throw new IllegalArgumentException(
                    "The launch link must open " + SCHEME + "://" + LAUNCH_TARGET + ".");
        }
        Map<String, String> params = queryParams(uri.getRawQuery());
        String rawIssuer = params.get("iss");
        if (rawIssuer == null || rawIssuer.isBlank()) {
            throw new IllegalArgumentException("The launch link has no iss parameter.");
        }
        if (rawIssuer.length() > MAX_FIELD_LENGTH) {
            throw new IllegalArgumentException("The launch link's iss parameter is too long.");
        }
        String launchParameter = params.get("launch");
        if (launchParameter == null || launchParameter.isBlank()) {
            throw new IllegalArgumentException("The launch link has no launch parameter.");
        }
        if (launchParameter.length() > MAX_FIELD_LENGTH) {
            throw new IllegalArgumentException("The launch link's launch parameter is too long.");
        }
        String issuer;
        try {
            URI issuerUri = new URI(rawIssuer.trim());
            String scheme = issuerUri.getScheme();
            if (scheme == null
                    || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))) {
                throw new IllegalArgumentException("iss must start with https:// or http://.");
            }
            issuer = SmartUrls.normalizeFhirBase(rawIssuer);
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException(
                    "The launch link's iss is not a valid URL.", invalid);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(
                    "The launch link's iss is not a usable FHIR base URL: " + invalid.getMessage(),
                    invalid);
        }
        return new SmartLaunchLink(issuer, launchParameter.trim());
    }

    /** Reads only the query parameters this link needs. */
    private static Map<String, String> queryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int at = pair.indexOf('=');
            String name = decode(at < 0 ? pair : pair.substring(0, at));
            String value = at < 0 ? "" : decode(pair.substring(at + 1));
            params.putIfAbsent(name, value);
        }
        return params;
    }

    /**
     * Percent-decodes a query value, keeping {@code +} as a literal plus.
     *
     * <p>A launch token is opaque and may contain a plus. {@link URLDecoder} would turn it
     * into a space, so the plus is protected before decoding. Links produced by
     * percent-encoding therefore round-trip unchanged.</p>
     */
    private static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException bad) {
            return value;
        }
    }

    /** Rebuilds the link, mostly for tests and diagnostics. Never includes the launch token. */
    @Override
    public String toString() {
        return "SmartLaunchLink[issuer=" + issuer + "]";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SmartLaunchLink that
                && issuer.equals(that.issuer)
                && launch.equals(that.launch);
    }

    @Override
    public int hashCode() {
        return Objects.hash(issuer, launch);
    }

    /** Builds a link, for tests and for producing a link to copy. */
    public static String format(String issuer, String launch) {
        List<String> pairs = new ArrayList<>();
        pairs.add("iss=" + encode(issuer));
        pairs.add("launch=" + encode(launch));
        return SCHEME + "://" + LAUNCH_TARGET + "?" + String.join("&", pairs);
    }

    /** Percent-encodes one query value (space becomes %20). */
    private static String encode(String value) {
        StringBuilder encoded = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_' || c == '~';
            if (unreserved) {
                encoded.append((char) c);
            } else {
                encoded.append('%').append(String.format("%02X", c));
            }
        }
        return encoded.toString();
    }
}
