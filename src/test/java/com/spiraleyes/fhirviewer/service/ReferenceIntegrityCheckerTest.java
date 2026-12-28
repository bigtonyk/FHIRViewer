package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Report;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

class ReferenceIntegrityCheckerTest {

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
                    "generalPractitioner": [ { "reference": "Practitioner/missing" } ]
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
                    "performer": [ { "reference": "urn:uuid:11111111-1111-1111-1111-111111111111" } ],
                    "encounter": { "reference": "http://other.example.org/fhir/Encounter/e1" },
                    "basedOn": [ { "reference": "http://example.org/fhir/Patient/p1" } ]
                  }
                }
              ]
            }
            """;

    private final FhirService fhirService = new FhirService();

    @Test
    void reportsResolvedContainedMissingExternalAndBundleTargets() {
        Report report = check(BUNDLE, "http://example.org/fhir");
        Map<String, Entry> byPath = byPath(report);

        Entry contained = byPath.get("Bundle.entry[0].resource.managingOrganization");
        assertEquals(Status.CONTAINED, contained.status());
        assertFalse(contained.isProblem());

        Entry missing = byPath.get("Bundle.entry[0].resource.generalPractitioner[0]");
        assertEquals(Status.MISSING, missing.status());
        assertEquals("Practitioner", missing.targetType());
        assertEquals("missing", missing.targetId());
        assertTrue(missing.isProblem());
        assertTrue(missing.canCheckOnServer());

        assertEquals(Status.RESOLVED,
                byPath.get("Bundle.entry[1].resource.subject").status(),
                "a relative reference to a Bundle entry must resolve");
        assertEquals(Status.RESOLVED,
                byPath.get("Bundle.entry[1].resource.performer[0]").status(),
                "a urn:uuid reference must resolve through the entry fullUrl");
        assertEquals(Status.RESOLVED,
                byPath.get("Bundle.entry[1].resource.basedOn[0]").status(),
                "an absolute URL on the same server base must resolve against loaded data");

        Entry external = byPath.get("Bundle.entry[1].resource.encounter");
        assertEquals(Status.EXTERNAL, external.status());
        assertTrue(external.detail().contains("other.example.org"));
        assertFalse(external.canCheckOnServer());

        assertEquals(6, report.entries().size());
        assertTrue(report.hasProblems());
        assertTrue(report.summary().contains("3 in loaded data"), report.summary());
        assertTrue(report.summary().contains("1 contained"), report.summary());
        assertTrue(report.summary().contains("1 missing"), report.summary());
        assertTrue(report.summary().contains("1 another server"), report.summary());
    }

    @Test
    void missingContainedResourceAndEmptyContainedReferenceAreMissing() {
        String patient = """
                {
                  "resourceType": "Patient",
                  "id": "p1",
                  "contained": [ { "resourceType": "Organization", "id": "org1" } ],
                  "managingOrganization": { "reference": "#org1" },
                  "generalPractitioner": [
                    { "reference": "#nope" },
                    { "reference": "#" }
                  ]
                }
                """;
        Map<String, Entry> byPath = byPath(check(patient, null));
        assertEquals(Status.CONTAINED,
                byPath.get("Patient.managingOrganization").status());
        Entry missing = byPath.get("Patient.generalPractitioner[0]");
        assertEquals(Status.MISSING, missing.status());
        assertTrue(missing.detail().contains("#nope"));
        assertFalse(missing.canCheckOnServer());
        assertEquals(Status.MISSING, byPath.get("Patient.generalPractitioner[1]").status());
    }

    @Test
    void absoluteReferenceWithoutServerBaseIsExternal() {
        String patient = """
                {
                  "resourceType": "Patient",
                  "id": "p1",
                  "generalPractitioner": [
                    { "reference": "http://other.example.org/fhir/Practitioner/p3" }
                  ]
                }
                """;
        Entry entry = check(patient, null).entries().get(0);
        assertEquals(Status.EXTERNAL, entry.status());
        assertTrue(entry.isProblem());
        assertFalse(entry.canCheckOnServer());
    }

    @Test
    void versionSpecificReferenceResolvesByTypeAndId() {
        String patient = """
                {
                  "resourceType": "Patient",
                  "id": "p1",
                  "generalPractitioner": [
                    { "reference": "Patient/p1/_history/2" },
                    { "reference": "Practitioner/p9/_history/1" }
                  ]
                }
                """;
        List<Entry> entries = check(patient, null).entries();
        assertEquals(Status.RESOLVED, entries.get(0).status());
        assertEquals(Status.MISSING, entries.get(1).status());
        assertEquals("Practitioner", entries.get(1).targetType());
        assertEquals("p9", entries.get(1).targetId());
    }

    @Test
    void unknownFullUrlAndMalformedReferenceAreMissingAndNotCheckable() {
        String patient = """
                {
                  "resourceType": "Patient",
                  "id": "p1",
                  "generalPractitioner": [
                    { "reference": "urn:uuid:unknown" },
                    { "reference": "not-a-reference" }
                  ]
                }
                """;
        List<Entry> entries = check(patient, null).entries();
        for (Entry entry : entries) {
            assertEquals(Status.MISSING, entry.status());
            assertFalse(entry.canCheckOnServer(), entry.target());
        }
        assertTrue(entries.get(0).detail().contains("fullUrl"));
    }

    @Test
    void withStatusReplacesStatusAndDetail() {
        Entry missing = check("""
                { "resourceType": "Patient", "id": "p1",
                  "generalPractitioner": [ { "reference": "Practitioner/p2" } ] }
                """, null).entries().get(0);
        Entry found = missing.withStatus(Status.FOUND_ON_SERVER, "The server has it.");
        assertEquals(Status.FOUND_ON_SERVER, found.status());
        assertEquals("The server has it.", found.detail());
        assertEquals(missing.path(), found.path());
        assertFalse(found.isProblem());
        assertFalse(found.canCheckOnServer());
    }

    @Test
    void resourceWithNoReferencesReportsEmptySummary() {
        Report report = check("""
                { "resourceType": "Patient", "id": "p1", "active": true }
                """, null);
        assertTrue(report.entries().isEmpty());
        assertFalse(report.hasProblems());
        assertEquals("No references found in the open resource.", report.summary());
    }

    @Test
    void checkingADisplayedEntryListsOnlyItsReferencesAndResolvesBundleTargets() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "test.json");
        IBaseResource observation = fhirService.bundleEntries(loaded.getResource()).stream()
                .map(BundleEntryInfo::resource)
                .filter(resource -> "Observation".equals(resource.fhirType()))
                .findFirst().orElseThrow();
        Report report = fhirService.checkReferences(loaded.getResource(), observation,
                "http://example.org/fhir");
        Map<String, Entry> byPath = byPath(report);

        assertEquals(Set.of("Observation.subject", "Observation.performer[0]",
                "Observation.basedOn[0]", "Observation.encounter"), byPath.keySet(),
                "only the references of the displayed entry are listed, with entry paths");
        assertEquals(Status.RESOLVED, byPath.get("Observation.subject").status(),
                "a reference to another Bundle entry resolves in the loaded Bundle");
        assertEquals(Status.RESOLVED, byPath.get("Observation.performer[0]").status(),
                "a fullUrl reference resolves in the loaded Bundle");
        assertEquals(Status.RESOLVED, byPath.get("Observation.basedOn[0]").status(),
                "an absolute reference on the same server base resolves in the loaded Bundle");
        assertEquals(Status.EXTERNAL, byPath.get("Observation.encounter").status());
    }

    @Test
    void rejectsNullResource() {
        ReferenceIntegrityChecker checker =
                new ReferenceIntegrityChecker(
                        com.spiraleyes.fhirviewer.fhir.FhirContextFactory.r4ModelAdapter());
        assertThrows(IllegalArgumentException.class, () -> checker.check(null, null));
    }

    private Report check(String json, String serverBaseUrl) {
        LoadedResource loaded = fhirService.openText(json, "test.json");
        return fhirService.checkReferences(loaded.getResource(), serverBaseUrl);
    }

    private static Map<String, Entry> byPath(Report report) {
        return report.entries().stream()
                .collect(Collectors.toMap(Entry::path, Function.identity()));
    }
}
