package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport.Entry;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationIssue.Severity;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.ActivePackage;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;
import com.spiraleyes.fhirviewer.service.ValidationGrouping.IssueGroup;

/** Pure batch combiner and batch grouping tests: totals, summary, combined report and resource groups. */
class ValidationBatchReportTest {

    private static ValidationRunContext contextOf(String type, String id, String source) {
        return new ValidationRunContext(Instant.parse("2026-12-27T10:15:30Z"), type, id, source,
                Mode.AUTOMATIC, "", List.of(new ActivePackage("example.ig", "1.2.3", "4.0.1")),
                List.of(), "R4");
    }

    private static ValidationReport report(String name, String type, String id, String source,
            List<ValidationIssue> issues) {
        return new ValidationReport(name, issues, List.of(), contextOf(type, id, source));
    }

    private static ValidationBatchReport mixedBatch(boolean partial) {
        ValidationReport patient = report("Patient/p1", "Patient", "p1", "patient.json", List.of(
                new ValidationIssue(Severity.ERROR, "base error", "Patient.name", 1, 2),
                new ValidationIssue(Severity.INFORMATION, "base note", "Patient.name", null, null)));
        ValidationReport observation = report("Observation/o1", "Observation", "o1", "obs.json",
                List.of(new ValidationIssue(Severity.WARNING, "profile warning", "Observation.code",
                        null, null)));
        ValidationIssue failureIssue = new ValidationIssue(Severity.ERROR,
                "Could not validate bad.json: broken JSON", "", null, null);
        ValidationReport failed = report("bad.json", "", "", "bad.json", List.of(failureIssue));
        ValidationRunContext batchContext = new ValidationRunContext(
                Instant.parse("2026-12-27T10:16:00Z"), "", "", "", Mode.AUTOMATIC, "",
                List.of(new ActivePackage("example.ig", "1.2.3", "4.0.1")), List.of(), "R4");
        return new ValidationBatchReport(List.of(
                new Entry("patient.json", patient, ""),
                new Entry("obs.json", observation, ""),
                new Entry("bad.json", failed, "broken JSON")),
                partial, batchContext, List.of());
    }

    @Test
    @DisplayName("A batch counts resources per outcome and builds one combined report in batch order")
    void countsSummaryAndCombinedReport() {
        ValidationBatchReport batch = mixedBatch(false);

        assertEquals(3, batch.resourceCount());
        assertEquals(1, batch.validCount(), "the Observation only has a warning");
        assertEquals(1, batch.notValidCount(), "the Patient has an error");
        assertEquals(1, batch.failedCount());
        assertFalse(batch.isValid());
        assertEquals(4, batch.totalIssues());
        assertEquals(2, batch.count(Severity.ERROR));
        assertEquals(1, batch.count(Severity.WARNING));
        assertEquals(1, batch.count(Severity.INFORMATION));
        assertEquals("3 resources: 1 valid, 1 not valid, 1 failed", batch.getSummary());
        assertFalse(batch.partial());

        ValidationReport combined = batch.combinedReport();
        assertEquals(4, combined.getIssues().size());
        assertEquals("base error", combined.getIssues().get(0).message());
        assertEquals("base note", combined.getIssues().get(1).message());
        assertEquals("profile warning", combined.getIssues().get(2).message());
        assertEquals("Could not validate bad.json: broken JSON",
                combined.getIssues().get(3).message());
        assertEquals(0, batch.issueOffset(0));
        assertEquals(2, batch.issueOffset(1));
        assertEquals(3, batch.issueOffset(2));
    }

    @Test
    @DisplayName("Batch resource groups list every resource and index into the combined report")
    void byResourceGroupsMatchCombinedReport() {
        ValidationBatchReport batch = mixedBatch(false);
        ValidationReport combined = batch.combinedReport();
        List<IssueGroup> groups = ValidationGrouping.byResource(batch);

        assertEquals(3, groups.size());
        assertEquals("Patient/p1", groups.get(0).label());
        assertEquals("Observation/o1", groups.get(1).label());
        assertEquals("bad.json", groups.get(2).label());
        assertEquals("resource-0", groups.get(0).key());
        assertEquals("resource-1", groups.get(1).key());
        assertEquals("resource-2", groups.get(2).key());
        assertEquals(List.of(0, 1), groups.get(0).issueIndexes());
        assertEquals(List.of(2), groups.get(1).issueIndexes());
        assertEquals(List.of(3), groups.get(2).issueIndexes());
        assertEquals(1, groups.get(0).count(Severity.ERROR));
        assertEquals(1, groups.get(0).count(Severity.INFORMATION));
        assertEquals(1, groups.get(1).count(Severity.WARNING));
        assertEquals(1, groups.get(2).count(Severity.ERROR));

        List<Integer> all = groups.stream().flatMap(group -> group.issueIndexes().stream())
                .sorted().collect(Collectors.toList());
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < combined.getIssues().size(); i++) {
            expected.add(i);
        }
        assertEquals(expected, all, "each combined issue must appear in exactly one resource group");

        assertEquals(4, groups.stream().mapToInt(IssueGroup::total).sum());
    }

    @Test
    @DisplayName("A valid resource with no issues still gets a resource group, and partial shows in the summary")
    void emptyEntryKeepsGroupAndPartialInSummary() {
        ValidationReport valid = report("Patient/p2", "Patient", "p2", "patient.json", List.of());
        ValidationBatchReport batch = new ValidationBatchReport(
                List.of(new Entry("patient.json", valid, "")), true,
                contextOf("", "", ""), List.of("Only the first 1 resources were validated."));

        List<IssueGroup> groups = ValidationGrouping.byResource(batch);
        assertEquals(1, groups.size());
        assertEquals("Patient/p2", groups.get(0).label());
        assertEquals(0, groups.get(0).total());
        assertTrue(batch.isValid());
        assertEquals("1 resource: 1 valid (partial)", batch.getSummary());
        assertEquals(1, batch.notices().size());
    }
}
