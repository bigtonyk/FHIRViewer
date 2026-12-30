package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationIssue.Severity;
import com.spiraleyes.fhirviewer.model.ValidationLevel;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.ActivePackage;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;

/** HTML, JSON and CSV export of a validation report. */
class ValidationReportExporterTest {

    private static final String NASTY_MESSAGE =
            "Bad \"code\", see line 1\n<script>alert('x')</script> & more";

    private static final ValidationProfile PROFILE = new ValidationProfile(
            "http://example.org/ig/StructureDefinition/profile-a", "Example Profile",
            "example.ig", "1.2.3");

    private static ValidationReport mixedReport() {
        ValidationRunContext context = new ValidationRunContext(
                Instant.parse("2026-12-27T10:15:30Z"), "Patient", "p1", "patient.json",
                Mode.AUTOMATIC, "", List.of(new ActivePackage("example.ig", "1.2.3", "4.0.1")),
                List.of("missing.dep#3.0.0"), "R4",
                List.of(new ValidationRunContext.UnresolvedProfile(
                        "http://example.org/missing", "example.ig", "1.2.3", false)),
                7L);
        List<ValidationIssue> issues = List.of(
                new ValidationIssue(Severity.ERROR, "base error", "Patient.name", 3, 5),
                new ValidationIssue(Severity.WARNING, NASTY_MESSAGE, "Patient.identifier", null, null)
                        .withLevel(ValidationLevel.IG_PROFILE, PROFILE),
                ValidationIssue.profileResolutionFailure(Severity.WARNING,
                        "Profile 'http://example.org/missing' could not be found.", "meta.profile",
                        null, null),
                new ValidationIssue(Severity.INFORMATION, "note with empty location", "", 7, null));
        return new ValidationReport("Patient/p1", issues, List.of(PROFILE), context);
    }

    @Test
    void htmlHasHeaderAndEscapesDynamicText() {
        String html = ValidationReportExporter.toHtml(mixedReport());

        assertTrue(html.startsWith("<!DOCTYPE html>"), "an HTML document is expected");
        assertTrue(html.contains("<meta charset=\"utf-8\">"));
        assertTrue(html.contains("patient.json"), "the source label must be shown");
        assertTrue(html.contains("2026-12-27T10:15:30Z"), "the run time must be shown");
        assertTrue(html.contains("automatic meta.profile"), "the mode must be shown");
        assertTrue(html.contains("Not valid"));
        assertTrue(html.contains("Example Profile"), "the profile title must be shown");
        assertTrue(html.contains(PROFILE.canonical()), "the profile canonical must be shown");
        assertTrue(html.contains("example.ig"), "the package id must be shown");
        assertTrue(html.contains("1.2.3"), "the exact package version must be shown");
        assertTrue(html.contains("missing.dep#3.0.0"), "unmet dependencies must be shown");
        assertTrue(html.contains("<h2>Unresolved profiles</h2>"),
                "the unresolved-profile block must be shown");
        assertTrue(html.contains("http://example.org/missing"),
                "the unresolved profile canonical must be shown");
        assertTrue(html.contains("Package example.ig 1.2.3 is installed but not active."),
                "the installed-but-inactive hint must be shown");

        assertFalse(html.toLowerCase(Locale.ROOT).contains("<script"),
                "no script tag may appear in the report");
        assertFalse(html.contains("http://example.org/ig/StructureDefinition/profile-a\"><"),
                "dynamic text must not break out of its element");
        assertTrue(html.contains("Bad &quot;code&quot;, see line 1\n"
                        + "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; more"),
                "the message must be escaped but keep its line break");

        assertTrue(html.contains(">ERROR (1)<"), "sections are grouped by severity");
        assertTrue(html.contains(">WARNING (2)<"));
        assertTrue(html.contains(">Needs packages (1)<"),
                "the missing-profile issue must be under 'needs packages'");
        assertTrue(html.contains("profile resolution failure"),
                "the missing-profile issue must show as a resolution failure");
        assertTrue(html.contains(">Example Profile 1.2.3 (1)<"),
                "inside a severity, issues are grouped by profile with the package version");
        assertTrue(html.contains(">FHIR R4 base (1)<"),
                "base issues are split by severity and then shown under the base group");
    }

    @Test
    void htmlOfAnEmptyReportSaysItIsValid() {
        String html = ValidationReportExporter.toHtml(ValidationReport.successful("Patient/p1"));

        assertTrue(html.contains(">Valid<"), "a valid report must say it is valid");
        assertFalse(html.contains("Not valid"));
        assertTrue(html.contains("No issues were reported"));
        assertTrue(html.contains("No IG profiles were used."));
        assertTrue(html.contains("None."), "unmet dependencies state is still shown");
        assertFalse(html.toLowerCase(Locale.ROOT).contains("<script"));
    }

    @Test
    void jsonHasVersionedSchemaAndKeepsAllIssues() throws Exception {
        ValidationReport report = mixedReport();
        String json = ValidationReportExporter.toJson(report);
        JsonNode root = new ObjectMapper().readTree(json);

        assertEquals(1, root.get("schemaVersion").asInt());
        assertEquals("Patient/p1", root.get("resourceName").asText());
        assertTrue(root.get("valid").isBoolean());
        assertFalse(root.get("valid").asBoolean());

        JsonNode context = root.get("runContext");
        assertEquals("2026-12-27T10:15:30Z", context.get("validatedAt").asText());
        assertEquals("patient.json", context.get("sourceLabel").asText());
        assertEquals("AUTOMATIC", context.get("mode").asText());
        assertEquals("automatic meta.profile", context.get("modeLabel").asText());
        assertEquals("example.ig", context.get("activePackages").get(0).get("name").asText());
        assertEquals("1.2.3", context.get("activePackages").get(0).get("version").asText());
        assertEquals("missing.dep#3.0.0", context.get("unmetDependencies").get(0).asText());
        assertEquals("R4", context.get("validatorFhirVersion").asText());
        JsonNode unresolved = context.get("unresolvedProfiles").get(0);
        assertEquals("http://example.org/missing", unresolved.get("canonical").asText());
        assertEquals("example.ig", unresolved.get("packageId").asText());
        assertEquals("1.2.3", unresolved.get("packageVersion").asText());
        assertTrue(unresolved.get("installed").asBoolean());
        assertFalse(unresolved.get("active").asBoolean());
        assertEquals("Package example.ig 1.2.3 is installed but not active.",
                unresolved.get("hint").asText());

        JsonNode profile = root.get("validatedProfiles").get(0);
        assertEquals(PROFILE.canonical(), profile.get("canonical").asText());
        assertEquals("Example Profile", profile.get("title").asText());
        assertEquals("example.ig", profile.get("packageId").asText());
        assertEquals("1.2.3", profile.get("packageVersion").asText());

        JsonNode issues = root.get("issues");
        assertEquals(4, issues.size());
        assertEquals(NASTY_MESSAGE, issues.get(1).get("message").asText(),
                "quotes, commas, newlines and markup must round-trip exactly");
        assertEquals("", issues.get(3).get("location").asText(),
                "an empty location must not be dropped");
        assertTrue(issues.get(2).get("profile").isNull(),
                "an issue without a profile must be kept with a null profile");
        assertTrue(issues.get(2).get("isProfileResolutionFailure").asBoolean());
        assertEquals("Patient.name", issues.get(0).get("location").asText());
        assertEquals(3, issues.get(0).get("line").asInt());
        assertTrue(issues.get(1).get("line").isNull());

        JsonNode groups = root.get("groups");
        assertTrue(groups.get("bySeverity").isArray());
        assertTrue(groups.get("byProfile").isArray());
        assertEquals(3, groups.get("bySeverity").size(), "ERROR, WARNING and INFORMATION are present");
        boolean hasNeedsPackages = false;
        for (JsonNode group : groups.get("byProfile")) {
            if (group.get("key").asText().equals("needs-packages")) {
                hasNeedsPackages = true;
                assertEquals(1, group.get("total").asInt());
            }
        }
        assertTrue(hasNeedsPackages, "the missing-profile issue must be grouped as needs packages");
    }

    @Test
    void jsonOfAnEmptyReportIsValidWithNoIssues() throws Exception {
        JsonNode root = new ObjectMapper().readTree(
                ValidationReportExporter.toJson(ValidationReport.successful("Patient/p1")));

        assertEquals(1, root.get("schemaVersion").asInt());
        assertTrue(root.get("valid").asBoolean());
        assertTrue(root.get("issues").isArray());
        assertEquals(0, root.get("issues").size());
        assertTrue(root.get("runContext").get("validatedAt").isNull());
        assertTrue(root.get("runContext").get("mode").isNull());
    }

    @Test
    void dependencyLinesListPackagesDependenciesAndResolvedHints() {
        List<String> lines = ValidationReportExporter.dependencyLines(mixedReport());

        assertTrue(lines.contains("Active packages: example.ig 1.2.3 (FHIR 4.0.1)"), lines.toString());
        assertTrue(lines.contains("Unmet dependencies: missing.dep#3.0.0"), lines.toString());
        assertTrue(lines.contains("Unresolved profile: http://example.org/missing - "
                        + "Package example.ig 1.2.3 is installed but not active."), lines.toString());

        List<String> empty = ValidationReportExporter.dependencyLines(
                ValidationReport.successful("Patient/p1"));
        assertEquals(List.of("Active packages: none", "Unmet dependencies: none",
                "Unresolved profiles: none"), empty);
    }

    @Test
    void csvQuotesFieldsAndKeepsEveryIssue() {
        String csv = ValidationReportExporter.toCsv(mixedReport());
        List<List<String>> rows = parseCsv(csv);

        assertEquals(5, rows.size(), "one header row and one row per issue");
        assertEquals(List.of("severity", "profile", "package", "packageVersion", "level",
                        "location", "line", "column", "message", "profileResolutionFailure",
                        "terminologyResolutionFailure"),
                rows.get(0));

        List<String> first = rows.get(1);
        assertEquals(11, first.size());
        assertEquals("ERROR", first.get(0));
        assertEquals("", first.get(1), "a base issue has no profile");
        assertEquals("FHIR R4", first.get(4));
        assertEquals("Patient.name", first.get(5));
        assertEquals("3", first.get(6));
        assertEquals("5", first.get(7));
        assertEquals("base error", first.get(8));
        assertEquals("false", first.get(9));

        List<String> nasty = rows.get(2);
        assertEquals("WARNING", nasty.get(0));
        assertEquals(PROFILE.canonical(), nasty.get(1));
        assertEquals("example.ig", nasty.get(2));
        assertEquals("1.2.3", nasty.get(3));
        assertEquals("IG profile", nasty.get(4));
        assertEquals(NASTY_MESSAGE, nasty.get(8),
                "the message must survive quoting and keep its newline");
        assertEquals("", nasty.get(6));
        assertEquals("", nasty.get(7));

        List<String> missing = rows.get(3);
        assertEquals("", missing.get(1));
        assertEquals("meta.profile", missing.get(5));
        assertEquals("true", missing.get(9), "the missing-profile flag must be set");
        assertEquals("false", missing.get(10));

        List<String> emptyLocation = rows.get(4);
        assertEquals("", emptyLocation.get(5), "an empty location is kept as an empty field");
        assertEquals("7", emptyLocation.get(6));
        assertEquals("", emptyLocation.get(7));
    }

    @Test
    void csvOfAnEmptyReportHasOnlyTheHeader() {
        String csv = ValidationReportExporter.toCsv(ValidationReport.successful("Patient/p1"));
        List<List<String>> rows = parseCsv(csv);

        assertEquals(1, rows.size());
        assertEquals(11, rows.get(0).size());
    }

    /** Minimal RFC 4180 parser for the test: quoted fields, doubled quotes, CRLF rows. */
    private static List<List<String>> parseCsv(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                i++;
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }
}
