package com.spiraleyes.fhirviewer.server.smart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Scope parsing, grouping, comparison and warnings for the SMART workbench. */
class SmartScopeCatalogTest {

    @Test
    @DisplayName("parse trims, drops blanks and duplicates, and keeps order")
    void parseCleansScopes() {
        assertEquals(List.of("openid", "launch/patient", "patient/*.read"),
                SmartScopeCatalog.parse("  openid  launch/patient\npatient/*.read openid  "));
        assertEquals(List.of(), SmartScopeCatalog.parse(null));
        assertEquals(List.of(), SmartScopeCatalog.parse("   "));
    }

    @Test
    @DisplayName("add merges scopes without duplicates and keeps the existing order first")
    void addMergesWithoutDuplicates() {
        String merged = SmartScopeCatalog.add("launch/patient patient/*.read",
                List.of("patient/*.read", "offline_access", " openid "));
        assertEquals("launch/patient patient/*.read offline_access openid", merged);
        assertEquals("launch/patient", SmartScopeCatalog.add("launch/patient", List.of()));
        assertEquals("openid", SmartScopeCatalog.add(" ", List.of("openid", "openid")));
    }

    @Test
    @DisplayName("Scopes are grouped into the picker headings in a fixed order")
    void groupsScopes() {
        assertEquals(SmartScopeCatalog.Group.LAUNCH,
                SmartScopeCatalog.groupOf("launch/patient"));
        assertEquals(SmartScopeCatalog.Group.PATIENT,
                SmartScopeCatalog.groupOf("patient/Observation.read"));
        assertEquals(SmartScopeCatalog.Group.USER, SmartScopeCatalog.groupOf("user/*.read"));
        assertEquals(SmartScopeCatalog.Group.SYSTEM,
                SmartScopeCatalog.groupOf("system/Patient.write"));
        assertEquals(SmartScopeCatalog.Group.IDENTITY, SmartScopeCatalog.groupOf("fhirUser"));
        assertEquals(SmartScopeCatalog.Group.RENEWAL,
                SmartScopeCatalog.groupOf("offline_access"));
        assertEquals(SmartScopeCatalog.Group.OTHER, SmartScopeCatalog.groupOf("custom/thing"));

        Map<SmartScopeCatalog.Group, List<String>> grouped = SmartScopeCatalog.group(List.of(
                "offline_access", "patient/*.read", "openid", "launch/patient",
                "patient/Patient.read"));
        assertEquals(List.of(SmartScopeCatalog.Group.LAUNCH, SmartScopeCatalog.Group.PATIENT,
                        SmartScopeCatalog.Group.IDENTITY, SmartScopeCatalog.Group.RENEWAL),
                List.copyOf(grouped.keySet()));
        assertEquals(List.of("patient/*.read", "patient/Patient.read"),
                grouped.get(SmartScopeCatalog.Group.PATIENT));
        assertFalse(grouped.containsKey(SmartScopeCatalog.Group.SYSTEM),
                "empty groups are omitted");
    }

    @Test
    @DisplayName("Wildcard matching covers exact and star patterns only")
    void wildcardMatching() {
        assertTrue(SmartScopeCatalog.matches("patient/*.read", "patient/Observation.read"));
        assertTrue(SmartScopeCatalog.matches("patient/*.read", "patient/*.read"));
        assertFalse(SmartScopeCatalog.matches("patient/*.read", "patient/Observation.write"));
        assertFalse(SmartScopeCatalog.matches("patient/*.read", "user/*.read"));
        assertTrue(SmartScopeCatalog.matches("openid", "openid"));
        assertFalse(SmartScopeCatalog.matches("openid", "openid profile"));
    }

    @Test
    @DisplayName("missing reports scopes an available list does not cover, and handles wildcards")
    void missingScopes() {
        List<String> supported = List.of("launch/patient", "patient/*.read", "openid");
        assertEquals(List.of("offline_access"), SmartScopeCatalog.missing(
                "launch/patient patient/Observation.read offline_access", supported),
                "a supported wildcard covers a concrete requested scope");
        assertEquals(List.of(), SmartScopeCatalog.missing(
                "everything/under/sun", List.of()),
                "an empty available list cannot judge anything");
        assertEquals(List.of(), SmartScopeCatalog.missing(
                "patient/*.write", supported),
                "a requested wildcard is skipped because the server may narrow it");

        assertEquals(List.of("offline_access"), SmartScopeCatalog.missing(
                "launch/patient patient/Patient.read offline_access",
                List.of("launch/patient", "patient/*.read")),
                "the same comparison works against the granted scopes");
        assertEquals(List.of(), SmartScopeCatalog.missing(
                "launch/patient patient/*.read", List.of("launch/patient", "patient/Patient.read")),
                "a requested wildcard is not called missing when the server narrowed it");
    }

    @Test
    @DisplayName("An EHR launch without a launch context scope gets a warning")
    void ehrLaunchNeedsLaunchScope() {
        List<String> warnings = SmartScopeCatalog.warnings(SmartLaunchMode.EHR_LAUNCH,
                "openid patient/*.read", List.of("openid", "patient/*.read"));
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("launch context scope"), warnings.get(0));

        assertEquals(List.of(), SmartScopeCatalog.warnings(SmartLaunchMode.EHR_LAUNCH,
                "launch/patient patient/*.read", List.of("launch/patient", "patient/*.read")));
        assertEquals(List.of(), SmartScopeCatalog.warnings(SmartLaunchMode.STANDALONE,
                "patient/*.read", List.of("patient/*.read")),
                "a standalone launch does not need a launch scope");
    }

    @Test
    @DisplayName("A scope the server did not list gets a warning, and warnings combine")
    void unlistedScopeWarns() {
        List<String> warnings = SmartScopeCatalog.warnings(SmartLaunchMode.EHR_LAUNCH,
                "patient/*.read offline_access", List.of("patient/*.read"));
        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("launch context scope"), warnings.get(0));
        assertTrue(warnings.get(1).contains("offline_access"), warnings.get(1));
        assertTrue(warnings.get(1).contains("scopes_supported"), warnings.get(1));
    }
}
