package com.spiraleyes.fhirviewer.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Equality and immutability checks for the validation run context model. */
class ValidationRunContextTest {

    @Test
    void equalValuesAreEqualAndCopiedListsDoNotChangeTheRecord() {
        Instant at = Instant.parse("2026-12-27T10:15:30Z");
        List<ValidationRunContext.ActivePackage> packages = new ArrayList<>();
        packages.add(new ValidationRunContext.ActivePackage("hl7.fhir.us.core", "9.0.0", "4.0.1"));
        List<String> unmet = new ArrayList<>();
        unmet.add("other.ig#1.0.0");

        ValidationRunContext first = new ValidationRunContext(at, "Patient", "p1", "patient.json",
                ValidationRunContext.Mode.AUTOMATIC, "", packages, unmet, "R4");
        ValidationRunContext second = new ValidationRunContext(at, "Patient", "p1", "patient.json",
                ValidationRunContext.Mode.AUTOMATIC, "", List.copyOf(packages), List.copyOf(unmet), "R4");

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());

        packages.clear();
        unmet.clear();
        assertEquals(1, first.activePackages().size(), "the record must keep its own copy");
        assertEquals(List.of("other.ig#1.0.0"), first.unmetDependencies());

        ValidationRunContext different = new ValidationRunContext(at, "Patient", "p1", "patient.json",
                ValidationRunContext.Mode.EXPLICIT, "http://example.org/profile", packages, unmet, "R4");
        assertNotEquals(first, different);
    }

    @Test
    void nullFieldsNormalizeToEmptyValues() {
        ValidationRunContext context = new ValidationRunContext(null, null, null, null,
                null, null, null, null, null);

        assertFalse(context.hasRun());
        assertEquals(ValidationRunContext.empty(), context);
        assertEquals("", context.resourceLabel());
    }

    @Test
    void labelsAndModesAreReadable() {
        assertEquals("automatic meta.profile", ValidationRunContext.Mode.AUTOMATIC.label());
        assertEquals("base R4", ValidationRunContext.Mode.BASE_R4.label());
        assertEquals("explicit", ValidationRunContext.Mode.EXPLICIT.label());
        assertEquals("hl7.fhir.us.core 9.0.0",
                new ValidationRunContext.ActivePackage("hl7.fhir.us.core", "9.0.0", "4.0.1").label());
        assertEquals("Patient/p1", new ValidationRunContext(Instant.EPOCH, "Patient", "p1", "",
                ValidationRunContext.Mode.BASE_R4, "", List.of(), List.of(), "R4").resourceLabel());
        assertTrue(new ValidationRunContext(Instant.EPOCH, "Patient", "p1", "",
                ValidationRunContext.Mode.BASE_R4, "", List.of(), List.of(), "R4").hasRun());
    }
}
