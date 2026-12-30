package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.service.FhirFieldDiff.ChangeKind;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;

class FhirFieldDiffTest {

    private static final String OLD_PATIENT = """
            {
              "resourceType": "Patient",
              "id": "p1",
              "active": true,
              "name": [ { "family": "Old", "given": [ "Ann" ] } ],
              "birthDate": "1980-01-01",
              "telecom": [ { "system": "phone", "value": "111" } ]
            }
            """;

    private static final String NEW_PATIENT = """
            {
              "resourceType": "Patient",
              "id": "p1",
              "active": true,
              "name": [ { "family": "New", "given": [ "Ann", "Marie" ] } ],
              "birthDate": "1980-01-01",
              "address": [ { "city": "Oslo" } ]
            }
            """;

    @Test
    void reportsAddedRemovedAndChangedFieldsWithPaths() {
        List<FieldChange> changes = FhirFieldDiff.compareJson(OLD_PATIENT, NEW_PATIENT);

        assertTrue(changes.contains(new FieldChange(
                "Patient.name[0].family", ChangeKind.CHANGED, "Old", "New")));
        assertTrue(changes.contains(new FieldChange(
                "Patient.name[0].given[1]", ChangeKind.ADDED, "", "Marie")));
        assertTrue(changes.contains(new FieldChange(
                "Patient.telecom", ChangeKind.REMOVED,
                "[{\"system\":\"phone\",\"value\":\"111\"}]", "")));
        assertTrue(changes.contains(new FieldChange(
                "Patient.address", ChangeKind.ADDED, "", "[{\"city\":\"Oslo\"}]")));
        assertTrue(changes.stream().noneMatch(change -> change.path().equals("Patient.active")),
                "equal fields must not appear in the diff");
    }

    @Test
    void equalResourcesProduceNoRows() {
        assertEquals(List.of(),
                FhirFieldDiff.compareJson(OLD_PATIENT, OLD_PATIENT));
    }

    @Test
    void comparesArraysByIndexAndReportsLengthChanges() {
        List<FieldChange> changes = FhirFieldDiff.compareJson(
                "{ \"resourceType\": \"Patient\", \"name\": [ { \"family\": \"A\" } ] }",
                "{ \"resourceType\": \"Patient\", \"name\": [ { \"family\": \"A\" },"
                        + " { \"family\": \"B\" } ] }");

        assertEquals(List.of(new FieldChange("Patient.name[1]", ChangeKind.ADDED, "",
                "{\"family\":\"B\"}")), changes);
    }

    @Test
    void reportsPrimitiveArrayChangesAtTheirIndex() {
        List<FieldChange> changes = FhirFieldDiff.compareJson(
                "{ \"resourceType\": \"Patient\", \"name\": [ { \"given\": [ \"Ann\" ] } ] }",
                "{ \"resourceType\": \"Patient\", \"name\": [ { \"given\": [ \"Anne\" ] } ] }");

        assertEquals(List.of(new FieldChange("Patient.name[0].given[0]", ChangeKind.CHANGED,
                "Ann", "Anne")), changes);
    }

    @Test
    void truncatesLongNestedValuesForReadableRows() {
        String longText = "x".repeat(200);
        List<FieldChange> changes = FhirFieldDiff.compareJson(
                "{ \"resourceType\": \"Patient\" }",
                "{ \"resourceType\": \"Patient\", \"text\": { \"div\": \"" + longText + "\" } }");

        assertEquals(1, changes.size());
        assertEquals("Patient.text", changes.get(0).path());
        assertEquals(ChangeKind.ADDED, changes.get(0).kind());
        assertTrue(changes.get(0).newValue().endsWith("..."));
        assertTrue(changes.get(0).newValue().length() <= 120);
    }

    @Test
    void worksWithoutAResourceType() {
        List<FieldChange> changes = FhirFieldDiff.compareJson(
                "{ \"a\": 1 }", "{ \"a\": 2 }");

        assertEquals(List.of(new FieldChange("(root).a", ChangeKind.CHANGED, "1", "2")), changes);
    }

    @Test
    void rejectsInvalidOrBlankJson() {
        assertThrows(IllegalArgumentException.class,
                () -> FhirFieldDiff.compareJson("{ broken", "{}"));
        assertThrows(IllegalArgumentException.class,
                () -> FhirFieldDiff.compareJson(" ", "{}"));
        assertThrows(IllegalArgumentException.class,
                () -> FhirFieldDiff.compareJson("{}", null));
    }
}
