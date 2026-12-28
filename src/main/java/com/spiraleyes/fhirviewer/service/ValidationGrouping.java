package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;

/**
 * Groups the issues of one validation report in several ways without copying the
 * issue text. A group holds indexes into {@link ValidationReport#getIssues()}
 * and counts per severity, so the same report can be shown grouped by severity,
 * profile, resource or location.
 *
 * <p>Pure logic: no JavaFX and no I/O.</p>
 */
public final class ValidationGrouping {

    /** Group key for issues that come from base FHIR R4 validation. */
    public static final String BASE_R4_KEY = "fhir-r4-base";
    /** Display label for the base FHIR R4 group. */
    public static final String BASE_R4_LABEL = "FHIR R4 base";
    /** Group key for issues that have no profile and are not plain base issues. */
    public static final String UNATTRIBUTED_KEY = "unattributed";
    /** Display label for issues with no profile, such as an IG issue without attribution. */
    public static final String UNATTRIBUTED_LABEL = "Unattributed";
    /** Group key for resolution failures: a missing profile or missing terminology. */
    public static final String NEEDS_PACKAGES_KEY = "needs-packages";
    /** Display label for resolution failures, so they are not read as content errors. */
    public static final String NEEDS_PACKAGES_LABEL = "Needs packages";
    /** Display label for the location group of issues with an empty location. */
    public static final String NO_LOCATION_LABEL = "No location";
    /** Display label for a report with no resource name. */
    public static final String NO_RESOURCE_LABEL = "Resource";

    private ValidationGrouping() {
    }

    /**
     * One group of issues. {@code issueIndexes} are positions in the report's issue
     * list, in the order the issues appear in the report. {@code severityCounts}
     * always contains every severity with a count, zero when none.
     */
    public record IssueGroup(
            String key,
            String label,
            List<Integer> issueIndexes,
            Map<ValidationIssue.Severity, Integer> severityCounts) {

        public IssueGroup {
            key = key == null ? "" : key;
            label = label == null ? "" : label;
            issueIndexes = List.copyOf(issueIndexes == null ? List.of() : issueIndexes);
            EnumMap<ValidationIssue.Severity, Integer> counts =
                    new EnumMap<>(ValidationIssue.Severity.class);
            for (ValidationIssue.Severity severity : ValidationIssue.Severity.values()) {
                counts.put(severity, severityCounts == null
                        ? 0
                        : severityCounts.getOrDefault(severity, 0));
            }
            severityCounts = Collections.unmodifiableMap(counts);
        }

        /** Number of issues in this group. */
        public int total() {
            return issueIndexes.size();
        }

        /** Number of issues in this group with the given severity. */
        public int count(ValidationIssue.Severity severity) {
            return severity == null ? 0 : severityCounts.getOrDefault(severity, 0);
        }
    }

    /**
     * Groups in the fixed order FATAL, ERROR, WARNING, INFORMATION. Empty severity
     * groups are left out, so a valid report returns an empty list.
     */
    public static List<IssueGroup> bySeverity(ValidationReport report) {
        List<ValidationIssue> issues = issuesOf(report);
        List<IssueGroup> groups = new ArrayList<>();
        for (ValidationIssue.Severity severity : ValidationIssue.Severity.values()) {
            List<Integer> indexes = new ArrayList<>();
            for (int i = 0; i < issues.size(); i++) {
                if (issues.get(i).severity() == severity) {
                    indexes.add(i);
                }
            }
            if (!indexes.isEmpty()) {
                groups.add(group(severity.name(), severity.name(), indexes, issues));
            }
        }
        return List.copyOf(groups);
    }

    /**
     * Groups by profile: first each validated profile (in validation order, even
     * when it has no issues), then base FHIR R4 issues, then unattributed issues
     * (issues with no profile from IG validation or a profile resolution failure),
     * then any other profile named by an issue. Labels include the package version
     * when known.
     */
    public static List<IssueGroup> byProfile(ValidationReport report) {
        List<ValidationIssue> issues = issuesOf(report);
        Map<String, List<Integer>> buckets = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        Set<String> validatedKeys = new LinkedHashSet<>();
        for (ValidationProfile profile : report.getValidatedProfiles()) {
            if (profile.canonical().isEmpty()) {
                continue;
            }
            validatedKeys.add(profile.canonical());
            buckets.putIfAbsent(profile.canonical(), new ArrayList<>());
            labels.putIfAbsent(profile.canonical(),
                    profile.label().isEmpty() ? profile.canonical() : profile.label());
        }
        List<String> extraKeys = new ArrayList<>();
        for (int i = 0; i < issues.size(); i++) {
            ValidationIssue issue = issues.get(i);
            String key = profileKey(issue);
            if (!buckets.containsKey(key)) {
                buckets.put(key, new ArrayList<>());
                if (UNATTRIBUTED_KEY.equals(key)) {
                    labels.put(key, UNATTRIBUTED_LABEL);
                } else if (NEEDS_PACKAGES_KEY.equals(key)) {
                    labels.put(key, NEEDS_PACKAGES_LABEL);
                } else if (BASE_R4_KEY.equals(key)) {
                    labels.put(key, BASE_R4_LABEL);
                } else {
                    ValidationProfile profile = issue.profile();
                    labels.put(key, profile == null || profile.label().isEmpty()
                            ? key
                            : profile.label());
                    extraKeys.add(key);
                }
            }
            buckets.get(key).add(i);
        }

        List<IssueGroup> groups = new ArrayList<>();
        Set<String> emitted = new LinkedHashSet<>();
        for (String key : validatedKeys) {
            if (emitted.add(key)) {
                groups.add(group(key, labels.get(key), buckets.get(key), issues));
            }
        }
        for (String key : new String[] {BASE_R4_KEY, NEEDS_PACKAGES_KEY, UNATTRIBUTED_KEY}) {
            if (buckets.containsKey(key) && !buckets.get(key).isEmpty() && emitted.add(key)) {
                groups.add(group(key, labels.get(key), buckets.get(key), issues));
            }
        }
        for (String key : extraKeys) {
            if (buckets.containsKey(key) && !buckets.get(key).isEmpty() && emitted.add(key)) {
                groups.add(group(key, labels.get(key), buckets.get(key), issues));
            }
        }
        return List.copyOf(groups);
    }

    /**
     * One group for a single report, named after its resource. Always returns one
     * group, even when the report has no issues.
     */
    public static List<IssueGroup> byResource(ValidationReport report) {
        List<ValidationIssue> issues = issuesOf(report);
        String name = report == null ? "" : report.getResourceName();
        String label = name == null || name.isBlank() ? NO_RESOURCE_LABEL : name;
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < issues.size(); i++) {
            all.add(i);
        }
        return List.of(group(label, label, all, issues));
    }

    /**
     * One group per resource of a batch, in batch order. The group labels are
     * the resource names (falling back to the source label), and the issue
     * indexes refer to {@link ValidationBatchReport#combinedReport()}. Groups
     * with no issues are kept so a valid or failed resource is still listed.
     */
    public static List<IssueGroup> byResource(ValidationBatchReport batch) {
        if (batch == null) {
            return List.of();
        }
        List<ValidationIssue> issues = batch.combinedReport().getIssues();
        List<IssueGroup> groups = new ArrayList<>();
        int offset = 0;
        for (int i = 0; i < batch.entries().size(); i++) {
            ValidationBatchReport.Entry entry = batch.entries().get(i);
            List<Integer> indexes = new ArrayList<>();
            List<ValidationIssue> entryIssues = entry.report().getIssues();
            for (int j = 0; j < entryIssues.size(); j++) {
                indexes.add(offset + j);
            }
            String label = entry.resourceName();
            if (label.isBlank()) {
                label = NO_RESOURCE_LABEL;
            }
            groups.add(group("resource-" + i, label, indexes, issues));
            offset += entryIssues.size();
        }
        return List.copyOf(groups);
    }

    /**
     * Groups by the top-level element of the location path, for example
     * {@code Patient.identifier} for {@code Patient.identifier.value}. Issues with
     * an empty location go into one group labelled {@link #NO_LOCATION_LABEL}.
     * Groups are in first-seen order.
     */
    public static List<IssueGroup> byLocation(ValidationReport report) {
        List<ValidationIssue> issues = issuesOf(report);
        Map<String, List<Integer>> buckets = new LinkedHashMap<>();
        for (int i = 0; i < issues.size(); i++) {
            String key = locationKey(issues.get(i).location());
            buckets.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
        }
        List<IssueGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<Integer>> entry : buckets.entrySet()) {
            String label = entry.getKey().isEmpty() ? NO_LOCATION_LABEL : entry.getKey();
            groups.add(group(entry.getKey(), label, entry.getValue(), issues));
        }
        return List.copyOf(groups);
    }

    private static List<ValidationIssue> issuesOf(ValidationReport report) {
        return report == null ? List.of() : report.getIssues();
    }

    private static String profileKey(ValidationIssue issue) {
        ValidationProfile profile = issue.profile();
        if (profile != null && !profile.canonical().isEmpty()) {
            return profile.canonical();
        }
        if (issue.isProfileResolutionFailure() || issue.isTerminologyResolutionFailure()) {
            return NEEDS_PACKAGES_KEY;
        }
        if (issue.isFromProfile()) {
            return UNATTRIBUTED_KEY;
        }
        return BASE_R4_KEY;
    }

    private static String locationKey(String location) {
        if (location == null || location.isBlank()) {
            return "";
        }
        String[] parts = location.trim().split("\\.");
        String first = stripIndex(parts[0]);
        if (parts.length >= 2) {
            String second = stripIndex(parts[1]);
            if (!second.isEmpty()) {
                return first + "." + second;
            }
        }
        return first;
    }

    private static String stripIndex(String segment) {
        int bracket = segment.indexOf('[');
        return bracket >= 0 ? segment.substring(0, bracket) : segment;
    }

    private static IssueGroup group(String key, String label, List<Integer> indexes,
            List<ValidationIssue> issues) {
        Map<ValidationIssue.Severity, Integer> counts = new EnumMap<>(ValidationIssue.Severity.class);
        for (int index : indexes) {
            counts.merge(issues.get(index).severity(), 1, Integer::sum);
        }
        return new IssueGroup(key, label, indexes, counts);
    }
}
