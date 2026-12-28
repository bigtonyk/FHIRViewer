package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationIssue.Severity;
import com.spiraleyes.fhirviewer.model.ValidationLevel;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.service.ValidationGrouping.IssueGroup;

/** Grouping of validation issues by severity, profile, resource and location. */
class ValidationGroupingTest {

    private static final ValidationProfile PROFILE_A = new ValidationProfile(
            "http://example.org/StructureDefinition/profile-a", "Profile A", "ig.a", "1.0.0");
    private static final ValidationProfile PROFILE_B = new ValidationProfile(
            "http://example.org/StructureDefinition/profile-b", "Profile B", "ig.b", "2.0.0");

    /**
     * Mixed report:
     * 0 base FATAL, 1 base ERROR, 2 profile A WARNING, 3 profile A ERROR with no
     * location, 4 profile B WARNING, 5 missing-profile resolution failure
     * (unattributed), 6 base INFORMATION, 7 IG-level issue with no profile
     * (unattributed), 8 base terminology resolution failure.
     */
    private static ValidationReport mixedReport() {
        List<ValidationIssue> issues = List.of(
                new ValidationIssue(Severity.FATAL, "base fatal", "Patient.name", 1, 1),
                new ValidationIssue(Severity.ERROR, "base error", "Patient.identifier", 2, null),
                new ValidationIssue(Severity.WARNING, "profile A warning", "Patient.name.given",
                        3, 4).withLevel(ValidationLevel.IG_PROFILE, PROFILE_A),
                new ValidationIssue(Severity.ERROR, "profile A error", "", null, null)
                        .withLevel(ValidationLevel.IG_PROFILE, PROFILE_A),
                new ValidationIssue(Severity.WARNING, "profile B warning", "Patient.telecom", null, null)
                        .withLevel(ValidationLevel.IG_PROFILE, PROFILE_B),
                ValidationIssue.profileResolutionFailure(Severity.WARNING,
                        "Profile 'http://example.org/missing' could not be found.", "meta.profile",
                        null, null),
                new ValidationIssue(Severity.INFORMATION, "base note", "Patient.name", null, null),
                new ValidationIssue(Severity.INFORMATION, "IG note without profile", "Patient.birthDate",
                        null, null).withLevel(ValidationLevel.IG_PROFILE, null),
                ValidationIssue.terminologyResolutionFailure(Severity.WARNING,
                        "ValueSet could not be found.", "Patient.code", null, null));
        return new ValidationReport("Patient/p1", issues, List.of(PROFILE_A, PROFILE_B));
    }

    private static void assertCountsAddUp(ValidationReport report, List<IssueGroup> groups) {
        int total = groups.stream().mapToInt(IssueGroup::total).sum();
        assertEquals(report.getIssues().size(), total,
                "group totals must add up to the issue total");
        for (IssueGroup group : groups) {
            int perSeverity = 0;
            for (Severity severity : Severity.values()) {
                perSeverity += group.count(severity);
            }
            assertEquals(group.total(), perSeverity, "severity counts must add up for " + group.key());
        }
        List<Integer> allIndexes = groups.stream()
                .flatMap(group -> group.issueIndexes().stream())
                .sorted()
                .collect(Collectors.toList());
        List<Integer> expected = java.util.stream.IntStream.range(0, report.getIssues().size())
                .boxed().collect(Collectors.toList());
        assertEquals(expected, allIndexes, "each issue must appear in exactly one group");
    }

    @Test
    void bySeverityUsesFixedOrderAndCounts() {
        ValidationReport report = mixedReport();
        List<IssueGroup> groups = ValidationGrouping.bySeverity(report);

        assertEquals(List.of(Severity.FATAL, Severity.ERROR, Severity.WARNING, Severity.INFORMATION),
                groups.stream().map(group -> Severity.valueOf(group.key())).collect(Collectors.toList()));
        assertEquals(List.of(0), groups.get(0).issueIndexes());
        assertEquals(List.of(1, 3), groups.get(1).issueIndexes());
        assertEquals(List.of(2, 4, 5, 8), groups.get(2).issueIndexes());
        assertEquals(List.of(6, 7), groups.get(3).issueIndexes());
        assertEquals(2, groups.get(1).count(Severity.ERROR));
        assertEquals(0, groups.get(1).count(Severity.FATAL));
        assertFalse(groups.get(0).severityCounts().isEmpty());
        assertCountsAddUp(report, groups);
    }

    @Test
    void byProfileHasValidatedProfilesBaseNeedsPackagesAndUnattributedInOrder() {
        ValidationReport report = mixedReport();
        List<IssueGroup> groups = ValidationGrouping.byProfile(report);

        assertEquals(List.of(PROFILE_A.canonical(), PROFILE_B.canonical(),
                        ValidationGrouping.BASE_R4_KEY, ValidationGrouping.NEEDS_PACKAGES_KEY,
                        ValidationGrouping.UNATTRIBUTED_KEY),
                groups.stream().map(IssueGroup::key).collect(Collectors.toList()));
        assertEquals("Profile A 1.0.0", groups.get(0).label(),
                "the profile label must carry the package version");
        assertEquals("Profile B 2.0.0", groups.get(1).label());
        assertEquals(ValidationGrouping.BASE_R4_LABEL, groups.get(2).label());
        assertEquals(ValidationGrouping.NEEDS_PACKAGES_LABEL, groups.get(3).label());
        assertEquals(ValidationGrouping.UNATTRIBUTED_LABEL, groups.get(4).label());

        assertEquals(List.of(2, 3), groups.get(0).issueIndexes());
        assertEquals(List.of(4), groups.get(1).issueIndexes());
        assertEquals(List.of(0, 1, 6), groups.get(2).issueIndexes());
        assertEquals(List.of(5, 8), groups.get(3).issueIndexes(),
                "missing-profile and missing-terminology failures belong to 'needs packages'");
        assertEquals(List.of(7), groups.get(4).issueIndexes(),
                "an IG issue without a profile and without a resolution flag stays unattributed");

        assertEquals(1, groups.get(0).count(Severity.ERROR));
        assertEquals(1, groups.get(0).count(Severity.WARNING));
        assertEquals(2, groups.get(3).count(Severity.WARNING));
        assertEquals(1, groups.get(4).count(Severity.INFORMATION));
        assertTrue(groups.get(3).total() == 2);
        assertCountsAddUp(report, groups);
    }

    @Test
    void byProfileKeepsValidatedProfileEvenWithNoIssues() {
        ValidationProfile unused = new ValidationProfile(
                "http://example.org/StructureDefinition/unused", "Unused", "ig.u", "3.0.0");
        ValidationReport report = new ValidationReport("Patient/p1",
                List.of(new ValidationIssue(Severity.ERROR, "base error", "Patient.name", null, null)),
                List.of(PROFILE_A, unused));

        List<IssueGroup> groups = ValidationGrouping.byProfile(report);

        assertEquals(3, groups.size());
        assertEquals(PROFILE_A.canonical(), groups.get(0).key());
        assertEquals(0, groups.get(0).total());
        assertEquals(unused.canonical(), groups.get(1).key());
        assertEquals("Unused 3.0.0", groups.get(1).label());
        assertEquals(0, groups.get(1).total());
        assertEquals(ValidationGrouping.BASE_R4_KEY, groups.get(2).key());
        assertEquals(List.of(0), groups.get(2).issueIndexes());
        assertCountsAddUp(report, groups);
    }

    @Test
    void byResourceMakesOneGroupForTheReport() {
        ValidationReport report = mixedReport();
        List<IssueGroup> groups = ValidationGrouping.byResource(report);

        assertEquals(1, groups.size());
        assertEquals("Patient/p1", groups.get(0).key());
        assertEquals("Patient/p1", groups.get(0).label());
        assertEquals(report.getIssues().size(), groups.get(0).total());
        assertEquals(1, groups.get(0).count(Severity.FATAL));
        assertEquals(2, groups.get(0).count(Severity.ERROR));
        assertEquals(4, groups.get(0).count(Severity.WARNING));
        assertEquals(2, groups.get(0).count(Severity.INFORMATION));
        assertCountsAddUp(report, groups);

        List<IssueGroup> unnamed = ValidationGrouping.byResource(ValidationReport.successful(""));
        assertEquals(1, unnamed.size());
        assertEquals(ValidationGrouping.NO_RESOURCE_LABEL, unnamed.get(0).label());
        assertEquals(0, unnamed.get(0).total());
    }

    @Test
    void byLocationUsesTopLevelPathAndNoLocationGroup() {
        ValidationReport report = mixedReport();
        List<IssueGroup> groups = ValidationGrouping.byLocation(report);

        assertEquals(List.of("Patient.name", "Patient.identifier", "", "Patient.telecom",
                        "meta.profile", "Patient.birthDate", "Patient.code"),
                groups.stream().map(IssueGroup::key).collect(Collectors.toList()));

        IssueGroup nameGroup = findGroup(groups, "Patient.name");
        assertEquals(List.of(0, 2, 6), nameGroup.issueIndexes(),
                "paths under Patient.name share one group");
        assertEquals(List.of(1), findGroup(groups, "Patient.identifier").issueIndexes());
        assertEquals(List.of(3), findGroup(groups, "").issueIndexes(),
                "an empty location gets its own group");
        assertEquals(ValidationGrouping.NO_LOCATION_LABEL, findGroup(groups, "").label());
        assertCountsAddUp(report, groups);
    }

    @Test
    void emptyReportHasNoSeverityProfileOrLocationGroups() {
        ValidationReport report = ValidationReport.successful("Patient/p1");

        assertTrue(ValidationGrouping.bySeverity(report).isEmpty());
        assertTrue(ValidationGrouping.byProfile(report).isEmpty());
        assertTrue(ValidationGrouping.byLocation(report).isEmpty());
        assertEquals(1, ValidationGrouping.byResource(report).size());
    }

    private static IssueGroup findGroup(List<IssueGroup> groups, String key) {
        return groups.stream()
                .filter(group -> group.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No group with key '" + key + "'"));
    }
}
