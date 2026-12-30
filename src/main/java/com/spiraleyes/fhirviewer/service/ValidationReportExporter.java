package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.service.ValidationGrouping.IssueGroup;

/**
 * Formats a validation report as HTML, JSON or CSV text.
 *
 * <p>Pure logic: returns strings, writes no files and throws no I/O errors. Use
 * {@link ValidationReportFileWriter} to save the text. All dynamic text is
 * escaped, so issue messages with quotes, commas, newlines or markup stay safe
 * in every format.</p>
 *
 * <p>The same three formats are available for a
 * {@link ValidationBatchReport}: every resource is included with its own run
 * context, profiles and package versions.</p>
 */
public final class ValidationReportExporter {

    /** Schema version written into the JSON report. */
    public static final int JSON_SCHEMA_VERSION = 1;

    /** Schema version written into a multi-resource (batch) JSON report. */
    public static final int JSON_BATCH_SCHEMA_VERSION = 2;

    /** Header row of the CSV export. */
    public static final String CSV_HEADER =
            "severity,profile,package,packageVersion,level,location,line,column,message,"
                    + "profileResolutionFailure,terminologyResolutionFailure";

    /** Header row of a batch CSV export: the resource and source come first. */
    public static final String BATCH_CSV_HEADER = "resource,source," + CSV_HEADER;

    /** Text shown in every format when a batch was cancelled before it finished. */
    public static final String PARTIAL_BATCH_NOTE =
            "The batch was cancelled. This report is partial and includes only the resources that finished.";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ValidationReportExporter() {
    }

    /**
     * Plain-text lines of the dependency block: active packages with exact
     * versions, unmet dependencies and unresolved profiles with a plain hint.
     * The Validation Workbench shows these lines and HTML/JSON exports carry
     * the same data in their own structure.
     */
    public static List<String> dependencyLines(ValidationReport report) {
        ValidationRunContext context = report == null
                ? ValidationRunContext.empty() : report.getContext();
        return dependencyLinesFor(context, context.unresolvedProfiles());
    }

    /** Dependency lines for a batch: its package state plus every unresolved profile. */
    public static List<String> dependencyLines(ValidationBatchReport batch) {
        ValidationRunContext context = batch == null
                ? ValidationRunContext.empty() : batch.context();
        return dependencyLinesFor(context, batchUnresolved(batch));
    }

    private static List<String> dependencyLinesFor(ValidationRunContext context,
            List<ValidationRunContext.UnresolvedProfile> unresolvedProfiles) {
        List<String> lines = new ArrayList<>();
        if (context.activePackages().isEmpty()) {
            lines.add("Active packages: none");
        } else {
            List<String> labels = new ArrayList<>();
            for (ValidationRunContext.ActivePackage active : context.activePackages()) {
                labels.add(active.fhirVersion().isEmpty()
                        ? active.label()
                        : active.label() + " (FHIR " + active.fhirVersion() + ")");
            }
            lines.add("Active packages: " + String.join(", ", labels));
        }
        lines.add(context.unmetDependencies().isEmpty()
                ? "Unmet dependencies: none"
                : "Unmet dependencies: " + String.join(", ", context.unmetDependencies()));
        if (unresolvedProfiles.isEmpty()) {
            lines.add("Unresolved profiles: none");
        } else {
            for (ValidationRunContext.UnresolvedProfile unresolved : unresolvedProfiles) {
                lines.add("Unresolved profile: " + unresolved.canonical()
                        + " - " + unresolved.hint());
            }
        }
        return List.copyOf(lines);
    }

    /**
     * A standalone HTML report: header with the run details, profiles, active
     * packages and unmet dependencies, summary counts, then issue sections
     * grouped by severity and, within each severity, by profile. The HTML uses
     * inline styles only, has no scripts and loads no remote assets.
     */
    public static String toHtml(ValidationReport report) {
        StringBuilder sb = startHtml(report);
        appendIssuesBySeverity(sb, report, "h2", "h2", "h3");
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /**
     * HTML report with one section per group of the given grouping. The group
     * indexes must refer to {@code report.getIssues()}.
     */
    public static String toHtml(ValidationReport report, List<IssueGroup> grouping) {
        StringBuilder sb = startHtml(report);
        sb.append("<h2>Issues</h2>\n");
        List<IssueGroup> groups = grouping == null ? List.of() : grouping;
        if (groups.isEmpty()) {
            sb.append("<p>")
                    .append(report.getIssues().isEmpty()
                            ? "No issues were reported. The resource is valid."
                            : "No groups were given for the issues.")
                    .append("</p>\n");
        } else {
            for (IssueGroup group : groups) {
                sb.append("<section>\n<h2>").append(esc(group.label()))
                        .append(" (").append(group.total()).append(")</h2>\n");
                appendIssueTable(sb, report.getIssues(), group.issueIndexes());
                sb.append("</section>\n");
            }
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /**
     * HTML report of a batch: a batch header with totals and package state, then
     * one section per resource with its own run details, profiles and issues
     * grouped by severity then profile.
     */
    public static String toHtml(ValidationBatchReport batch) {
        StringBuilder sb = htmlHead("Validation batch report");
        sb.append("<h1>Validation batch report</h1>\n");
        ValidationRunContext context = batch.context();
        sb.append("<table>\n<tbody>\n");
        headerRow(sb, "Resources", Integer.toString(batch.resourceCount()));
        headerRow(sb, "Validated at", context.validatedAt() == null
                ? "Not recorded" : context.validatedAt().toString());
        headerRow(sb, "Mode", context.mode() == null
                ? "Not recorded" : context.mode().label());
        if (!context.requestedProfile().isEmpty()) {
            headerRow(sb, "Requested profile", context.requestedProfile());
        }
        sb.append("<tr><th>Result</th><td>")
                .append(batch.isValid()
                        ? "<span class=\"status-valid\">Valid</span>"
                        : "<span class=\"status-invalid\">Not valid</span>")
                .append("</td></tr>\n");
        headerRow(sb, "Summary", batch.getSummary());
        headerRow(sb, "Validator FHIR version", context.validatorFhirVersion().isEmpty()
                ? "Not recorded" : context.validatorFhirVersion());
        sb.append("</tbody>\n</table>\n");

        if (batch.partial()) {
            sb.append("<p class=\"status-invalid\">").append(esc(PARTIAL_BATCH_NOTE))
                    .append("</p>\n");
        }
        if (!batch.notices().isEmpty()) {
            sb.append("<h2>Notes</h2>\n<ul>\n");
            for (String notice : batch.notices()) {
                sb.append("<li>").append(esc(notice)).append("</li>\n");
            }
            sb.append("</ul>\n");
        }

        appendDependencyTables(sb, context, batchUnresolved(batch), "h2");

        for (ValidationBatchReport.Entry entry : batch.entries()) {
            String label = entry.resourceName().isBlank()
                    ? ValidationGrouping.NO_RESOURCE_LABEL : entry.resourceName();
            sb.append("<section>\n<h2>Resource: ").append(esc(label)).append("</h2>\n");
            if (entry.failed()) {
                sb.append("<p class=\"status-invalid\">Not loaded or validated: ")
                        .append(esc(entry.failure())).append("</p>\n");
            }
            appendRunTable(sb, entry.report(), false);
            appendProfilesTable(sb, entry.report(), "h3");
            appendIssuesBySeverity(sb, entry.report(), "h3", "h4", "h5");
            sb.append("</section>\n");
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /** JSON report with {@code schemaVersion: 1}: run context, profiles, groups and issues. */
    public static String toJson(ValidationReport report) {
        return writeJson(reportNode(report));
    }

    /**
     * JSON report of a batch with {@code schemaVersion: 2}: batch state, batch
     * run context, one embedded report per resource, and resource groups.
     */
    public static String toJson(ValidationBatchReport batch) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("schemaVersion", JSON_BATCH_SCHEMA_VERSION);
        root.put("batch", true);
        root.put("partial", batch.partial());
        root.put("valid", batch.isValid());
        root.put("summary", batch.getSummary());

        ObjectNode counts = root.putObject("summaryCounts");
        for (ValidationIssue.Severity severity : ValidationIssue.Severity.values()) {
            counts.put(severity.name(), batch.count(severity));
        }
        counts.put("total", batch.totalIssues());
        counts.put("resources", batch.resourceCount());
        counts.put("failed", batch.failedCount());

        ArrayNode notices = root.putArray("notices");
        for (String notice : batch.notices()) {
            notices.add(notice);
        }
        root.put("partialNote", batch.partial() ? PARTIAL_BATCH_NOTE : null);

        ObjectNode runContext = root.putObject("runContext");
        writeRunContext(runContext, batch.context());

        ArrayNode resources = root.putArray("resources");
        for (ValidationBatchReport.Entry entry : batch.entries()) {
            ObjectNode node = reportNode(entry.report());
            node.put("sourceLabel", entry.sourceLabel());
            node.put("failed", entry.failed());
            if (entry.failed()) {
                node.put("failure", entry.failure());
            } else {
                node.putNull("failure");
            }
            resources.add(node);
        }

        ValidationReport combined = batch.combinedReport();
        ObjectNode groups = root.putObject("groups");
        writeGroups(groups.putArray("byResource"), ValidationGrouping.byResource(batch));
        writeGroups(groups.putArray("bySeverity"), ValidationGrouping.bySeverity(combined));
        writeGroups(groups.putArray("byProfile"), ValidationGrouping.byProfile(combined));
        return writeJson(root);
    }

    /**
     * CSV report: one header row and one row per issue. Fields with commas,
     * quotes or line breaks are quoted per RFC 4180; newlines in messages are
     * kept inside their quoted field. Rows end with CRLF.
     */
    public static String toCsv(ValidationReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append(CSV_HEADER).append("\r\n");
        for (ValidationIssue issue : report.getIssues()) {
            appendCsvRow(sb, List.of(), issue);
        }
        return sb.toString();
    }

    /**
     * CSV report of a batch: one header row and one row per issue of every
     * resource, with the resource and source labels as the first two columns.
     */
    public static String toCsv(ValidationBatchReport batch) {
        StringBuilder sb = new StringBuilder();
        sb.append(BATCH_CSV_HEADER).append("\r\n");
        for (ValidationBatchReport.Entry entry : batch.entries()) {
            String resource = entry.resourceName();
            for (ValidationIssue issue : entry.report().getIssues()) {
                appendCsvRow(sb, List.of(resource == null ? "" : resource, entry.sourceLabel()), issue);
            }
        }
        return sb.toString();
    }

    /** One report node with schemaVersion 1, shared by single and batch JSON exports. */
    private static ObjectNode reportNode(ValidationReport report) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("schemaVersion", JSON_SCHEMA_VERSION);
        root.put("resourceName", report.getResourceName());
        root.put("valid", report.isValid());
        root.put("summary", report.getSummary());

        ObjectNode counts = root.putObject("summaryCounts");
        for (ValidationIssue.Severity severity : ValidationIssue.Severity.values()) {
            counts.put(severity.name(), report.count(severity));
        }
        counts.put("total", report.getIssues().size());

        ObjectNode runContext = root.putObject("runContext");
        writeRunContext(runContext, report.getContext());

        ArrayNode profiles = root.putArray("validatedProfiles");
        for (ValidationProfile profile : report.getValidatedProfiles()) {
            profiles.add(profileNode(profile));
        }

        ObjectNode groups = root.putObject("groups");
        writeGroups(groups.putArray("bySeverity"), ValidationGrouping.bySeverity(report));
        writeGroups(groups.putArray("byProfile"), ValidationGrouping.byProfile(report));

        ArrayNode issues = root.putArray("issues");
        for (ValidationIssue issue : report.getIssues()) {
            ObjectNode node = issues.addObject();
            node.put("severity", issue.severity().name());
            node.put("level", issue.level().name());
            node.put("levelDisplay", issue.level().getDisplayName());
            node.put("message", issue.message());
            node.put("location", issue.location());
            if (issue.line() == null) {
                node.putNull("line");
            } else {
                node.put("line", issue.line());
            }
            if (issue.column() == null) {
                node.putNull("column");
            } else {
                node.put("column", issue.column());
            }
            node.put("isProfileResolutionFailure", issue.isProfileResolutionFailure());
            node.put("isTerminologyResolutionFailure", issue.isTerminologyResolutionFailure());
            if (issue.profile() == null) {
                node.putNull("profile");
            } else {
                node.set("profile", profileNode(issue.profile()));
            }
        }
        return root;
    }

    private static void writeRunContext(ObjectNode runContext, ValidationRunContext context) {
        runContext.put("validatedAt",
                context.validatedAt() == null ? null : context.validatedAt().toString());
        runContext.put("resourceType", context.resourceType());
        runContext.put("resourceId", context.resourceId());
        runContext.put("sourceLabel", context.sourceLabel());
        runContext.put("mode", context.mode() == null ? null : context.mode().name());
        runContext.put("modeLabel", context.mode() == null ? null : context.mode().label());
        runContext.put("requestedProfile", context.requestedProfile());
        ArrayNode packages = runContext.putArray("activePackages");
        for (ValidationRunContext.ActivePackage active : context.activePackages()) {
            ObjectNode node = packages.addObject();
            node.put("name", active.name());
            node.put("version", active.version());
            node.put("fhirVersion", active.fhirVersion());
        }
        ArrayNode unmet = runContext.putArray("unmetDependencies");
        for (String dependency : context.unmetDependencies()) {
            unmet.add(dependency);
        }
        ArrayNode unresolved = runContext.putArray("unresolvedProfiles");
        for (ValidationRunContext.UnresolvedProfile profile : context.unresolvedProfiles()) {
            ObjectNode node = unresolved.addObject();
            node.put("canonical", profile.canonical());
            node.put("packageId", profile.packageId());
            node.put("packageVersion", profile.packageVersion());
            node.put("installed", profile.installed());
            node.put("active", profile.active());
            node.put("hint", profile.hint());
        }
        runContext.put("validatorFhirVersion", context.validatorFhirVersion());
    }

    private static String writeJson(ObjectNode root) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            // The tree only holds plain strings, numbers and booleans, so this cannot happen.
            throw new IllegalStateException("Could not write validation report as JSON", failure);
        }
    }

    private static StringBuilder htmlHead(String titleText) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
        sb.append("<title>").append(esc(titleText)).append("</title>\n");
        sb.append("<style>\n");
        sb.append("body{font-family:system-ui,-apple-system,'Segoe UI',Arial,sans-serif;")
                .append("margin:2rem;color:#1b1f23;line-height:1.45;}\n");
        sb.append("h1{font-size:1.5rem;} h2{font-size:1.2rem;margin-top:2rem;")
                .append("border-bottom:1px solid #d0d7de;padding-bottom:.25rem;}\n");
        sb.append("h3{font-size:1.05rem;margin-top:1.25rem;}\n");
        sb.append("h4{font-size:1rem;margin-top:1rem;} h5{font-size:.95rem;margin-top:.75rem;}\n");
        sb.append("table{border-collapse:collapse;width:100%;margin:.5rem 0 1rem;}\n");
        sb.append("th,td{border:1px solid #d0d7de;padding:.35rem .5rem;text-align:left;")
                .append("vertical-align:top;}\n");
        sb.append("th{background:#f6f8fa;}\n");
        sb.append(".status-valid{color:#1a7f37;font-weight:600;}")
                .append(".status-invalid{color:#cf222e;font-weight:600;}\n");
        sb.append(".message{white-space:pre-wrap;}\n");
        sb.append("</style>\n</head>\n<body>\n");
        return sb;
    }

    private static StringBuilder startHtml(ValidationReport report) {
        ValidationRunContext context = report.getContext();
        StringBuilder sb = htmlHead("Validation report - " + (report.getResourceName().isEmpty()
                ? ValidationGrouping.NO_RESOURCE_LABEL : report.getResourceName()));
        sb.append("<h1>Validation report</h1>\n");
        appendRunTable(sb, report, true);
        appendProfilesTable(sb, report, "h2");
        appendDependencyTables(sb, context, context.unresolvedProfiles(), "h2");

        sb.append("<h2>Summary</h2>\n");
        sb.append("<table>\n<thead><tr><th>Severity</th><th>Count</th></tr></thead>\n<tbody>\n");
        for (ValidationIssue.Severity severity : ValidationIssue.Severity.values()) {
            sb.append("<tr><td>").append(esc(severity.name())).append("</td><td>")
                    .append(report.count(severity)).append("</td></tr>\n");
        }
        sb.append("<tr><th>Total</th><th>").append(report.getIssues().size())
                .append("</th></tr>\n");
        sb.append("</tbody>\n</table>\n");
        return sb;
    }

    private static void appendRunTable(StringBuilder sb, ValidationReport report,
            boolean includeResource) {
        ValidationRunContext context = report.getContext();
        sb.append("<table>\n<tbody>\n");
        if (includeResource) {
            headerRow(sb, "Resource", report.getResourceName().isEmpty()
                    ? ValidationGrouping.NO_RESOURCE_LABEL : report.getResourceName());
        }
        headerRow(sb, "Source", context.sourceLabel().isEmpty()
                ? "Not recorded" : context.sourceLabel());
        headerRow(sb, "Validated at", context.validatedAt() == null
                ? "Not recorded" : context.validatedAt().toString());
        headerRow(sb, "Mode", context.mode() == null
                ? "Not recorded" : context.mode().label());
        if (!context.requestedProfile().isEmpty()) {
            headerRow(sb, "Requested profile", context.requestedProfile());
        }
        sb.append("<tr><th>Result</th><td>")
                .append(report.isValid()
                        ? "<span class=\"status-valid\">Valid</span>"
                        : "<span class=\"status-invalid\">Not valid</span>")
                .append("</td></tr>\n");
        headerRow(sb, "Summary", report.getSummary());
        headerRow(sb, "Validator FHIR version", context.validatorFhirVersion().isEmpty()
                ? "Not recorded" : context.validatorFhirVersion());
        sb.append("</tbody>\n</table>\n");
    }

    private static void appendProfilesTable(StringBuilder sb, ValidationReport report,
            String heading) {
        sb.append("<").append(heading).append(">Profiles</").append(heading).append(">\n");
        if (report.getValidatedProfiles().isEmpty()) {
            sb.append("<p>No IG profiles were used.</p>\n");
            return;
        }
        sb.append("<table>\n<thead><tr><th>Title</th><th>Canonical</th>")
                .append("<th>Package</th><th>Package version</th></tr></thead>\n<tbody>\n");
        for (ValidationProfile profile : report.getValidatedProfiles()) {
            sb.append("<tr><td>").append(esc(profile.title())).append("</td>")
                    .append("<td>").append(esc(profile.canonical())).append("</td>")
                    .append("<td>").append(esc(profile.packageId())).append("</td>")
                    .append("<td>").append(esc(profile.packageVersion())).append("</td></tr>\n");
        }
        sb.append("</tbody>\n</table>\n");
    }

    private static void appendDependencyTables(StringBuilder sb, ValidationRunContext context,
            List<ValidationRunContext.UnresolvedProfile> unresolvedProfiles, String heading) {
        sb.append("<").append(heading).append(">Active packages</").append(heading).append(">\n");
        if (context.activePackages().isEmpty()) {
            sb.append("<p>No IG packages were active.</p>\n");
        } else {
            sb.append("<table>\n<thead><tr><th>Package</th><th>Version</th>")
                    .append("<th>FHIR version</th></tr></thead>\n<tbody>\n");
            for (ValidationRunContext.ActivePackage active : context.activePackages()) {
                sb.append("<tr><td>").append(esc(active.name())).append("</td>")
                        .append("<td>").append(esc(active.version())).append("</td>")
                        .append("<td>").append(esc(active.fhirVersion())).append("</td></tr>\n");
            }
            sb.append("</tbody>\n</table>\n");
        }

        sb.append("<").append(heading).append(">Unmet dependencies</").append(heading).append(">\n");
        if (context.unmetDependencies().isEmpty()) {
            sb.append("<p>None.</p>\n");
        } else {
            sb.append("<ul>\n");
            for (String dependency : context.unmetDependencies()) {
                sb.append("<li>").append(esc(dependency)).append("</li>\n");
            }
            sb.append("</ul>\n");
        }

        sb.append("<").append(heading).append(">Unresolved profiles</").append(heading).append(">\n");
        if (unresolvedProfiles.isEmpty()) {
            sb.append("<p>None.</p>\n");
        } else {
            sb.append("<ul>\n");
            for (ValidationRunContext.UnresolvedProfile profile : unresolvedProfiles) {
                sb.append("<li><strong>").append(esc(profile.canonical()))
                        .append("</strong> - ").append(esc(profile.hint())).append("</li>\n");
            }
            sb.append("</ul>\n");
        }
    }

    private static void appendIssuesBySeverity(StringBuilder sb, ValidationReport report,
            String issuesTag, String severityTag, String profileTag) {
        sb.append("<").append(issuesTag).append(">Issues</").append(issuesTag).append(">\n");
        if (report.getIssues().isEmpty()) {
            sb.append("<p>No issues were reported. The resource is valid.</p>\n");
            return;
        }
        for (IssueGroup severityGroup : ValidationGrouping.bySeverity(report)) {
            sb.append("<section>\n<").append(severityTag).append(">")
                    .append(esc(severityGroup.label()))
                    .append(" (").append(severityGroup.total()).append(")</")
                    .append(severityTag).append(">\n");
            List<ValidationIssue> severityIssues = new ArrayList<>();
            for (int index : severityGroup.issueIndexes()) {
                severityIssues.add(report.getIssues().get(index));
            }
            ValidationReport slice = new ValidationReport(report.getResourceName(),
                    severityIssues, report.getValidatedProfiles(), report.getContext());
            for (IssueGroup profileGroup : ValidationGrouping.byProfile(slice)) {
                sb.append("<").append(profileTag).append(">").append(esc(profileGroup.label()))
                        .append(" (").append(profileGroup.total()).append(")</")
                        .append(profileTag).append(">\n");
                List<Integer> originalIndexes = new ArrayList<>();
                for (int sliceIndex : profileGroup.issueIndexes()) {
                    originalIndexes.add(severityGroup.issueIndexes().get(sliceIndex));
                }
                appendIssueTable(sb, report.getIssues(), originalIndexes);
            }
            sb.append("</section>\n");
        }
    }

    private static void headerRow(StringBuilder sb, String name, String value) {
        sb.append("<tr><th>").append(esc(name)).append("</th><td>")
                .append(esc(value)).append("</td></tr>\n");
    }

    private static void appendIssueTable(StringBuilder sb, List<ValidationIssue> issues,
            List<Integer> originalIndexes) {
        if (originalIndexes.isEmpty()) {
            sb.append("<p>No issues.</p>\n");
            return;
        }
        sb.append("<table>\n<thead><tr><th>Severity</th><th>Level</th><th>Profile</th>")
                .append("<th>Location</th><th>Message</th><th>Flags</th></tr></thead>\n<tbody>\n");
        for (int original : originalIndexes) {
            ValidationIssue issue = issues.get(original);
            sb.append("<tr id=\"issue-").append(original + 1).append("\">");
            sb.append("<td>").append(esc(issue.severity().name())).append("</td>");
            sb.append("<td>").append(esc(issue.level().getDisplayName())).append("</td>");
            sb.append("<td>").append(esc(profileText(issue))).append("</td>");
            sb.append("<td>").append(esc(locationText(issue))).append("</td>");
            sb.append("<td class=\"message\">").append(esc(issue.message())).append("</td>");
            sb.append("<td>").append(esc(flagsText(issue))).append("</td>");
            sb.append("</tr>\n");
        }
        sb.append("</tbody>\n</table>\n");
    }

    private static String profileText(ValidationIssue issue) {
        ValidationProfile profile = issue.profile();
        if (profile == null || profile.canonical().isEmpty()) {
            return "\u2014";
        }
        return profile.label().isEmpty() ? profile.canonical() : profile.label();
    }

    private static String locationText(ValidationIssue issue) {
        String location = issue.location();
        if (issue.line() == null) {
            return location.isEmpty() ? "\u2014" : location;
        }
        String position = "line " + issue.line()
                + (issue.column() == null ? "" : ", column " + issue.column());
        return location.isEmpty() ? position : location + " (" + position + ")";
    }

    private static String flagsText(ValidationIssue issue) {
        List<String> flags = new ArrayList<>();
        if (issue.isProfileResolutionFailure()) {
            flags.add("profile resolution failure");
        }
        if (issue.isTerminologyResolutionFailure()) {
            flags.add("terminology resolution failure");
        }
        return flags.isEmpty() ? "\u2014" : String.join("; ", flags);
    }

    private static ObjectNode profileNode(ValidationProfile profile) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("canonical", profile.canonical());
        node.put("title", profile.title());
        node.put("packageId", profile.packageId());
        node.put("packageVersion", profile.packageVersion());
        node.put("label", profile.label());
        return node;
    }

    private static void writeGroups(ArrayNode target, List<IssueGroup> groups) {
        for (IssueGroup group : groups) {
            ObjectNode node = target.addObject();
            node.put("key", group.key());
            node.put("label", group.label());
            node.put("total", group.total());
            ObjectNode counts = node.putObject("counts");
            for (ValidationIssue.Severity severity : ValidationIssue.Severity.values()) {
                counts.put(severity.name(), group.count(severity));
            }
            ArrayNode indexes = node.putArray("issueIndexes");
            for (int index : group.issueIndexes()) {
                indexes.add(index);
            }
        }
    }

    private static void appendCsvRow(StringBuilder sb, List<String> leading,
            ValidationIssue issue) {
        ValidationProfile profile = issue.profile();
        List<String> fields = new ArrayList<>();
        fields.addAll(leading);
        fields.add(issue.severity().name());
        fields.add(profile == null ? "" : profile.canonical());
        fields.add(profile == null ? "" : profile.packageId());
        fields.add(profile == null ? "" : profile.packageVersion());
        fields.add(issue.level().getDisplayName());
        fields.add(issue.location());
        fields.add(issue.line() == null ? "" : issue.line().toString());
        fields.add(issue.column() == null ? "" : issue.column().toString());
        fields.add(issue.message());
        fields.add(Boolean.toString(issue.isProfileResolutionFailure()));
        fields.add(Boolean.toString(issue.isTerminologyResolutionFailure()));
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(csvField(fields.get(i)));
        }
        sb.append("\r\n");
    }

    private static String csvField(String value) {
        String text = value == null ? "" : value;
        boolean needsQuotes = text.indexOf(',') >= 0 || text.indexOf('"') >= 0
                || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
        if (!needsQuotes) {
            return text;
        }
        return '"' + text.replace("\"", "\"\"") + '"';
    }

    private static List<ValidationRunContext.UnresolvedProfile> batchUnresolved(
            ValidationBatchReport batch) {
        if (batch == null) {
            return List.of();
        }
        List<ValidationRunContext.UnresolvedProfile> merged = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        List<ValidationRunContext.UnresolvedProfile> candidates =
                new ArrayList<>(batch.context().unresolvedProfiles());
        for (ValidationBatchReport.Entry entry : batch.entries()) {
            candidates.addAll(entry.report().getContext().unresolvedProfiles());
        }
        for (ValidationRunContext.UnresolvedProfile profile : candidates) {
            if (!seen.contains(profile.canonical())) {
                seen.add(profile.canonical());
                merged.add(profile);
            }
        }
        return List.copyOf(merged);
    }

    private static String esc(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
