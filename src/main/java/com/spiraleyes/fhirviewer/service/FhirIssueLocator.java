package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import com.spiraleyes.fhirviewer.server.rest.RestOperationOutcome;

/**
 * Maps an {@code OperationOutcome} issue path onto a path in the resource tree.
 *
 * <p>Pure: no UI, no network, no FHIR model. The caller passes the issue, the open resource
 * type and the paths that exist in the tree, and gets back the tree path to highlight.
 * The helper never guesses by value, so a wrong match is reported as no match instead of
 * pointing the user at the wrong element.</p>
 *
 * <p>Issue paths arrive in several forms: {@code Patient.name[0].family},
 * {@code Patient/123: Patient.name[0].family}, {@code name[0].family}, and FHIRPath such
 * as {@code Patient.name.family}. The fallback order is: exact path, without the resource
 * type and id prefix, without indexes, then the nearest parent path. Each fallback is
 * tried across all of the issue's paths before the next fallback, so a bogus first
 * location does not hide a good second one. The resource root is never returned as a
 * parent match. The first match wins.</p>
 */
public final class FhirIssueLocator {

    private static final Pattern INDEX = Pattern.compile("\\[\\d+\\]");

    /** A location prefix such as {@code Patient/123: } before the element path. */
    private static final Pattern ID_PREFIX =
            Pattern.compile("^[A-Za-z]+/[A-Za-z0-9\\-.]{1,64}:\\s*");

    private FhirIssueLocator() {
    }

    /**
     * Finds the tree path that matches one issue.
     *
     * @param issue          the server issue to locate, or {@code null}
     * @param resourceType   the open resource's type, used to add or strip a type prefix
     * @param availablePaths every path that exists in the current tree
     * @return the matching tree path, or empty when nothing matches
     */
    public static Optional<String> locate(RestOperationOutcome issue, String resourceType,
            Collection<String> availablePaths) {
        if (issue == null || availablePaths == null || availablePaths.isEmpty()) {
            return Optional.empty();
        }
        Set<String> available = new LinkedHashSet<>();
        for (String path : availablePaths) {
            if (path != null && !path.isBlank()) {
                available.add(path.trim());
            }
        }
        if (available.isEmpty()) {
            return Optional.empty();
        }
        List<String> sources = sourcePaths(issue);
        if (sources.isEmpty()) {
            return Optional.empty();
        }

        // 1. Exact path, with and without the resource type prefix.
        for (String source : sources) {
            for (String form : formsOf(source, resourceType)) {
                if (available.contains(form)) {
                    return Optional.of(form);
                }
            }
        }
        // 2. Without indexes, compared against both indexed and plain tree paths.
        for (String source : sources) {
            for (String form : formsOf(source, resourceType)) {
                Optional<String> match = matchWithoutIndexes(form, available);
                if (match.isPresent()) {
                    return match;
                }
            }
        }
        // 3. Nearest parent path, one segment at a time, never the resource root.
        for (String source : sources) {
            for (String start : formsOf(source, resourceType)) {
                String parent = start;
                while (true) {
                    int dot = parent.lastIndexOf('.');
                    if (dot <= 0) {
                        break;
                    }
                    parent = parent.substring(0, dot);
                    if (isRoot(parent, resourceType)) {
                        break;
                    }
                    String parentWithoutType = stripType(parent, resourceType);
                    for (String candidate : List.of(parent, parentWithoutType)) {
                        if (available.contains(candidate)) {
                            return Optional.of(candidate);
                        }
                    }
                    Optional<String> match = matchWithoutIndexes(parentWithoutType, available);
                    if (match.isPresent()) {
                        return match;
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** The issue's own paths, location entries first and then expression; blanks dropped. */
    private static List<String> sourcePaths(RestOperationOutcome issue) {
        List<String> paths = new ArrayList<>();
        if (issue.location() != null) {
            for (String location : issue.location()) {
                addIfPresent(paths, location);
            }
        }
        addIfPresent(paths, issue.expression());
        return paths;
    }

    private static void addIfPresent(List<String> paths, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        // An expression field can hold several paths joined by commas.
        for (String part : raw.split(",")) {
            if (!part.isBlank()) {
                String path = stripIdPrefix(part.trim());
                if (!path.isEmpty()) {
                    paths.add(path);
                }
            }
        }
    }

    /** The path as written, without the type prefix, and with the type prefix added. */
    private static List<String> formsOf(String path, String resourceType) {
        Set<String> forms = new LinkedHashSet<>();
        forms.add(path);
        String withoutType = stripType(path, resourceType);
        forms.add(withoutType);
        if (resourceType != null && !resourceType.isBlank() && !isRoot(withoutType, resourceType)
                && !startsWithType(withoutType, resourceType)) {
            forms.add(resourceType.trim() + "." + withoutType);
        }
        return new ArrayList<>(forms);
    }

    /** Removes a {@code Type/id: } prefix that some servers put before the path. */
    private static String stripIdPrefix(String path) {
        return ID_PREFIX.matcher(path).replaceFirst("").trim();
    }

    /** Removes a leading resource type segment such as {@code Patient.}. */
    private static String stripType(String path, String resourceType) {
        if (path == null || resourceType == null || resourceType.isBlank()) {
            return path;
        }
        String prefix = resourceType.trim() + ".";
        if (path.length() > prefix.length()
                && path.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return path.substring(prefix.length());
        }
        return path;
    }

    private static boolean startsWithType(String path, String resourceType) {
        return path != null && resourceType != null && !resourceType.isBlank()
                && stripType(path, resourceType).length() < path.length();
    }

    private static boolean isRoot(String path, String resourceType) {
        return path != null && resourceType != null
                && path.equalsIgnoreCase(resourceType.trim());
    }

    private static Optional<String> matchWithoutIndexes(String path, Set<String> available) {
        String plain = stripIndexes(path);
        if (plain.isEmpty()) {
            return Optional.empty();
        }
        if (available.contains(plain)) {
            return Optional.of(plain);
        }
        for (String candidate : available) {
            if (stripIndexes(candidate).equals(plain)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static String stripIndexes(String path) {
        return INDEX.matcher(path).replaceAll("");
    }
}
