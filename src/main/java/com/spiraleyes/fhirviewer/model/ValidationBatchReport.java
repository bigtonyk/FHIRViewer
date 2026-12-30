package com.spiraleyes.fhirviewer.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The outcome of validating more than one resource in one batch.
 *
 * <p>Each resource keeps its own {@link ValidationReport}, including its own
 * run context with the profiles, package versions and time of that run. A
 * resource that could not be loaded or validated is kept as an {@link Entry}
 * with a failure message and a report holding one error issue, so the batch
 * never stops because one resource failed.</p>
 *
 * <p>Pure data: no JavaFX and no I/O.</p>
 */
public final class ValidationBatchReport {

    /**
     * One resource of a batch.
     *
     * @param sourceLabel where the resource came from, for example a file name
     * @param report      the validation report for this resource, never {@code null}
     * @param failure     the plain failure message when the resource could not be
     *                    loaded or validated, otherwise empty
     */
    public record Entry(String sourceLabel, ValidationReport report, String failure) {

        public Entry {
            sourceLabel = sourceLabel == null ? "" : sourceLabel;
            report = report == null ? new ValidationReport(sourceLabel, List.of()) : report;
            failure = failure == null ? "" : failure;
        }

        /** True when the resource could not be loaded or validated. */
        public boolean failed() {
            return !failure.isEmpty();
        }

        /** True when the resource was validated and has no error or fatal issue. */
        public boolean isValid() {
            return !failed() && report.isValid();
        }

        /** The resource label, falling back to the source label when the report has no name. */
        public String resourceName() {
            String name = report.getResourceName();
            return name == null || name.isBlank() ? sourceLabel : name;
        }
    }

    private final List<Entry> entries;
    private final boolean partial;
    private final ValidationRunContext context;
    private final List<String> notices;

    public ValidationBatchReport(List<Entry> entries, boolean partial,
            ValidationRunContext context, List<String> notices) {
        this.entries = List.copyOf(Objects.requireNonNullElse(entries, List.of()));
        this.partial = partial;
        this.context = context == null ? ValidationRunContext.empty() : context;
        this.notices = List.copyOf(Objects.requireNonNullElse(notices, List.of()));
    }

    /** A batch with no resources, for example when no input was chosen. */
    public static ValidationBatchReport empty(ValidationRunContext context) {
        return new ValidationBatchReport(List.of(), false, context, List.of());
    }

    public List<Entry> entries() {
        return entries;
    }

    /** True when the batch was cancelled before every chosen resource was validated. */
    public boolean partial() {
        return partial;
    }

    /** The batch-level run context: mode, time and package state of the batch. */
    public ValidationRunContext context() {
        return context;
    }

    /** Limits or skipped inputs the user should know about. */
    public List<String> notices() {
        return notices;
    }

    /** Number of resources in the batch, including failed ones. */
    public int resourceCount() {
        return entries.size();
    }

    /** Number of issues with the given severity across all resources. */
    public long count(ValidationIssue.Severity severity) {
        return entries.stream().mapToLong(entry -> entry.report().count(severity)).sum();
    }

    /** Number of issues across all resources. */
    public int totalIssues() {
        return entries.stream().mapToInt(entry -> entry.report().getIssues().size()).sum();
    }

    /** Resources that were validated and have no error or fatal issue. */
    public int validCount() {
        return (int) entries.stream().filter(Entry::isValid).count();
    }

    /** Resources that were validated and have at least one error or fatal issue. */
    public int notValidCount() {
        return (int) entries.stream().filter(entry -> !entry.failed() && !entry.isValid()).count();
    }

    /** Resources that could not be loaded or validated. */
    public int failedCount() {
        return (int) entries.stream().filter(Entry::failed).count();
    }

    /** True when every resource in the batch was validated and is valid. */
    public boolean isValid() {
        return entries.stream().allMatch(Entry::isValid);
    }

    /** A one line summary, for example <code>3 resources: 1 valid, 1 not valid, 1 failed</code>. */
    public String getSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(resourceCount()).append(resourceCount() == 1 ? " resource" : " resources");
        if (resourceCount() == 0) {
            return sb.append(": nothing validated").toString();
        }
        List<String> parts = new ArrayList<>();
        if (validCount() > 0) {
            parts.add(validCount() + " valid");
        }
        if (notValidCount() > 0) {
            parts.add(notValidCount() + " not valid");
        }
        if (failedCount() > 0) {
            parts.add(failedCount() + " failed");
        }
        sb.append(": ").append(String.join(", ", parts));
        if (partial) {
            sb.append(" (partial)");
        }
        return sb.toString();
    }

    /**
     * One report holding the issues of every resource in batch order. The
     * issues of entry {@code i} start at {@link #issueOffset(int)} and the
     * grouping by resource indexes into this list.
     */
    public ValidationReport combinedReport() {
        List<ValidationIssue> issues = new ArrayList<>();
        Map<String, ValidationProfile> profiles = new LinkedHashMap<>();
        for (Entry entry : entries) {
            issues.addAll(entry.report().getIssues());
            for (ValidationProfile profile : entry.report().getValidatedProfiles()) {
                String key = profile.canonical().isEmpty() ? profile.label() : profile.canonical();
                profiles.putIfAbsent(key, profile);
            }
        }
        return new ValidationReport("", issues, new ArrayList<>(profiles.values()), context);
    }

    /** Position of the first issue of the entry at {@code entryIndex} in the combined report. */
    public int issueOffset(int entryIndex) {
        int offset = 0;
        for (int i = 0; i < entryIndex && i < entries.size(); i++) {
            offset += entries.get(i).report().getIssues().size();
        }
        return offset;
    }

    @Override
    public String toString() {
        return getSummary();
    }
}
