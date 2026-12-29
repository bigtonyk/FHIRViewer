package com.spiraleyes.fhirviewer.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;

/**
 * Pure tests for the server reference search plan: which resource types and reference
 * parameters are searched, and why a server cannot do the search.
 */
class ReferenceSearchPlanTest {

    private static ServerCapabilities capabilities(String... types) {
        List<String> resourceTypes = List.of(types);
        Map<String, ServerResourceCapabilities> resources = new java.util.LinkedHashMap<>();
        for (String type : types) {
            resources.put(type, new ServerResourceCapabilities(type,
                    Set.of(ServerInteraction.SEARCH), List.of()));
        }
        return new ServerCapabilities("4.0.1", resourceTypes, true,
                Set.of(ServerInteraction.SEARCH), resources);
    }

    private static ServerCapabilities typed(
            Map<String, ServerResourceCapabilities> resources) {
        return new ServerCapabilities("4.0.1", new ArrayList<>(resources.keySet()), true,
                Set.of(ServerInteraction.SEARCH), resources);
    }

    /** A capability map that keeps the insertion order, so query order is predictable. */
    private static Map<String, ServerResourceCapabilities> ordered(
            Map.Entry<String, ServerResourceCapabilities>... entries) {
        Map<String, ServerResourceCapabilities> resources = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, ServerResourceCapabilities> entry : entries) {
            resources.put(entry.getKey(), entry.getValue());
        }
        return resources;
    }

    private static Map.Entry<String, ServerResourceCapabilities> resource(String type,
            Set<ServerInteraction> interactions, List<String> searchParameters) {
        return Map.entry(type, new ServerResourceCapabilities(type, interactions,
                searchParameters));
    }

    @Test
    @DisplayName("Every reference parameter that can point at the target gets its own query")
    void searchesEveryUsableParameterPerType() {
        ServerCapabilities server = typed(ordered(
                resource("Observation", Set.of(ServerInteraction.SEARCH),
                        List.of("subject", "patient")),
                resource("Condition", Set.of(ServerInteraction.SEARCH), List.of()),
                resource("Encounter", Set.of(ServerInteraction.READ), List.of("patient"))));

        ReferenceSearchPlan.Plan plan =
                ReferenceSearchPlan.plan(FhirContextFactory.r4(), "Patient", server);

        assertTrue(plan.canSearch());
        assertEquals(ReferenceSearchPlan.Reason.NONE, plan.reason());
        assertEquals(List.of(
                        new ReferenceSearchPlan.Query("Observation", "patient"),
                        new ReferenceSearchPlan.Query("Observation", "subject")),
                plan.queries().subList(0, 2),
                "both advertised Observation parameters run, most specific first");
        assertTrue(plan.queries().stream().allMatch(query ->
                        query.resourceType().equals("Observation")
                                || query.resourceType().equals("Condition")),
                "a type without search is not planned: " + plan.queries());
        assertTrue(plan.queries().contains(
                        new ReferenceSearchPlan.Query("Condition", "patient")),
                "an empty advertised list allows every reference parameter: " + plan.queries());
        assertTrue(plan.queries().contains(
                        new ReferenceSearchPlan.Query("Condition", "subject")),
                "the broad subject parameter is planned too: " + plan.queries());
        assertTrue(plan.queries().contains(
                        new ReferenceSearchPlan.Query("Condition", "asserter")),
                "asserter can also point at a Patient: " + plan.queries());
        assertEquals(plan.queries().size(), new HashSet<>(plan.queries()).size(),
                "no query is planned twice");
    }

    @Test
    @DisplayName("Only parameters the server advertises for a type are used")
    void advertisedParametersLimitTheChoice() {
        ServerCapabilities server = typed(Map.of(
                "Observation", new ServerResourceCapabilities("Observation",
                        Set.of(ServerInteraction.SEARCH), List.of("subject", "code"))));

        ReferenceSearchPlan.Plan plan =
                ReferenceSearchPlan.plan(FhirContextFactory.r4(), "Patient", server);

        assertEquals(List.of(new ReferenceSearchPlan.Query("Observation", "subject")),
                plan.queries(),
                "patient is not advertised for this server, so only subject is planned");
    }

    @Test
    @DisplayName("A server with no search for a type, or no reference parameter, cannot search")
    void noUsableSearchGivesAReason() {
        ServerCapabilities noSearch = typed(Map.of(
                "Observation", new ServerResourceCapabilities("Observation",
                        Set.of(ServerInteraction.READ), List.of("patient"))));
        ReferenceSearchPlan.Plan readOnly =
                ReferenceSearchPlan.plan(FhirContextFactory.r4(), "Patient", noSearch);
        assertFalse(readOnly.canSearch());
        assertEquals(ReferenceSearchPlan.Reason.NO_REFERENCE_SEARCH, readOnly.reason());
        assertTrue(readOnly.queries().isEmpty());

        ServerCapabilities noReference = typed(Map.of(
                "Patient", new ServerResourceCapabilities("Patient",
                        Set.of(ServerInteraction.SEARCH), List.of("_id", "identifier"))));
        ReferenceSearchPlan.Plan none = ReferenceSearchPlan.plan(
                FhirContextFactory.r4(), "Observation", noReference);
        assertFalse(none.canSearch());
        assertEquals(ReferenceSearchPlan.Reason.NO_REFERENCE_SEARCH, none.reason());

        ReferenceSearchPlan.Plan noTypes = ReferenceSearchPlan.plan(
                FhirContextFactory.r4(), "Patient", ServerCapabilities.empty());
        assertFalse(noTypes.canSearch());
        assertEquals(ReferenceSearchPlan.Reason.NO_RESOURCE_TYPES, noTypes.reason());

        ReferenceSearchPlan.Plan noTarget = ReferenceSearchPlan.plan(
                FhirContextFactory.r4(), " ", capabilities("Observation"));
        assertFalse(noTarget.canSearch());
        assertEquals(ReferenceSearchPlan.Reason.NO_TARGET_TYPE, noTarget.reason());
    }

    @Test
    @DisplayName("The plan lists every usable search, beyond one run's limit")
    void queryListIsComplete() {
        List<String> types = List.of("Observation", "Condition", "Encounter", "Procedure",
                "DiagnosticReport", "DocumentReference", "AllergyIntolerance", "Immunization",
                "MedicationRequest", "MedicationStatement", "CarePlan", "CareTeam", "Goal",
                "Appointment", "ServiceRequest", "Specimen", "ImagingStudy",
                "QuestionnaireResponse", "Consent", "DeviceRequest", "NutritionOrder",
                "RiskAssessment", "Flag", "Composition", "AuditEvent", "Claim",
                "ExplanationOfBenefit", "Coverage", "DetectedIssue", "VisionPrescription");
        Map<String, ServerResourceCapabilities> resources = new java.util.LinkedHashMap<>();
        for (String type : types) {
            resources.put(type, new ServerResourceCapabilities(type,
                    Set.of(ServerInteraction.SEARCH), List.of()));
        }

        ReferenceSearchPlan.Plan plan = ReferenceSearchPlan.plan(
                FhirContextFactory.r4(), "Patient", typed(resources));

        assertTrue(plan.canSearch());
        assertEquals(ReferenceSearchPlan.Reason.NONE, plan.reason());
        assertTrue(plan.queries().size() > 25,
                "many types with several parameters give more than 25 searches: "
                        + plan.queries().size());
        assertEquals(plan.queries().size(), new HashSet<>(plan.queries()).size(),
                "no query is planned twice");
        assertTrue(plan.queries().contains(
                        new ReferenceSearchPlan.Query("VisionPrescription", "patient")),
                "the last advertised type is planned too: " + plan.queries());
    }
}
