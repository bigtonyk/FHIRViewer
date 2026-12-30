package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.server.rest.RestOperationOutcome;

/**
 * Tests the pure mapping from a server OperationOutcome issue path to a resource tree path.
 */
class FhirIssueLocatorTest {

    private static final List<String> PATIENT_TREE = List.of(
            "Patient",
            "Patient.active",
            "Patient.name",
            "Patient.name[0]",
            "Patient.name[0].family",
            "Patient.name[1]",
            "Patient.name[1].family");

    private static RestOperationOutcome issue(String expression, List<String> location) {
        return new RestOperationOutcome("error", "invalid", "Bad value", expression, location);
    }

    private static String locate(RestOperationOutcome issue, List<String> paths) {
        return FhirIssueLocator.locate(issue, "Patient", paths).orElse(null);
    }

    @Test
    @DisplayName("An exact issue path matches the tree path")
    void exactPathMatches() {
        assertEquals("Patient.name[0].family",
                locate(issue(null, List.of("Patient.name[0].family")), PATIENT_TREE));
    }

    @Test
    @DisplayName("A Type/id: prefix is stripped before matching")
    void idPrefixIsStripped() {
        assertEquals("Patient.name[0].family",
                locate(issue(null, List.of("Patient/123: Patient.name[0].family")), PATIENT_TREE));
    }

    @Test
    @DisplayName("A path without the resource type matches")
    void pathWithoutTypeMatches() {
        assertEquals("Patient.name[0].family",
                locate(issue(null, List.of("name[0].family")), PATIENT_TREE));
    }

    @Test
    @DisplayName("An FHIRPath without indexes matches the first indexed tree path")
    void pathWithoutIndexesMatches() {
        assertEquals("Patient.name[0].family",
                locate(issue("Patient.name.family", List.of()), PATIENT_TREE));
    }

    @Test
    @DisplayName("A missing leaf falls back to its nearest parent path")
    void nearestParentIsUsed() {
        assertEquals("Patient.name[0]",
                locate(issue(null, List.of("Patient.name[0].prefix[0]")), PATIENT_TREE));
        assertEquals("Patient.name[0].family",
                locate(issue(null, List.of("Patient.name[5].family")), PATIENT_TREE),
                "a different index matches the same element once indexes are ignored");
    }

    @Test
    @DisplayName("Several locations are tried in order until one matches")
    void multipleLocationsAreTriedInOrder() {
        RestOperationOutcome issue = issue(null,
                List.of("Patient.notThere", "Patient.active"));
        assertEquals("Patient.active", locate(issue, PATIENT_TREE));
    }

    @Test
    @DisplayName("Expression is used when location has no path or none of them match")
    void expressionIsFallback() {
        assertEquals("Patient.active",
                locate(issue("Patient.active", List.of("Patient.unknown")), PATIENT_TREE));
    }

    @Test
    @DisplayName("A path that matches nothing returns no match instead of guessing")
    void noMatchReturnsEmpty() {
        Optional<String> match = FhirIssueLocator.locate(
                issue(null, List.of("Observation.code")), "Patient", PATIENT_TREE);
        assertTrue(match.isEmpty());
    }

    @Test
    @DisplayName("Blank paths and an empty tree yield no match")
    void blankPathsAndEmptyTreeYieldEmpty() {
        assertTrue(FhirIssueLocator.locate(issue("  ", List.of(" ")), "Patient", PATIENT_TREE).isEmpty());
        assertTrue(FhirIssueLocator.locate(issue(null, List.of("Patient.active")), "Patient",
                List.of()).isEmpty());
        assertTrue(FhirIssueLocator.locate(null, "Patient", PATIENT_TREE).isEmpty());
    }
}
