package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;

/**
 * Pure tests for inbound references: which loaded resources point to a resource, by type
 * and id or by fullUrl.
 */
class ReferenceInboundFinderTest {

    private static final String BUNDLE = """
            {
              "resourceType": "Bundle",
              "type": "collection",
              "entry": [
                { "fullUrl": "urn:uuid:obs-1",
                  "resource": { "resourceType": "Observation", "id": "o1",
                    "status": "final", "code": { "text": "Weight" },
                    "subject": { "reference": "Patient/p1" } } },
                { "fullUrl": "urn:uuid:pat-1",
                  "resource": { "resourceType": "Patient", "id": "p1",
                    "generalPractitioner": [ { "reference": "Practitioner/found" } ] } },
                { "fullUrl": "urn:uuid:rep-1",
                  "resource": { "resourceType": "DiagnosticReport", "id": "d1",
                    "status": "final", "code": { "text": "Report" },
                    "result": [ { "reference": "Observation/o1" } ] } },
                { "fullUrl": "urn:uuid:obs-2",
                  "resource": { "resourceType": "Observation", "id": "o2",
                    "status": "final", "code": { "text": "Pulse" },
                    "hasMember": [ { "reference": "urn:uuid:obs-1" } ] } },
                { "fullUrl": "urn:uuid:enc-1",
                  "resource": { "resourceType": "Encounter", "id": "enc1",
                    "status": "finished", "class": { "code": "AMB" },
                    "subject": { "reference": "Patient/p1" } } }
              ]
            }
            """;

    private final FhirService fhirService = new FhirService();

    @Test
    @DisplayName("Other Bundle entries that point to a resource are listed by type and id and by fullUrl")
    void inboundReferencesInBundleAreFound() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        var observation = fhirService.findBundleEntry(loaded.getResource(), "Observation", "o1", null)
                .resource();

        List<Inbound> inbound = fhirService.inboundReferences(loaded.getResource(), observation,
                null);

        Set<String> sources = inbound.stream().map(Inbound::sourceName).collect(Collectors.toSet());
        assertEquals(Set.of("DiagnosticReport/d1", "Observation/o2"), sources);
        Inbound report = inbound.stream()
                .filter(item -> "DiagnosticReport/d1".equals(item.sourceName()))
                .findFirst()
                .orElseThrow();
        assertEquals("DiagnosticReport.result[0]", report.path());
        assertEquals("Observation/o1", report.target());
        assertNotNull(report.sourceEntry(), "the entry that holds the reference is kept for opening");
        assertEquals("DiagnosticReport/d1", report.sourceEntry().displayName());
        Inbound member = inbound.stream()
                .filter(item -> "Observation/o2".equals(item.sourceName()))
                .findFirst()
                .orElseThrow();
        assertEquals("urn:uuid:obs-1", member.target(),
                "a urn reference to the target fullUrl is found too");
    }

    @Test
    @DisplayName("Every other entry that references a Patient is listed, and nothing else")
    void inboundReferencesToPatientAreFound() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        var patient = fhirService.findBundleEntry(loaded.getResource(), "Patient", "p1", null)
                .resource();

        List<Inbound> inbound = fhirService.inboundReferences(loaded.getResource(), patient, null);

        Set<String> sources = inbound.stream().map(Inbound::sourceName).collect(Collectors.toSet());
        assertEquals(Set.of("Observation/o1", "Encounter/enc1"), sources);
        assertTrue(inbound.stream().allMatch(item -> "Patient/p1".equals(item.target())));
    }

    @Test
    @DisplayName("A resource nobody points to, a single resource and an empty target have no inbound references")
    void nothingInboundIsEmpty() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        var report = fhirService.findBundleEntry(loaded.getResource(), "DiagnosticReport", "d1", null)
                .resource();
        assertTrue(fhirService.inboundReferences(loaded.getResource(), report, null).isEmpty());

        LoadedResource single = fhirService.openText(
                "{ \"resourceType\": \"Patient\", \"id\": \"p1\" }", "patient.json");
        assertTrue(fhirService.inboundReferences(single.getResource(), single.getResource(), null)
                .isEmpty(), "a single resource has no other loaded resource to search");

        assertTrue(fhirService.inboundReferences(loaded.getResource(), null, null).isEmpty());
        assertTrue(fhirService.inboundReferences(null, report, null).isEmpty());
    }
}
