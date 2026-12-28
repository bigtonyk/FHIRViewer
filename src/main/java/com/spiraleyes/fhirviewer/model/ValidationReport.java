package com.spiraleyes.fhirviewer.model;

import java.util.List;
import java.util.Objects;

/**
 * The outcome of validating a FHIR resource.
 */
public final class ValidationReport {

    private final List<ValidationIssue> issues;
    private final String resourceName;
    private final List<ValidationProfile> validatedProfiles;
    private final ValidationRunContext context;

    public ValidationReport(String resourceName, List<ValidationIssue> issues) {
        this(resourceName, issues, List.of(), ValidationRunContext.empty());
    }

    public ValidationReport(String resourceName, List<ValidationIssue> issues,
            List<ValidationProfile> validatedProfiles) {
        this(resourceName, issues, validatedProfiles, ValidationRunContext.empty());
    }

    public ValidationReport(String resourceName, List<ValidationIssue> issues,
            List<ValidationProfile> validatedProfiles, ValidationRunContext context) {
        this.resourceName = resourceName == null ? "" : resourceName;
        this.issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        this.validatedProfiles = List.copyOf(
                Objects.requireNonNullElse(validatedProfiles, List.of()));
        this.context = context == null ? ValidationRunContext.empty() : context;
    }

    public static ValidationReport successful(String resourceName) {
        return new ValidationReport(resourceName, List.of());
    }

    public List<ValidationIssue> getIssues() {
        return issues;
    }

    /** The IG profiles validation was actually performed against. */
    public List<ValidationProfile> getValidatedProfiles() {
        return validatedProfiles;
    }

    public String getResourceName() {
        return resourceName;
    }

    /** What the run validated and against which packages, or an empty context. */
    public ValidationRunContext getContext() {
        return context;
    }

    /**
     * One line describing the run: mode, requested profile, validated profiles with
     * package versions, active packages, unmet dependencies and validator version.
     * Empty when the report has no run context.
     */
    public String getContextSummary() {
        if (!context.hasRun()) {
            return "";
        }
        List<String> parts = new java.util.ArrayList<>();
        parts.add("mode: " + context.mode().label());
        if (!context.requestedProfile().isEmpty()) {
            parts.add("requested profile: " + context.requestedProfile());
        }
        if (!validatedProfiles.isEmpty()) {
            String profiles = validatedProfiles.stream()
                    .map(profile -> profile.packageLabel().isEmpty()
                            ? profile.label()
                            : profile.label() + " (" + profile.packageLabel() + ")")
                    .filter(label -> !label.isEmpty())
                    .collect(java.util.stream.Collectors.joining(", "));
            if (!profiles.isEmpty()) {
                parts.add("profiles: " + profiles);
            }
        }
        if (!context.activePackages().isEmpty()) {
            parts.add("active packages: " + context.activePackages().stream()
                    .map(ValidationRunContext.ActivePackage::label)
                    .collect(java.util.stream.Collectors.joining(", ")));
        }
        if (!context.unmetDependencies().isEmpty()) {
            parts.add("unmet dependencies: " + String.join(", ", context.unmetDependencies()));
        }
        if (!context.validatorFhirVersion().isEmpty()) {
            parts.add("validator: " + context.validatorFhirVersion());
        }
        StringBuilder sb = new StringBuilder("Validation run");
        if (!context.resourceLabel().isEmpty()) {
            sb.append(" for ").append(context.resourceLabel());
        }
        if (!context.sourceLabel().isEmpty()) {
            sb.append(" from ").append(context.sourceLabel());
        }
        sb.append(" at ").append(context.validatedAt());
        sb.append(" (").append(String.join("; ", parts)).append(").");
        return sb.toString();
    }

    public boolean hasIssues() {
        return !issues.isEmpty();
    }

    /** True when no <code>ERROR</code> or <code>FATAL</code> issue was reported. */
    public boolean isValid() {
        return issues.stream().noneMatch(issue -> issue.severity().isProblem());
    }

    public long count(ValidationIssue.Severity severity) {
        return issues.stream().filter(issue -> issue.severity() == severity).count();
    }

    /** A one line summary, for example <code>Patient/12345: valid (2 warnings)</code>. */
    public String getSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(resourceName.isEmpty() ? "Resource" : resourceName);
        sb.append(": ");
        if (isValid()) {
            sb.append("valid");
        } else {
            long errors = count(ValidationIssue.Severity.ERROR) + count(ValidationIssue.Severity.FATAL);
            sb.append(errors).append(errors == 1 ? " error" : " errors");
        }
        long warnings = count(ValidationIssue.Severity.WARNING);
        long information = count(ValidationIssue.Severity.INFORMATION);
        if (warnings > 0) {
            sb.append(", ").append(warnings).append(warnings == 1 ? " warning" : " warnings");
        }
        if (information > 0) {
            sb.append(", ").append(information).append(" information");
        }
        if (!validatedProfiles.isEmpty()) {
            String labels = validatedProfiles.stream()
                    .map(ValidationProfile::label)
                    .filter(label -> !label.isEmpty())
                    .collect(java.util.stream.Collectors.joining(", "));
            if (!labels.isEmpty()) {
                sb.append(" against ").append(labels);
            }
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return getSummary();
    }
}