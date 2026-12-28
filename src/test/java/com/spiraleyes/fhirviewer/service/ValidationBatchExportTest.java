package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport.Entry;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationIssue.Severity;
import com.spiraleyes.fhirviewer.model.ValidationLevel;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.ActivePackage;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.UnresolvedProfile;

/** HTML, JSON and CSV export of a multi-resource (batch) report. */
class ValidationBatchExportTest {

    private static final String NASTY_MESSAGE =
            "Bad \"code\", see line 1\n<script>alert('x')</script> & more";

    private static final ValidationProfile PROFILE = new ValidationProfile(
            "http://example.org/ig/StructureDefinition/profile-a", "Example Profile",
            "example.ig", "1.2.3");
    private static final String MISSING_PROFILE = "http://example.org/missing";

    private static ValidationRunContext packageState(String type, String id, String source,
            List<UnresolvedProfile> unresolved) {
        return new ValidationRunContext(Instant.parse("2026-12-27T10:15:30Z"), type, id, source,
                Mode.AUTOMATIC, "", List.of(new ActivePackage("example.ig", "1.2.3", "4.0.1")),
                List.of("missing.dep#3.0.0"), "R4", unresolved, 7L);
    }

    private static ValidationBatchReport batch(boolean partial) {
        List<UnresolvedProfile> unresolved = List.of(new UnresolvedProfile(
                MISSING_PROFILE, "example.ig", "1.2.3", false));
        List<ValidationIssue> issues = List.of(
                new ValidationIssue(Severity.ERROR, "base error", "Patient.name", 3, 5),
                new ValidationIssue(Severity.WARNING, NASTY_MESSAGE, "Patient.identifier", null, null)
                        .withLevel(ValidationLevel.IG_PROFILE, PROFILE));
        ValidationReport patient = new ValidationReport("Patient/p1", issues, List.of(PROFILE),
                packageState("Patient", "p1", "patient.json", unresolved));
        ValidationIssue failureIssue = new ValidationIssue(Severity.ERROR,
                "Could not validate bad.json: broken JSON", "", null, null);
        ValidationReport failed = new ValidationReport("bad.json", List.of(failureIssue),
                List.of(), packageState("", "", "bad.json", List.of()));
        ValidationRunContext batchContext = new ValidationRunContext(
                Instant.parse("2026-12-27T10:16:00Z"), "", "", "", Mode.AUTOMATIC, "",
                List.of(new ActivePackage("example.ig", "1.2.3", "4.0.1")),
                List.of("missing.dep#3.0.0"), "R4", unresolved, 7L);
        return new ValidationBatchReport(List.of(
                new Entry("patient.json", patient, ""),
                new Entry("bad.json", failed, "broken JSON")),
                partial, batchContext, List.of("Only the first 2 resources were validated."));
    }

    @Test
    @DisplayName("Batch HTML lists every resource with its own context, escaped messages and the partial note")
    void htmlListsEveryResource() {
        String html = ValidationReportExporter.toHtml(batch(true));

        assertTrue(html.startsWith("<!DOCTYPE html>"));
        assertTrue(html.contains("<h1>Validation batch report</h1>"), html);
        assertTrue(html.contains("<h2>Resource: Patient/p1</h2>"), html);
        assertTrue(html.contains("<h2>Resource: bad.json</h2>"), html);
        assertTrue(html.contains("patient.json"));
        assertTrue(html.contains("bad.json"));
        assertTrue(html.contains("Example Profile"), "the profile title is shown");
        assertTrue(html.contains(PROFILE.canonical()), "the profile canonical is shown");
        assertTrue(html.contains("1.2.3"), "the exact package version is shown");
        assertTrue(html.contains("missing.dep#3.0.0"));
        assertTrue(html.contains("Package example.ig 1.2.3 is installed but not active."));
        assertTrue(html.contains("Not loaded or validated: broken JSON"), html);
        assertTrue(html.contains("Could not validate bad.json: broken JSON"), html);
        assertTrue(html.contains(ValidationReportExporter.PARTIAL_BATCH_NOTE),
                "the partial note must be shown when cancelled");
        assertTrue(html.contains("Only the first 2 resources were validated."));
        assertTrue(html.contains("Bad &quot;code&quot;, see line 1\n"
                        + "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; more"),
                "batch messages are escaped like single reports");
        assertFalse(html.toLowerCase(Locale.ROOT).contains("<script"),
                "no script tag may appear in the batch report");
        assertTrue(html.contains("Not valid"));
        assertTrue(html.contains(">ERROR (1)<"));

        String complete = ValidationReportExporter.toHtml(batch(false));
        assertFalse(complete.contains(ValidationReportExporter.PARTIAL_BATCH_NOTE),
                "a complete batch must not say it was cancelled");
    }

    @Test
    @DisplayName("Batch JSON has schema version 2, one report per resource with own run context, and resource groups")
    void jsonHasEveryResourceAndOwnContext() throws Exception {
        JsonNode root = new ObjectMapper().readTree(ValidationReportExporter.toJson(batch(true)));

        assertEquals(ValidationReportExporter.JSON_BATCH_SCHEMA_VERSION,
                root.get("schemaVersion").asInt());
        assertEquals(2, root.get("schemaVersion").asInt());
        assertTrue(root.get("batch").asBoolean());
        assertTrue(root.get("partial").asBoolean());
        assertFalse(root.get("valid").asBoolean());
        assertEquals("2 resources: 1 not valid, 1 failed (partial)", root.get("summary").asText());
        assertEquals(ValidationReportExporter.PARTIAL_BATCH_NOTE,
                root.get("partialNote").asText());
        assertEquals("Only the first 2 resources were validated.",
                root.get("notices").get(0).asText());
        assertEquals(3, root.get("summaryCounts").get("total").asInt());
        assertEquals(2, root.get("summaryCounts").get("resources").asInt());
        assertEquals(1, root.get("summaryCounts").get("failed").asInt());
        assertEquals("example.ig", root.get("runContext").get("activePackages").get(0)
                .get("name").asText());
        assertEquals("1.2.3", root.get("runContext").get("activePackages").get(0)
                .get("version").asText());

        JsonNode resources = root.get("resources");
        assertEquals(2, resources.size());

        JsonNode first = resources.get(0);
        assertEquals("Patient/p1", first.get("resourceName").asText());
        assertEquals("patient.json", first.get("sourceLabel").asText());
        assertFalse(first.get("failed").asBoolean());
        assertTrue(first.get("failure").isNull());
        assertEquals("patient.json", first.get("runContext").get("sourceLabel").asText());
        assertEquals("2026-12-27T10:15:30Z", first.get("runContext").get("validatedAt").asText());
        assertEquals("1.2.3", first.get("runContext").get("activePackages").get(0)
                .get("version").asText());
        assertEquals(MISSING_PROFILE, first.get("runContext").get("unresolvedProfiles").get(0)
                .get("canonical").asText());
        assertEquals(PROFILE.canonical(), first.get("validatedProfiles").get(0)
                .get("canonical").asText());
        assertEquals("1.2.3", first.get("validatedProfiles").get(0)
                .get("packageVersion").asText());
        assertEquals(2, first.get("issues").size());
        assertEquals(NASTY_MESSAGE, first.get("issues").get(1).get("message").asText());

        JsonNode second = resources.get(1);
        assertEquals("bad.json", second.get("resourceName").asText());
        assertEquals("bad.json", second.get("sourceLabel").asText());
        assertTrue(second.get("failed").asBoolean());
        assertEquals("broken JSON", second.get("failure").asText());
        assertEquals(1, second.get("issues").size());
        assertTrue(second.get("issues").get(0).get("message").asText()
                .contains("Could not validate bad.json"));

        JsonNode byResource = root.get("groups").get("byResource");
        assertEquals(2, byResource.size());
        assertEquals("Patient/p1", byResource.get(0).get("label").asText());
        assertEquals(2, byResource.get(0).get("total").asInt());
        assertEquals("bad.json", byResource.get(1).get("label").asText());
        assertEquals(1, byResource.get(1).get("total").asInt());
        assertTrue(root.get("groups").get("bySeverity").isArray());
        assertTrue(root.get("groups").get("byProfile").isArray());

        JsonNode completeRoot = new ObjectMapper()
                .readTree(ValidationReportExporter.toJson(batch(false)));
        assertFalse(completeRoot.get("partial").asBoolean());
        assertTrue(completeRoot.get("partialNote").isNull());
    }

    @Test
    @DisplayName("Batch CSV starts with resource and source columns and keeps every issue row")
    void csvHasResourceColumns() {
        String csv = ValidationReportExporter.toCsv(batch(true));
        List<List<String>> rows = parseCsv(csv);

        assertEquals(4, rows.size(), "one header row and one row per issue of every resource");
        assertEquals(13, rows.get(0).size());
        assertEquals(List.of("resource", "source"), rows.get(0).subList(0, 2));
        assertEquals("severity", rows.get(0).get(2));

        List<String> first = rows.get(1);
        assertEquals("Patient/p1", first.get(0));
        assertEquals("patient.json", first.get(1));
        assertEquals("ERROR", first.get(2));
        assertEquals("base error", first.get(10));

        List<String> nasty = rows.get(2);
        assertEquals("Patient/p1", nasty.get(0));
        assertEquals(PROFILE.canonical(), nasty.get(3), "the profile canonical column");
        assertEquals("1.2.3", nasty.get(5), "the package version column");
        assertEquals(NASTY_MESSAGE, nasty.get(10), "the message keeps quotes and its newline");

        List<String> failed = rows.get(3);
        assertEquals("bad.json", failed.get(0));
        assertEquals("bad.json", failed.get(1));
        assertEquals("ERROR", failed.get(2));
        assertEquals("Could not validate bad.json: broken JSON", failed.get(10));
    }

    @Test
    @DisplayName("Batch dependency lines show packages, unmet dependencies and unresolved profiles")
    void dependencyLinesForBatch() {
        List<String> lines = ValidationReportExporter.dependencyLines(batch(false));

        assertTrue(lines.contains("Active packages: example.ig 1.2.3 (FHIR 4.0.1)"), lines.toString());
        assertTrue(lines.contains("Unmet dependencies: missing.dep#3.0.0"), lines.toString());
        assertTrue(lines.contains("Unresolved profile: " + MISSING_PROFILE
                + " - Package example.ig 1.2.3 is installed but not active."), lines.toString());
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
