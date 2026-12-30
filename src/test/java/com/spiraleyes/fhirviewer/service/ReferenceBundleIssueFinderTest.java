package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.ReferenceBundleIssueFinder.Issue;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

/**
 * Pure tests for the Bundle-wide reference check: only missing and external references
 * are listed, each with the entry that holds it and a path relative to that entry.
 */
class ReferenceBundleIssueFinderTest {

    private static final String BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "transaction",
              "entry": [
                {
                  "fullUrl": "urn:uuid:11111111-1111-1111-1111-111111111111",
                  "resource": {
                    "resourceType": "Patient",
                    "id": "p1",
                    "contained": [
                      { "resourceType": "Organization", "id": "org1", "name": "Clinic" }
                    ],
                    "managingOrganization": { "reference": "#org1" },
                    "generalPractitioner": [
                      { "reference": "Practitioner/missing" },
                      { "reference": "Patient/p1" },
                      { "reference": "http://example.org/fhir/Practitioner/p9" }
                    ],
                    "link": [ { "other": { "reference": "Observation/o1" } } ]
                  }
                },
                {
                  "fullUrl": "urn:uuid:22222222-2222-2222-2222-222222222222",
                  "resource": {
                    "resourceType": "Observation",
                    "id": "o1",
                    "status": "final",
                    "code": { "text": "Weight" },
                    "subject": { "reference": "Patient/p1" },
                    "encounter": { "reference": "http://other.example.org/fhir/Encounter/e1" }
                  }
                }
              ]
            }
            """;

    private static final String NESTED_BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                {
                  "resource": {
                    "resourceType": "Bundle",
                    "type": "collection",
                    "entry": [
                      {
                        "resource": { "resourceType": "Patient", "id": "np",
                          "generalPractitioner": [ { "reference": "Practitioner/nested-missing" } ] }
                      }
                    ]
                  }
                },
                {
                  "resource": { "resourceType": "Observation", "id": "obs",
                    "status": "final", "code": { "text": "Pulse" },
                    "subject": { "reference": "Patient/np" } }
                }
              ]
            }
            """;

    private final FhirService fhirService = new FhirService();

    @Test
    void listsOnlyMissingAndExternalReferencesWithTheirEntry() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(),
                "http://example.org/fhir");
        Map<String, Issue> byKey = issues.stream()
                .collect(Collectors.toMap(issue -> issue.entryName() + " " + issue.reference().path(),
                        issue -> issue));

        assertEquals(3, issues.size(),
                "resolved and contained references are not issues: " + byKey.keySet());
        Issue missing = byKey.get("Patient/p1 Patient.generalPractitioner[0]");
        assertEquals(Status.MISSING, missing.reference().status());
        assertEquals("Practitioner/missing", missing.reference().target());

        Issue sameServerMissing = byKey.get("Patient/p1 Patient.generalPractitioner[2]");
        assertEquals(Status.MISSING, sameServerMissing.reference().status(),
                "an absolute reference on the same server base is a missing target here");
        assertEquals("p9", sameServerMissing.reference().targetId());
        assertEquals("Practitioner", sameServerMissing.reference().targetType());

        Issue external = byKey.get("Observation/o1 Observation.encounter");
        assertEquals(Status.EXTERNAL, external.reference().status());
        assertTrue(external.reference().detail().contains("other.example.org"),
                external.reference().detail());
    }

    @Test
    void nestedBundleIssuesAreListedOnceUnderTheirOwnEntry() {
        LoadedResource loaded = fhirService.openText(NESTED_BUNDLE, "nested.json");
        List<Issue> issues = fhirService.bundleReferenceIssues(loaded.getResource(), null);

        assertEquals(1, issues.size(), "the nested entry reference must not be listed twice");
        assertEquals("Patient/np", issues.get(0).entryName());
        assertEquals("Patient.generalPractitioner[0]", issues.get(0).reference().path());
        assertEquals("Practitioner/nested-missing", issues.get(0).reference().target());
    }

    @Test
    void cleanBundleAndMissingInputGiveNoIssues() {
        String clean = """
                {
                  "resourceType": "Bundle",
                  "type": "collection",
                  "entry": [
                    { "resource": { "resourceType": "Patient", "id": "p1" } },
                    { "resource": { "resourceType": "Observation", "id": "o1",
                      "status": "final", "code": { "text": "Weight" },
                      "subject": { "reference": "Patient/p1" } } }
                  ]
                }
                """;
        LoadedResource loaded = fhirService.openText(clean, "clean.json");
        assertTrue(fhirService.bundleReferenceIssues(loaded.getResource(), null).isEmpty());
        assertTrue(fhirService.bundleReferenceIssues(null, null).isEmpty());
    }
}
