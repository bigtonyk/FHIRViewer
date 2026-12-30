package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.service.ValidationBatchService.Input;

/** Batch validation: per-resource reports, failures, cancellation, limits, Bundles and profile modes. */
class ValidationBatchServiceTest {

    private static final String VALID_PATIENT =
            "{\"resourceType\": \"Patient\", \"id\": \"%s\", \"name\": [{\"family\": \"Doe\"}]}";
    private static final String INVALID_OBSERVATION =
            "{\"resourceType\": \"Observation\", \"id\": \"obs1\"}";

    private static Path write(Path dir, String name, String text) throws Exception {
        Path path = dir.resolve(name);
        Files.writeString(path, text);
        return path;
    }

    @Test
    @DisplayName("A batch of files validates every resource and records a parse failure without stopping")
    void batchOfFilesRecordsFailureAndContinues(@TempDir Path dir) throws Exception {
        Path ok1 = write(dir, "p1.json", VALID_PATIENT.formatted("p1"));
        Path ok2 = write(dir, "p2.json", VALID_PATIENT.formatted("p2"));
        Path broken = write(dir, "broken.json", "{ not valid json");
        ValidationBatchService service = new ValidationBatchService(new FhirService());
        List<String> progress = new ArrayList<>();

        ValidationBatchReport batch = service.run(List.of(
                Input.file(ok1),
                Input.file(ok2),
                Input.file(broken),
                Input.resource(FhirContextFactory.r4().newJsonParser()
                        .parseResource(INVALID_OBSERVATION), "obs-invalid.json")),
                null, (completed, total, label) -> progress.add(label), null);

        assertEquals(4, batch.resourceCount());
        assertFalse(batch.partial());
        assertEquals("p1.json", batch.entries().get(0).sourceLabel());
        assertFalse(batch.entries().get(0).failed());
        assertTrue(batch.entries().get(0).isValid(), "a simple Patient is valid");
        assertTrue(batch.entries().get(1).isValid());
        assertTrue(batch.entries().get(2).failed(), "the broken JSON file is a failed entry");
        assertEquals("broken.json", batch.entries().get(2).sourceLabel());
        assertFalse(batch.entries().get(2).failure().isBlank());
        ValidationIssue failureIssue = batch.entries().get(2).report().getIssues().get(0);
        assertEquals(ValidationIssue.Severity.ERROR, failureIssue.severity());
        assertTrue(failureIssue.message().contains("Could not validate broken.json"),
                failureIssue.message());
        assertFalse(batch.entries().get(3).failed(), "the invalid Observation was validated");
        assertFalse(batch.entries().get(3).isValid(), "the Observation is missing required elements");
        assertTrue(batch.entries().get(3).report().hasIssues());

        assertEquals(1, batch.failedCount());
        assertEquals(2, batch.validCount());
        assertEquals(1, batch.notValidCount());
        assertEquals(batch.totalIssues(), batch.combinedReport().getIssues().size());
        assertEquals(4, progress.size(), "progress is reported once per resource");
        assertEquals("p1.json", progress.get(0));
        assertNotNull(batch.context().validatedAt());
        assertEquals(ValidationRunContext.Mode.AUTOMATIC, batch.context().mode());
        assertEquals(List.of("p1.json", "p2.json", "broken.json", "obs-invalid.json"),
                batch.entries().stream().map(e -> e.sourceLabel()).toList());
        assertEquals(4, com.spiraleyes.fhirviewer.service.ValidationGrouping
                .byResource(batch).size(), "one resource group per entry");
    }

    @Test
    @DisplayName("Cancelling keeps the finished reports and marks the batch as partial")
    void cancelledBatchKeepsFinishedReportsAndIsPartial(@TempDir Path dir) throws Exception {
        Path first = write(dir, "first.json", VALID_PATIENT.formatted("first"));
        Path second = write(dir, "second.json", VALID_PATIENT.formatted("second"));
        ValidationBatchService service = new ValidationBatchService(new FhirService());
        AtomicInteger started = new AtomicInteger();

        ValidationBatchReport batch = service.run(
                List.of(Input.file(first), Input.file(second)), null,
                (completed, total, label) -> started.incrementAndGet(),
                () -> started.get() >= 1);

        assertTrue(batch.partial(), "the cancelled batch must be marked partial");
        assertEquals(1, batch.resourceCount(), "only the finished resource is kept");
        assertEquals("first.json", batch.entries().get(0).sourceLabel());
        assertTrue(batch.entries().get(0).isValid());
        assertTrue(batch.getSummary().contains("(partial)"), batch.getSummary());
    }

    @Test
    @DisplayName("The batch caps the resource count and rejects files over the size limit with a clear message")
    void countAndFileSizeLimits(@TempDir Path dir) throws Exception {
        Path big = write(dir, "big.json", "x".repeat(200));
        Path ok = write(dir, "ok.json", VALID_PATIENT.formatted("p1"));
        ValidationBatchService limited = new ValidationBatchService(new FhirService(), 2, 100);

        ValidationBatchReport batch = limited.run(List.of(
                Input.file(big),
                Input.file(ok),
                Input.resource(FhirContextFactory.r4().newJsonParser()
                        .parseResource(VALID_PATIENT.formatted("p2")), "p2.json")),
                null, null, null);

        assertEquals(2, batch.resourceCount(), "only the first two inputs were validated");
        assertTrue(batch.entries().get(0).failed());
        assertEquals("The file is larger than the batch limit.", batch.entries().get(0).failure());
        assertTrue(batch.entries().get(0).report().getIssues().get(0).message()
                .contains("larger than the batch limit"));
        assertTrue(batch.entries().get(1).isValid());
        assertTrue(batch.notices().stream()
                        .anyMatch(note -> note.contains("Only the first 2 of 3 resources")),
                batch.notices().toString());
    }

    @Test
    @DisplayName("Bundle inputs expand to one input per entry, including nested entries")
    void bundleInputsExpandEntries() {
        String bundleJson = "{\"resourceType\": \"Bundle\", \"id\": \"b1\", \"type\": \"collection\","
                + "\"entry\": ["
                + "{\"resource\": {\"resourceType\": \"Patient\", \"id\": \"p1\"}},"
                + "{\"resource\": {\"resourceType\": \"Patient\", \"id\": \"p2\"}}]}";
        org.hl7.fhir.instance.model.api.IBaseResource bundle =
                FhirContextFactory.r4().newJsonParser().parseResource(bundleJson);
        ValidationBatchService service = new ValidationBatchService(new FhirService());

        List<Input> inputs = service.bundleInputs(bundle, "bundle.json");
        assertEquals(2, inputs.size());
        assertTrue(inputs.get(0).sourceLabel().contains("[0] Patient/p1"),
                inputs.get(0).sourceLabel());
        assertTrue(inputs.get(1).sourceLabel().contains("[1] Patient/p2"),
                inputs.get(1).sourceLabel());

        // Running a Bundle input directly expands it too, instead of validating the Bundle.
        ValidationBatchReport batch = service.run(List.of(Input.resource(bundle, "bundle.json")),
                null, null, null);
        assertEquals(2, batch.resourceCount());
        assertTrue(batch.entries().get(0).sourceLabel().contains("bundle.json [0] Patient/p1"),
                batch.entries().get(0).sourceLabel());
        assertEquals("Patient/p1", batch.entries().get(0).resourceName());
        assertTrue(batch.entries().get(0).isValid());
        assertTrue(batch.isValid());
    }

    @Test
    @DisplayName("The chosen profile mode is recorded per resource and for the batch")
    void profileModesAreRecorded(@TempDir Path dir) throws Exception {
        Path ok = write(dir, "p1.json", VALID_PATIENT.formatted("p1"));
        ValidationBatchService service = new ValidationBatchService(new FhirService());

        ValidationBatchReport base = service.run(List.of(Input.file(ok)),
                ValidationService.BASE_DEFINITION_ONLY, null, null);
        assertEquals(ValidationRunContext.Mode.BASE_R4, base.context().mode());
        assertEquals("", base.context().requestedProfile());
        assertEquals(ValidationRunContext.Mode.BASE_R4,
                base.entries().get(0).report().getContext().mode());

        String canonical = "http://example.org/ig/StructureDefinition/profile-a|1.0.0";
        ValidationBatchReport explicit = service.run(List.of(Input.file(ok)), canonical, null, null);
        assertEquals(ValidationRunContext.Mode.EXPLICIT, explicit.context().mode());
        assertEquals("http://example.org/ig/StructureDefinition/profile-a",
                explicit.context().requestedProfile(), "the version suffix is stripped");
        ValidationRunContext entryContext = explicit.entries().get(0).report().getContext();
        assertEquals(ValidationRunContext.Mode.EXPLICIT, entryContext.mode());
        assertEquals("http://example.org/ig/StructureDefinition/profile-a",
                entryContext.requestedProfile());
        ValidationReport report = explicit.entries().get(0).report();
        assertTrue(report.getIssues().stream().anyMatch(ValidationIssue::isProfileResolutionFailure),
                "the missing profile is recorded as a resolution failure");
        assertFalse(explicit.entries().get(0).failed(),
                "a missing profile is a report issue, not a load failure");
    }
}
