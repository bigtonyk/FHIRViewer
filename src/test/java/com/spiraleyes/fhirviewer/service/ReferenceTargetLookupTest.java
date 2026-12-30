package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Report;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenKind;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenTarget;

/**
 * Pure tests for the reference navigation model: every status maps to one open kind with
 * a reason, and the shared Bundle lookup finds top-level, nested, fullUrl and versioned
 * targets.
 */
class ReferenceTargetLookupTest {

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
                      { "reference": "Patient/p1" },
                      { "reference": "Practitioner/missing" }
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
                    "subject": { "reference": "urn:uuid:11111111-1111-1111-1111-111111111111" },
                    "basedOn": [ { "reference": "Patient/p1/_history/2" } ],
                    "performer": [ { "reference": "Practitioner/other/_history/2" } ],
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
                  "fullUrl": "urn:uuid:33333333-3333-3333-3333-333333333333",
                  "resource": {
                    "resourceType": "Bundle",
                    "type": "collection",
                    "entry": [
                      {
                        "fullUrl": "urn:uuid:44444444-4444-4444-4444-444444444444",
                        "resource": { "resourceType": "Patient", "id": "np" }
                      }
                    ]
                  }
                },
                {
                  "fullUrl": "urn:uuid:55555555-5555-5555-5555-555555555555",
                  "resource": {
                    "resourceType": "Observation",
                    "id": "obs",
                    "status": "final",
                    "code": { "text": "Pulse" },
                    "subject": { "reference": "Patient/np" },
                    "performer": [ { "reference": "urn:uuid:44444444-4444-4444-4444-444444444444" } ]
                  }
                }
              ]
            }
            """;

    private final FhirService fhirService = new FhirService();

    @Test
    void everyStatusMapsToOneOpenKind() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        Report report = fhirService.checkReferences(loaded.getResource(), "http://example.org/fhir");
        Map<String, Entry> byPath = byPath(report);

        OpenTarget contained = open(loaded, byPath.get("Bundle.entry[0].resource.managingOrganization"));
        assertEquals(OpenKind.CONTAINED, contained.kind());
        assertEquals("org1", contained.containedId());
        assertTrue(contained.canOpen());
        assertNull(contained.reason(), "a row that can open has no failure reason");

        OpenTarget self = open(loaded, byPath.get("Bundle.entry[0].resource.generalPractitioner[0]"));
        assertEquals(Status.RESOLVED, byPath.get("Bundle.entry[0].resource.generalPractitioner[0]").status(),
                byPath.get("Bundle.entry[0].resource.generalPractitioner[0]").detail());
        assertEquals(OpenKind.UNAVAILABLE, self.kind(),
                "a self-reference stays in the tree and does not offer a Bundle entry");
        assertFalse(self.canOpen());
        assertTrue(self.reason().contains("itself"), self.reason());

        OpenTarget missing = open(loaded, byPath.get("Bundle.entry[0].resource.generalPractitioner[1]"));
        assertEquals(OpenKind.UNAVAILABLE, missing.kind());
        assertTrue(missing.reason().contains("not in the loaded data"), missing.reason());

        OpenTarget resolvedEntry = open(loaded, byPath.get("Bundle.entry[0].resource.link[0].other"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, resolvedEntry.kind());
        assertEquals("Observation/o1", resolvedEntry.bundleEntry().displayName());

        assertEquals("Bundle.entry[0].resource.contained[0]",
                fhirService.containedTreePath(loaded.getResource(),
                        byPath.get("Bundle.entry[0].resource.managingOrganization")),
                "the contained node path is relative to the resource that holds the reference");

        OpenTarget fullUrl = open(loaded, byPath.get("Bundle.entry[1].resource.subject"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, fullUrl.kind(),
                "a urn:uuid reference found by fullUrl opens its Bundle entry");
        assertEquals("Patient/p1", fullUrl.bundleEntry().displayName());

        OpenTarget versioned = open(loaded, byPath.get("Bundle.entry[1].resource.basedOn[0]"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, versioned.kind(),
                "a versioned reference opens the logical Bundle entry");
        assertEquals("Patient/p1", versioned.bundleEntry().displayName());

        Entry missingVersioned = byPath.get("Bundle.entry[1].resource.performer[0]");
        assertEquals(Status.MISSING, missingVersioned.status());
        OpenTarget onServer = open(loaded,
                missingVersioned.withStatus(Status.FOUND_ON_SERVER, "The server has it."));
        assertEquals(OpenKind.ON_SERVER, onServer.kind());
        assertEquals("Practitioner", onServer.targetType());
        assertEquals("other", onServer.targetId());
        assertTrue(onServer.canOpen());

        OpenTarget unchecked = open(loaded,
                missingVersioned.withStatus(Status.UNCHECKED, "Could not check on the server."));
        assertEquals(OpenKind.UNAVAILABLE, unchecked.kind());
        assertTrue(unchecked.reason().contains("server check"), unchecked.reason());

        OpenTarget external = open(loaded, byPath.get("Bundle.entry[1].resource.encounter"));
        assertEquals(OpenKind.UNAVAILABLE, external.kind());
        assertTrue(external.reason().contains("another server"), external.reason());
    }

    @Test
    void selfReferenceAndContainedTypeIdInSingleResource() {
        String patient = """
                {
                  "resourceType": "Patient",
                  "id": "p1",
                  "contained": [ { "resourceType": "Organization", "id": "org1" } ],
                  "managingOrganization": { "reference": "Organization/org1" },
                  "generalPractitioner": [ { "reference": "Patient/p1" } ],
                  "link": [ { "other": { "reference": "Patient/p2" } } ]
                }
                """;
        LoadedResource loaded = fhirService.openText(patient, "patient.json");
        Report report = fhirService.checkReferences(loaded.getResource(), null);
        Map<String, Entry> byPath = byPath(report);

        OpenTarget contained = open(loaded, byPath.get("Patient.managingOrganization"));
        assertEquals(Status.RESOLVED, byPath.get("Patient.managingOrganization").status());
        assertEquals(OpenKind.CONTAINED, contained.kind(),
                "a resolved reference to a contained resource selects the contained node");
        assertEquals("org1", contained.containedId());
        assertEquals("Patient.contained[0]", fhirService.containedTreePath(loaded.getResource(),
                byPath.get("Patient.managingOrganization")),
                "a contained node path starts at the open resource");

        OpenTarget self = open(loaded, byPath.get("Patient.generalPractitioner[0]"));
        assertEquals(OpenKind.UNAVAILABLE, self.kind());
        assertTrue(self.reason().contains("itself"), self.reason());

        OpenTarget notFound = open(loaded, byPath.get("Patient.link[0].other"));
        assertEquals(OpenKind.UNAVAILABLE, notFound.kind(),
                "a resolved target outside the loaded data cannot open a Bundle entry");
    }

    @Test
    void openTargetWalksPathsFromTheDisplayedEntryAndLooksUpTargetsInTheBundle() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        IBaseResource bundle = loaded.getResource();
        IBaseResource patient = entryResource(bundle, "Patient");
        IBaseResource observation = entryResource(bundle, "Observation");
        Map<String, Entry> patientRows = byPath(fhirService.checkReferences(bundle, patient, null));
        Map<String, Entry> observationRows =
                byPath(fhirService.checkReferences(bundle, observation, null));

        OpenTarget contained = fhirService.openTarget(bundle, patient,
                patientRows.get("Patient.managingOrganization"));
        assertEquals(Status.CONTAINED,
                patientRows.get("Patient.managingOrganization").status());
        assertEquals(OpenKind.CONTAINED, contained.kind());
        assertEquals("org1", contained.containedId());
        assertEquals("Patient.contained[0]", fhirService.containedTreePath(patient,
                patientRows.get("Patient.managingOrganization")),
                "the contained node path is relative to the displayed entry");

        OpenTarget self = fhirService.openTarget(bundle, patient,
                patientRows.get("Patient.generalPractitioner[0]"));
        assertEquals(OpenKind.UNAVAILABLE, self.kind(),
                "a reference of the displayed entry to itself cannot open");
        assertTrue(self.reason().contains("itself"), self.reason());

        OpenTarget sibling = fhirService.openTarget(bundle, patient,
                patientRows.get("Patient.link[0].other"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, sibling.kind());
        assertEquals("Observation/o1", sibling.bundleEntry().displayName());

        OpenTarget byFullUrl = fhirService.openTarget(bundle, observation,
                observationRows.get("Observation.subject"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, byFullUrl.kind(),
                "a fullUrl reference resolves against the Bundle, not the entry");
        assertEquals("Patient/p1", byFullUrl.bundleEntry().displayName());

        OpenTarget byTypeId = fhirService.openTarget(bundle, observation,
                observationRows.get("Observation.basedOn[0]"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, byTypeId.kind());
        assertEquals("Patient/p1", byTypeId.bundleEntry().displayName());
    }

    @Test
    void externalReferencesOpenWhenAConfiguredServerMatches() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        Report report = fhirService.checkReferences(loaded.getResource(), null);
        Entry external = byPath(report).get("Bundle.entry[1].resource.encounter");
        assertEquals(Status.EXTERNAL, external.status());

        IBaseResource bundle = loaded.getResource();
        OpenTarget unmatched = fhirService.openTarget(bundle, bundle, external,
                List.of("http://example.org/fhir"));
        assertEquals(OpenKind.UNAVAILABLE, unmatched.kind(),
                "an external target with no matching configured server cannot open");
        assertTrue(unmatched.reason().contains("another server"), unmatched.reason());

        List<String> bases = List.of("http://example.org/fhir",
                "http://other.example.org/fhir");
        OpenTarget matched = fhirService.openTarget(bundle, bundle, external, bases);
        assertEquals(OpenKind.ON_SERVER, matched.kind(),
                "an external target on a configured server can be read from that server");
        assertEquals("Encounter", matched.targetType());
        assertEquals("e1", matched.targetId());
        assertEquals("http://other.example.org/fhir", matched.serverBaseUrl(),
                "the open target names the configured server that matched the reference");
        assertNull(matched.reason());

        List<String> otherBase = List.of("http://other.example.org/fhir");
        OpenTarget versioned = fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org/fhir/Encounter/e1/_history/2"), otherBase);
        assertEquals(OpenKind.ON_SERVER, versioned.kind());
        assertEquals("Encounter", versioned.targetType());
        assertEquals("e1", versioned.targetId(), "the history suffix is not part of the id");
        assertEquals(OpenKind.UNAVAILABLE,
                fhirService.openTarget(bundle, bundle,
                        externalEntry("http://other.example.org/fhir/Encounter"), otherBase).kind(),
                "a target without a resource id cannot be read");
        assertEquals(OpenKind.UNAVAILABLE, fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org/fhir/Encounter/e1/extra"), otherBase).kind());
        assertEquals(OpenKind.UNAVAILABLE, fhirService.openTarget(bundle, bundle,
                externalEntry(null), otherBase).kind());
    }

    @Test
    void externalMatchingIgnoresUrlCaseDefaultPortsAndTrailingSlash() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        IBaseResource bundle = loaded.getResource();

        OpenTarget upperTarget = fhirService.openTarget(bundle, bundle,
                externalEntry("HTTP://OTHER.EXAMPLE.ORG/fhir/Encounter/e1"),
                List.of("http://other.example.org/fhir"));
        assertEquals(OpenKind.ON_SERVER, upperTarget.kind(),
                "the scheme and host ignore case in the target");
        assertEquals("Encounter", upperTarget.targetType());
        assertEquals("e1", upperTarget.targetId());
        assertEquals("http://other.example.org/fhir", upperTarget.serverBaseUrl(),
                "the configured base is returned as written");

        OpenTarget upperBase = fhirService.openTarget(bundle, bundle,
                externalEntry("https://other.example.org/fhir/Encounter/e1"),
                List.of("HTTPS://Other.Example.Org/fhir"));
        assertEquals(OpenKind.ON_SERVER, upperBase.kind(),
                "the scheme and host ignore case in the configured base");
        assertEquals("HTTPS://Other.Example.Org/fhir", upperBase.serverBaseUrl());

        OpenTarget httpDefaultPort = fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org:80/fhir/Encounter/e1"),
                List.of("http://other.example.org/fhir"));
        assertEquals(OpenKind.ON_SERVER, httpDefaultPort.kind(),
                "port 80 is the default port for http");
        assertEquals("Encounter", httpDefaultPort.targetType());

        OpenTarget httpsDefaultPort = fhirService.openTarget(bundle, bundle,
                externalEntry("https://other.example.org/fhir/Encounter/e1"),
                List.of("https://other.example.org:443/fhir"));
        assertEquals(OpenKind.ON_SERVER, httpsDefaultPort.kind(),
                "port 443 is the default port for https");
        assertEquals("Encounter", httpsDefaultPort.targetType());

        OpenTarget otherPort = fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org/fhir/Encounter/e1"),
                List.of("http://other.example.org:8080/fhir"));
        assertEquals(OpenKind.UNAVAILABLE, otherPort.kind(),
                "a non-default port is part of the server address");
        OpenTarget sameOtherPort = fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org:8080/fhir/Encounter/e1"),
                List.of("http://other.example.org:8080/fhir"));
        assertEquals(OpenKind.ON_SERVER, sameOtherPort.kind(),
                "the same non-default port on both sides still matches");

        OpenTarget trailingSlash = fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org/fhir/Encounter/e1/"),
                List.of("http://other.example.org/fhir"));
        assertEquals(OpenKind.ON_SERVER, trailingSlash.kind(),
                "a trailing slash on the target URL is ignored");
        assertEquals("Encounter", trailingSlash.targetType());
        assertEquals("e1", trailingSlash.targetId());

        OpenTarget versionedSlash = fhirService.openTarget(bundle, bundle,
                externalEntry("http://other.example.org/fhir/Encounter/e1/_history/2/"),
                List.of("http://other.example.org/fhir"));
        assertEquals(OpenKind.ON_SERVER, versionedSlash.kind(),
                "a trailing slash after the history suffix is ignored too");
        assertEquals("e1", versionedSlash.targetId());

        OpenTarget allThree = fhirService.openTarget(bundle, bundle,
                externalEntry("HTTP://Other.Example.Org:80/fhir/Encounter/e1/"),
                List.of("http://other.example.org/fhir/"));
        assertEquals(OpenKind.ON_SERVER, allThree.kind(),
                "case, default port and trailing slash can all differ at once");
        assertEquals("Encounter", allThree.targetType());
        assertEquals("e1", allThree.targetId());
    }

    @Test
    void pickedServerTargetReadsTypeAndIdFromAnUnmatchedExternalUrl() {
        LoadedResource loaded = fhirService.openText(BUNDLE, "bundle.json");
        IBaseResource bundle = loaded.getResource();
        Entry unmatched = externalEntry("http://unknown.example.org/v1/Encounter/e1");
        assertEquals(OpenKind.UNAVAILABLE,
                fhirService.openTarget(bundle, bundle, unmatched,
                        List.of("http://other.example.org/fhir")).kind(),
                "no configured base matches the URL");

        OpenTarget picked = fhirService.openTargetOnServer(unmatched,
                "http://other.example.org/fhir");
        assertEquals(OpenKind.ON_SERVER, picked.kind(),
                "a picked server reads the type and id from the URL");
        assertEquals("Encounter", picked.targetType());
        assertEquals("e1", picked.targetId());
        assertEquals("http://other.example.org/fhir", picked.serverBaseUrl());
        assertTrue(picked.canOpen());

        OpenTarget versioned = fhirService.openTargetOnServer(
                externalEntry("https://unknown.example.org/fhir/Encounter/e1/_history/2/?_format=json"),
                "http://other.example.org/fhir");
        assertEquals("Encounter", versioned.targetType(),
                "the history suffix and query are not part of the type or id");
        assertEquals("e1", versioned.targetId());
        assertEquals(OpenKind.ON_SERVER,
                fhirService.openTargetOnServer(
                        externalEntry("http://unknown.example.org/fhir/Encounter/e1/"),
                        "http://other.example.org/fhir").kind(),
                "a trailing slash is ignored");

        Entry missing = new Entry("Patient.generalPractitioner[0]", "Practitioner/p9",
                Status.MISSING, "Not in the loaded data.", "Practitioner", "p9");
        OpenTarget known = fhirService.openTargetOnServer(missing,
                "http://other.example.org/fhir");
        assertEquals("Practitioner", known.targetType(),
                "an entry with a known type and id keeps them");
        assertEquals("p9", known.targetId());

        assertEquals(OpenKind.UNAVAILABLE,
                fhirService.openTargetOnServer(
                        externalEntry("http://unknown.example.org/fhir/"),
                        "http://other.example.org/fhir").kind(),
                "a URL that names no resource cannot be read from a picked server");
        assertEquals(OpenKind.UNAVAILABLE,
                fhirService.openTargetOnServer(unmatched, null).kind(),
                "a picked server is required");
        assertEquals(OpenKind.UNAVAILABLE,
                fhirService.openTargetOnServer(null, "http://other.example.org/fhir").kind());
    }

    private static Entry externalEntry(String target) {
        return new Entry("Encounter.encounter", target, Status.EXTERNAL,
                "Another server.", null, null);
    }

    @Test
    void sharedLookupFindsNestedBundleEntriesByTypeIdAndFullUrl() {
        LoadedResource loaded = fhirService.openText(NESTED_BUNDLE, "nested.json");
        Report report = fhirService.checkReferences(loaded.getResource(), null);
        Map<String, Entry> byPath = byPath(report);

        OpenTarget byTypeId = open(loaded, byPath.get("Bundle.entry[1].resource.subject"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, byTypeId.kind());
        assertEquals("Patient/np", byTypeId.bundleEntry().displayName());

        OpenTarget byFullUrl = open(loaded, byPath.get("Bundle.entry[1].resource.performer[0]"));
        assertEquals(OpenKind.LOADED_BUNDLE_ENTRY, byFullUrl.kind());
        assertEquals("Patient/np", byFullUrl.bundleEntry().displayName());

        assertEquals(3, fhirService.flattenBundleEntries(loaded.getResource()).size(),
                "the flattened list includes the entry of the nested Bundle");

        BundleEntryInfo found = fhirService.findBundleEntry(loaded.getResource(),
                "Patient", "np", null);
        assertNotNull(found);
        assertEquals("Patient/np", found.displayName());

        BundleEntryInfo byNestedFullUrl = fhirService.findBundleEntry(loaded.getResource(),
                null, null, "urn:uuid:44444444-4444-4444-4444-444444444444");
        assertNotNull(byNestedFullUrl);
        assertEquals("Patient/np", byNestedFullUrl.displayName());

        assertNull(fhirService.findBundleEntry(loaded.getResource(), "Patient", "nope", null));
    }

    private OpenTarget open(LoadedResource loaded, Entry entry) {
        return fhirService.openTarget(loaded.getResource(), entry);
    }

    private IBaseResource entryResource(IBaseResource bundle, String type) {
        return fhirService.bundleEntries(bundle).stream()
                .map(BundleEntryInfo::resource)
                .filter(resource -> type.equals(resource.fhirType()))
                .findFirst().orElseThrow();
    }

    private static Map<String, Entry> byPath(Report report) {
        return report.entries().stream()
                .collect(Collectors.toMap(Entry::path, Function.identity()));
    }
}
