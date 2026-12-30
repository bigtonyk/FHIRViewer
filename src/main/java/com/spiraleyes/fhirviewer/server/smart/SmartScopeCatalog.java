package com.spiraleyes.fhirviewer.server.smart;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Scope rules for the SMART workbench: clean a scope list, group the scopes a server
 * advertises, compare what was requested with what the server supports or granted, and
 * write the warnings shown before authorization.
 *
 * <p>Pure static functions with no UI and no network, so every rule can be tested without
 * a display or a server. Nothing here contacts a server or changes a scope: the catalog
 * reports, and the user or the workbench decides.</p>
 */
public final class SmartScopeCatalog {

    /** The headings the picker uses. */
    public enum Group {
        LAUNCH("Launch context"),
        PATIENT("Patient"),
        USER("User"),
        SYSTEM("System"),
        IDENTITY("Identity"),
        RENEWAL("Renewal"),
        OTHER("Other");

        private final String label;

        Group(String label) {
            this.label = label;
        }

        /** The heading shown above a group of scopes. */
        public String label() {
            return label;
        }
    }

    private SmartScopeCatalog() {
    }

    /** Splits a scope string into scope values, trimmed, without blanks or duplicates. */
    public static List<String> parse(String scopes) {
        if (scopes == null || scopes.isBlank()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String part : scopes.trim().split("\\s+")) {
            unique.add(part);
        }
        return List.copyOf(unique);
    }

    /**
     * Adds chosen scopes to an existing scope string without duplicates, keeping the
     * existing scopes first and their order.
     */
    public static String add(String currentScopes, Collection<String> chosen) {
        Set<String> merged = new LinkedHashSet<>(parse(currentScopes));
        if (chosen != null) {
            for (String scope : chosen) {
                if (scope != null && !scope.isBlank()) {
                    merged.add(scope.trim());
                }
            }
        }
        return String.join(" ", merged);
    }

    /** The group a scope belongs to, based on the SMART scope patterns. */
    public static Group groupOf(String scope) {
        String value = scope == null ? "" : scope.trim().toLowerCase(Locale.ROOT);
        if (value.equals("launch") || value.startsWith("launch/")) {
            return Group.LAUNCH;
        }
        if (value.startsWith("patient/")) {
            return Group.PATIENT;
        }
        if (value.startsWith("user/")) {
            return Group.USER;
        }
        if (value.startsWith("system/")) {
            return Group.SYSTEM;
        }
        if (value.equals("openid") || value.equals("fhiruser") || value.equals("profile")
                || value.equals("email") || value.equals("address") || value.equals("phone")) {
            return Group.IDENTITY;
        }
        if (value.equals("offline_access") || value.equals("online_access")) {
            return Group.RENEWAL;
        }
        return Group.OTHER;
    }

    /**
     * Groups scopes by {@link Group}, in enum order, with the input order kept inside each
     * group. Empty groups are omitted. Duplicate scopes are kept once.
     */
    public static Map<Group, List<String>> group(Collection<String> scopes) {
        Map<Group, List<String>> grouped = new LinkedHashMap<>();
        if (scopes == null) {
            return grouped;
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String scope : scopes) {
            if (scope != null && !scope.isBlank()) {
                unique.add(scope.trim());
            }
        }
        for (Group group : Group.values()) {
            List<String> values = new ArrayList<>();
            for (String scope : unique) {
                if (groupOf(scope) == group) {
                    values.add(scope);
                }
            }
            if (!values.isEmpty()) {
                grouped.put(group, List.copyOf(values));
            }
        }
        return Collections.unmodifiableMap(grouped);
    }

    /** True when the scope value matches the pattern; {@code *} matches any characters. */
    static boolean matches(String pattern, String scope) {
        if (pattern == null || scope == null) {
            return false;
        }
        String wanted = pattern.trim();
        String value = scope.trim();
        if (!wanted.contains("*")) {
            return wanted.equals(value);
        }
        StringBuilder regex = new StringBuilder();
        String[] parts = wanted.split("\\*", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                regex.append(".*");
            }
            regex.append(Pattern.quote(parts[i]));
        }
        return Pattern.compile(regex.toString()).matcher(value).matches();
    }

    private static boolean coveredBy(Collection<String> available, String scope) {
        if (available == null) {
            return false;
        }
        for (String candidate : available) {
            if (candidate != null && !candidate.isBlank()
                    && matches(candidate.trim(), scope)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Requested scopes that {@code available} does not cover. Used with the server's
     * {@code scopes_supported} list and with the granted scope list.
     *
     * <p>An empty available list returns an empty result, because "not covered" cannot be
     * judged when nothing was listed or stated. A requested scope containing {@code *} is
     * skipped too: the server may list or grant concrete scopes that the wildcard expands
     * to, or narrow it, and a warning there would be a guess. Otherwise a requested scope
     * is covered by an exact match or by an available wildcard pattern.</p>
     */
    public static List<String> missing(String requestedScope, Collection<String> available) {
        if (available == null || available.isEmpty()) {
            return List.of();
        }
        List<String> missing = new ArrayList<>();
        for (String scope : parse(requestedScope)) {
            if (!scope.contains("*") && !coveredBy(available, scope)) {
                missing.add(scope);
            }
        }
        return missing;
    }

    /**
     * Warnings to show before authorization.
     *
     * <p>Warnings never block the launch: a server's list can be incomplete, and a user may
     * have a reason to request something unusual. Each warning is one plain sentence.</p>
     */
    public static List<String> warnings(SmartLaunchMode mode, String requestedScope,
            Collection<String> supported) {
        List<String> warnings = new ArrayList<>();
        if (mode == SmartLaunchMode.EHR_LAUNCH) {
            boolean hasLaunchContext = parse(requestedScope).stream()
                    .anyMatch(scope -> {
                        String value = scope.toLowerCase(Locale.ROOT);
                        return value.equals("launch") || value.startsWith("launch/");
                    });
            if (!hasLaunchContext) {
                warnings.add("This is an EHR launch but no launch context scope is requested"
                        + " (for example launch/patient). The server may grant no patient or"
                        + " encounter context.");
            }
        }
        List<String> missing = missing(requestedScope, supported);
        if (!missing.isEmpty()) {
            warnings.add("Not listed in the server's scopes_supported: "
                    + String.join(", ", missing)
                    + ". The server may still accept them, but it may drop them.");
        }
        return warnings;
    }
}
