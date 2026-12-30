package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;

/**
 * Phase 4 dependency diagnostics: a missing profile and a profile from an
 * installed but inactive package are reported with a plain hint, the active
 * packages and unmet dependencies, and the same data reaches the exports.
 */
class ValidationDependenciesTest {

    private static final String CTX_PROFILE =
            "http://example.org/ctx/StructureDefinition/ctxpatient";
    private static final String MISSING_PROFILE =
            "http://example.org/missing/StructureDefinition/missingpatient";
    private static final String INACTIVE_PROFILE =
            "http://example.org/inactive/StructureDefinition/inactivepatient";

    @Test
    @DisplayName("A missing profile says the package is not installed and lists the active packages")
    void missingProfileHintNamesMissingPackageAndActivePackages(@TempDir Path dir) throws IOException {
        FhirService local = loadFixture(dir);
        ValidationReport report = local.validate(parse(patient(MISSING_PROFILE)), null, "patient.json");

        ValidationRunContext context = report.getContext();
        assertEquals(List.of(new ValidationRunContext.ActivePackage("ctx.ig", "2.1.0", "4.0.1")),
                context.activePackages());
        assertEquals(List.of("missing.dep#3.0.0"), context.unmetDependencies());

        assertEquals(1, context.unresolvedProfiles().size());
        ValidationRunContext.UnresolvedProfile unresolved = context.unresolvedProfiles().get(0);
        assertEquals(MISSING_PROFILE, unresolved.canonical());
        assertFalse(unresolved.installed(), "no installed package provides the profile");
        assertEquals("", unresolved.packageLabel());
        assertEquals("The package that provides this profile is not installed.", unresolved.hint());

        ValidationIssue failure = report.getIssues().stream()
                .filter(ValidationIssue::isProfileResolutionFailure)
                .filter(issue -> issue.severity() == ValidationIssue.Severity.ERROR)
                .findFirst().orElseThrow();
        assertTrue(failure.message().contains("Profile not available: '" + MISSING_PROFILE + "'"),
                failure.message());
        assertTrue(failure.message().contains("package is not installed"), failure.message());
        assertTrue(failure.message().contains("Active packages: ctx.ig 2.1.0"), failure.message());

        List<String> lines = ValidationReportExporter.dependencyLines(report);
        assertTrue(lines.contains("Active packages: ctx.ig 2.1.0 (FHIR 4.0.1)"), lines.toString());
        assertTrue(lines.contains("Unmet dependencies: missing.dep#3.0.0"), lines.toString());
        assertTrue(lines.contains("Unresolved profile: " + MISSING_PROFILE
                + " - The package that provides this profile is not installed."), lines.toString());

        String html = ValidationReportExporter.toHtml(report);
        assertTrue(html.contains("<h2>Unresolved profiles</h2>"), html);
        assertTrue(html.contains(MISSING_PROFILE), html);
        assertTrue(html.contains("The package that provides this profile is not installed."), html);
        assertTrue(html.contains("ctx.ig"), "the active package must be listed in the export");
        assertTrue(html.contains("missing.dep#3.0.0"), html);
    }

    @Test
    @DisplayName("A profile from an installed but inactive package says so in the message and hint")
    void inactivePackageProfileHasInactiveHint(@TempDir Path dir) throws IOException {
        FhirService local = loadInactiveFixture(dir);
        IgPackageManager manager = local.validationService().getPackageManager();
        assertTrue(manager.setActive("inactive.ig", false), "the package starts active");
        assertTrue(manager.getActivePackages().isEmpty(), "no package is active now");

        ValidationReport report = local.validate(parse(patient(INACTIVE_PROFILE)), null, "patient.json");

        ValidationRunContext context = report.getContext();
        assertTrue(context.activePackages().isEmpty(), "no package was active during the run");
        assertEquals(1, context.unresolvedProfiles().size());
        ValidationRunContext.UnresolvedProfile unresolved = context.unresolvedProfiles().get(0);
        assertEquals(INACTIVE_PROFILE, unresolved.canonical());
        assertTrue(unresolved.installed(), "the package is installed");
        assertFalse(unresolved.active(), "the package is not active");
        assertEquals("inactive.ig", unresolved.packageId());
        assertEquals("1.0.0", unresolved.packageVersion());
        assertEquals("Package inactive.ig 1.0.0 is installed but not active.", unresolved.hint());

        ValidationIssue failure = report.getIssues().stream()
                .filter(ValidationIssue::isProfileResolutionFailure)
                .filter(issue -> issue.severity() == ValidationIssue.Severity.ERROR)
                .findFirst().orElseThrow();
        assertTrue(failure.message().contains(INACTIVE_PROFILE), failure.message());
        assertTrue(failure.message().contains("installed but not active"), failure.message());
        assertTrue(failure.message().contains("No IG packages are active."), failure.message());

        String html = ValidationReportExporter.toHtml(report);
        assertTrue(html.contains("<h2>Unresolved profiles</h2>"), html);
        assertTrue(html.contains(INACTIVE_PROFILE), html);
        assertTrue(html.contains("Package inactive.ig 1.0.0 is installed but not active."), html);
        assertTrue(html.contains("<p>No IG packages were active.</p>"), html);
    }

    @Test
    @DisplayName("JSON export carries the unresolved profiles and their hints")
    void jsonContainsUnresolvedProfiles(@TempDir Path dir) throws IOException {
        FhirService local = loadInactiveFixture(dir);
        local.validationService().getPackageManager().setActive("inactive.ig", false);
        ValidationReport report = local.validate(parse(patient(INACTIVE_PROFILE)), null, "patient.json");

        JsonNode root = new ObjectMapper().readTree(ValidationReportExporter.toJson(report));
        JsonNode unresolved = root.get("runContext").get("unresolvedProfiles").get(0);
        assertEquals(INACTIVE_PROFILE, unresolved.get("canonical").asText());
        assertEquals("inactive.ig", unresolved.get("packageId").asText());
        assertEquals("1.0.0", unresolved.get("packageVersion").asText());
        assertTrue(unresolved.get("installed").asBoolean());
        assertFalse(unresolved.get("active").asBoolean());
        assertEquals("Package inactive.ig 1.0.0 is installed but not active.",
                unresolved.get("hint").asText());
    }

    private static org.hl7.fhir.instance.model.api.IBaseResource parse(String json) {
        return FhirContextFactory.r4().newJsonParser().parseResource(json);
    }

    private static String patient(String profileUrl) {
        return "{\"resourceType\": \"Patient\", \"id\": \"p1\","
                + "\"meta\": {\"profile\": [\"" + profileUrl + "\"]},"
                + "\"name\": [{\"family\": \"Doe\"}]}";
    }

    private static String profileJson(String id, String canonical, String name) {
        return "{\"resourceType\": \"StructureDefinition\", \"id\": \"" + id + "\","
                + "\"url\": \"" + canonical + "\", \"version\": \"1.0.0\","
                + "\"name\": \"" + name + "\", \"title\": \"" + name + " Title\","
                + "\"status\": \"active\", \"kind\": \"resource\","
                + "\"type\": \"Patient\", \"derivation\": \"constraint\","
                + "\"baseDefinition\": \"http://hl7.org/fhir/StructureDefinition/Patient\","
                + "\"differential\": {\"element\": ["
                + "{\"id\": \"Patient\", \"path\": \"Patient\"}]}}";
    }

    /** Installs one active IG profile package with an unmet dependency. */
    private static FhirService loadFixture(Path dir) throws IOException {
        String packageJson = "{\"name\": \"ctx.ig\", \"version\": \"2.1.0\","
                + "\"fhirVersions\": [\"4.0.1\"],"
                + "\"canonical\": \"http://example.org/ctx\","
                + "\"dependencies\": {\"missing.dep#3.0.0\": \"3.0.0\"},"
                + "\"description\": \"Run context fixture\"}";
        TgzFixtures.writeTgz(dir.resolve("ctx.ig-2.1.0.tgz"), Map.of(
                "package/package.json", packageJson,
                "package/StructureDefinition-ctxpatient.json",
                profileJson("ctxpatient", CTX_PROFILE, "CtxPatient")));
        FhirService local = new FhirService();
        local.validationService().getPackageManager()
                .loadPackageFromFile(dir.resolve("ctx.ig-2.1.0.tgz"));
        return local;
    }

    /** Installs one IG profile package that the test then deactivates. */
    private static FhirService loadInactiveFixture(Path dir) throws IOException {
        String packageJson = "{\"name\": \"inactive.ig\", \"version\": \"1.0.0\","
                + "\"fhirVersions\": [\"4.0.1\"],"
                + "\"canonical\": \"http://example.org/inactive\","
                + "\"description\": \"Inactive package fixture\"}";
        TgzFixtures.writeTgz(dir.resolve("inactive.ig-1.0.0.tgz"), Map.of(
                "package/package.json", packageJson,
                "package/StructureDefinition-inactivepatient.json",
                profileJson("inactivepatient", INACTIVE_PROFILE, "InactivePatient")));
        FhirService local = new FhirService();
        local.validationService().getPackageManager()
                .loadPackageFromFile(dir.resolve("inactive.ig-1.0.0.tgz"));
        return local;
    }
}
