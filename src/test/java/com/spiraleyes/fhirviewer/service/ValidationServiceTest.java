package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;

/** Tests FHIR validation, including the reporting of required elements. */
class ValidationServiceTest {

    private static FhirService service;

    @BeforeAll
    static void createService() {
        service = new FhirService();
    }

    private static String describe(ValidationReport report) {
        return report.getSummary() + "\n" + report.getIssues().stream()
                .map(ValidationIssue::getDisplayText)
                .collect(Collectors.joining("\n"));
    }

    @Test
    @DisplayName("A valid Patient validates without errors")
    void validPatientHasNoErrors() {
        ValidationReport report = service.validate(service.openSample("/fhir/patient.json").getResource());

        assertTrue(report.isValid(), describe(report));
    }

    @Test
    @DisplayName("A missing required element is reported as an error")
    void missingRequiredElementsAreReported() {
        ValidationReport report = service.validate(
                service.openSample("/fhir/observation-missing-required.json").getResource());

        assertFalse(report.isValid(), describe(report));
        long problems = report.count(ValidationIssue.Severity.ERROR)
                + report.count(ValidationIssue.Severity.FATAL);
        assertTrue(problems > 0, describe(report));
        assertTrue(report.hasIssues());
    }

    @Test
    @DisplayName("Validation returns a report for any resource and never throws")
    void neverThrows() {
        List<ValidationReport> reports = List.of(
                service.validate(service.openSample("/fhir/bundle.json").getResource()),
                service.validate(service.openSample("/fhir/patient-contained.json").getResource()),
                service.validate(service.openSample("/fhir/observation.json").getResource()));

        for (ValidationReport report : reports) {
            assertNotNull(report);
            assertNotNull(report.getIssues());
        }
    }

    @Test
    @DisplayName("Validating nothing produces a harmless empty report")
    void handlesNullResource() {
        ValidationReport report = service.validate(null);

        assertNotNull(report);
        assertTrue(report.isValid());
        assertFalse(report.hasIssues());
        assertFalse(report.getContext().hasRun(),
                "nothing was validated, so there is no run to describe");
        assertEquals("", report.getContextSummary());
    }

    @Test
    @DisplayName("An automatic run records the profile package, packages and mode")
    void automaticRunRecordsRunContext(@TempDir Path dir) throws IOException {
        FhirService local = loadContextFixture(dir);
        String patient = "{\"resourceType\": \"Patient\", \"id\": \"p1\","
                + "\"meta\": {\"profile\": [\"" + CONTEXT_PROFILE + "\"]},"
                + "\"name\": [{\"family\": \"Doe\"}]}";
        ValidationReport report = local.validate(
                FhirContextFactory.r4().newJsonParser().parseResource(patient), null, "patient.json");

        ValidationRunContext context = report.getContext();
        assertTrue(context.hasRun());
        assertNotNull(context.validatedAt());
        assertEquals("Patient", context.resourceType());
        assertEquals("p1", context.resourceId());
        assertEquals("patient.json", context.sourceLabel());
        assertEquals(ValidationRunContext.Mode.AUTOMATIC, context.mode());
        assertEquals("", context.requestedProfile());
        assertEquals("R4", context.validatorFhirVersion());
        assertEquals(List.of(new ValidationRunContext.ActivePackage("ctx.ig", "2.1.0", "4.0.1")),
                context.activePackages());
        assertEquals(List.of("missing.dep#3.0.0"), context.unmetDependencies());

        ValidationProfile profile = report.getValidatedProfiles().stream()
                .filter(item -> item.canonical().equals(CONTEXT_PROFILE))
                .findFirst().orElseThrow();
        assertEquals("ctx.ig", profile.packageId());
        assertEquals("2.1.0", profile.packageVersion());

        String summary = report.getContextSummary();
        assertTrue(summary.contains("mode: automatic meta.profile"), summary);
        assertTrue(summary.contains("patient.json"), summary);
        assertTrue(summary.contains("ctx.ig 2.1.0"), summary);
        assertTrue(summary.contains("missing.dep#3.0.0"), summary);
        assertFalse(report.getSummary().contains("Validation run"),
                "the existing one-line summary must not change");

        // The snapshot is taken at run time: later package changes do not alter it.
        local.validationService().getPackageManager().clearAllPackages();
        assertEquals(1, report.getContext().activePackages().size());
        assertEquals(List.of("missing.dep#3.0.0"), report.getContext().unmetDependencies());
    }

    @Test
    @DisplayName("An explicit profile run records the profile as requested")
    void explicitRunRecordsRequestedProfile(@TempDir Path dir) throws IOException {
        FhirService local = loadContextFixture(dir);
        String patient = "{\"resourceType\": \"Patient\", \"id\": \"p1\","
                + "\"name\": [{\"family\": \"Doe\"}]}";
        ValidationReport report = local.validate(
                FhirContextFactory.r4().newJsonParser().parseResource(patient),
                CONTEXT_PROFILE, "Unsaved");

        ValidationRunContext context = report.getContext();
        assertEquals(ValidationRunContext.Mode.EXPLICIT, context.mode());
        assertEquals(CONTEXT_PROFILE, context.requestedProfile());
        assertEquals("Unsaved", context.sourceLabel());
        assertTrue(report.getContextSummary().contains("mode: explicit"),
                report.getContextSummary());
        assertTrue(report.getContextSummary().contains("requested profile: " + CONTEXT_PROFILE),
                report.getContextSummary());
    }

    @Test
    @DisplayName("A base R4 run records base mode, no IG profiles and the active packages")
    void baseOnlyRunRecordsBaseMode(@TempDir Path dir) throws IOException {
        FhirService local = loadContextFixture(dir);
        String patient = "{\"resourceType\": \"Patient\", \"id\": \"p1\","
                + "\"meta\": {\"profile\": [\"" + CONTEXT_PROFILE + "\"]},"
                + "\"name\": [{\"family\": \"Doe\"}]}";
        ValidationReport report = local.validate(
                FhirContextFactory.r4().newJsonParser().parseResource(patient),
                ValidationService.BASE_DEFINITION_ONLY, "patient.json");

        ValidationRunContext context = report.getContext();
        assertEquals(ValidationRunContext.Mode.BASE_R4, context.mode());
        assertEquals("", context.requestedProfile());
        assertTrue(report.getValidatedProfiles().isEmpty(),
                "a base-only run must not validate against IG profiles");
        assertEquals(List.of(new ValidationRunContext.ActivePackage("ctx.ig", "2.1.0", "4.0.1")),
                context.activePackages());
        assertTrue(report.getContextSummary().contains("mode: base R4"),
                report.getContextSummary());
    }

    private static final String CONTEXT_PROFILE =
            "http://example.org/ctx/StructureDefinition/ctxpatient";

    /** Installs one IG profile package with an unmet dependency. */
    private static FhirService loadContextFixture(Path dir) throws IOException {
        String packageJson = "{\"name\": \"ctx.ig\", \"version\": \"2.1.0\","
                + "\"fhirVersions\": [\"4.0.1\"],"
                + "\"canonical\": \"http://example.org/ctx\","
                + "\"dependencies\": {\"missing.dep#3.0.0\": \"3.0.0\"},"
                + "\"description\": \"Run context fixture\"}";
        String profileJson = "{\"resourceType\": \"StructureDefinition\", \"id\": \"ctxpatient\","
                + "\"url\": \"" + CONTEXT_PROFILE + "\", \"version\": \"2.1.0\","
                + "\"name\": \"CtxPatient\", \"status\": \"active\", \"kind\": \"resource\","
                + "\"type\": \"Patient\", \"derivation\": \"constraint\","
                + "\"baseDefinition\": \"http://hl7.org/fhir/StructureDefinition/Patient\","
                + "\"differential\": {\"element\": ["
                + "{\"id\": \"Patient\", \"path\": \"Patient\"}]}}";
        TgzFixtures.writeTgz(dir.resolve("ctx.ig-2.1.0.tgz"), Map.of(
                "package/package.json", packageJson,
                "package/StructureDefinition-ctxpatient.json", profileJson));
        FhirService local = new FhirService();
        local.validationService().getPackageManager()
                .loadPackageFromFile(dir.resolve("ctx.ig-2.1.0.tgz"));
        return local;
    }
}