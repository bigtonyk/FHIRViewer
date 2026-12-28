package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import com.spiraleyes.fhirviewer.model.ValidationIssue;

/**
 * Turns a validation issue location into tree paths and selects the first one
 * that exists in the resource tree.
 *
 * <p>Shared by the status bar and the Validation Workbench so both locate an
 * issue the same way.</p>
 */
final class IssueLocator {

    private IssueLocator() {
    }

    /**
     * Possible tree paths for a validation location. The validator reports
     * locations such as {@code Patient.name[0].family} or
     * {@code Patient/123: Patient.name}; the tree uses element paths without
     * the resource type prefix.
     */
    static List<String> candidatePaths(String location) {
        if (location == null || location.isBlank()) {
            return List.of();
        }
        String path = location.trim();
        int colon = path.lastIndexOf(": ");
        if (colon >= 0) {
            path = path.substring(colon + 2).trim();
        }
        List<String> candidates = new ArrayList<>();
        candidates.add(path);
        int dot = path.indexOf('.');
        if (dot > 0 && !path.substring(0, dot).contains("[")) {
            candidates.add(path.substring(dot + 1));
        }
        int slash = path.indexOf('/');
        if (slash > 0) {
            candidates.add(path.substring(slash + 1));
        }
        return candidates.stream().filter(value -> !value.isBlank()).toList();
    }

    /**
     * Tries each candidate path of the issue in order and returns the first path
     * the given tree selection accepts, or {@code null} when none was selected.
     */
    static String locate(ValidationIssue issue, Predicate<String> selectPath) {
        if (issue == null || selectPath == null) {
            return null;
        }
        for (String path : candidatePaths(issue.location())) {
            if (selectPath.test(path)) {
                return path;
            }
        }
        return null;
    }
}
