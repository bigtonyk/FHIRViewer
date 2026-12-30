package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.service.FhirFieldDiff.ChangeKind;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;

/**
 * Shows that resource comparison reuses {@link FhirFieldDiff}: two local files, JSON or
 * XML, produce the same field-level rows, and formatting alone is never a difference.
 */
class ResourceComparisonTest {

    private static final String LEFT_JSON = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"name\": [ { \"family\": \"Old\" } ], \"birthDate\": \"1980-01-01\" }";
    private static final String RIGHT_JSON = "{ \"resourceType\": \"Patient\", \"id\": \"p1\","
            + " \"name\": [ { \"family\": \"New\" } ], \"active\": true }";
    private static final String RIGHT_XML = "<Patient xmlns=\"http://hl7.org/fhir\">"
            + "<id value=\"p1\"/><name><family value=\"New\"/></name>"
            + "<active value=\"true\"/></Patient>";

    private final ResourceComparison comparison = new ResourceComparison(new FhirService());

    @Test
    @DisplayName("Two local files are compared field by field, across JSON and XML")
    void comparesTwoLocalFiles(@TempDir Path tempDir) throws Exception {
        Path left = tempDir.resolve("left.json");
        Files.writeString(left, LEFT_JSON);
        Path right = tempDir.resolve("right.xml");
        Files.writeString(right, RIGHT_XML);

        List<FieldChange> changes = comparison.compareFiles(left, right);

        assertTrue(changes.contains(new FieldChange("Patient.name[0].family",
                ChangeKind.CHANGED, "Old", "New")), "rows: " + changes);
        assertTrue(changes.contains(new FieldChange("Patient.birthDate",
                ChangeKind.REMOVED, "1980-01-01", "")), "rows: " + changes);
        assertTrue(changes.contains(new FieldChange("Patient.active",
                ChangeKind.ADDED, "", "true")), "rows: " + changes);
        assertEquals(3, changes.size(), "rows: " + changes);
    }

    @Test
    @DisplayName("The same resource with different formatting has no field differences")
    void formattingAloneIsNotADifference(@TempDir Path tempDir) throws Exception {
        Path compact = tempDir.resolve("compact.json");
        Files.writeString(compact, LEFT_JSON);
        Path pretty = tempDir.resolve("pretty.json");
        Files.writeString(pretty, "{ \"resourceType\" : \"Patient\", \"id\" : \"p1\",\n"
                + "  \"name\" : [ { \"family\" : \"Old\" } ],\n"
                + "  \"birthDate\" : \"1980-01-01\"\n}");

        assertTrue(comparison.compareFiles(compact, pretty).isEmpty(),
                "formatting, whitespace and key order must not count as differences");
    }

    @Test
    @DisplayName("Two parsed resources compare through the same diff")
    void comparesParsedResources() {
        FhirService service = new FhirService();
        List<FieldChange> changes = comparison.compareResources(
                service.openSample(FhirService.SAMPLE_PATIENT).getResource(),
                service.openSample(FhirService.SAMPLE_PATIENT).getResource());
        assertTrue(changes.isEmpty(), "the same sample must have no differences: " + changes);
    }
}
