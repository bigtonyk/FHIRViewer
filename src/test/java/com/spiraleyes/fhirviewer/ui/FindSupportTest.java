package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests the pure halves of find-in-document: the case-insensitive match list with
 * wrap-around next/previous, and the offset-to-tree-path mapping for JSON and XML.
 */
class FindSupportTest {

    private static final String JSON = "{\n"
            + "  \"resourceType\" : \"Patient\",\n"
            + "  \"id\" : \"find-1\",\n"
            + "  \"name\" : [ {\n"
            + "    \"family\" : \"Smith\",\n"
            + "    \"given\" : [ \"Amy\" ]\n"
            + "  } ],\n"
            + "  \"address\" : [ {\n"
            + "    \"city\" : \"Springfield\"\n"
            + "  }, {\n"
            + "    \"city\" : \"Shelbyville\"\n"
            + "  } ],\n"
            + "  \"gender\" : \"female\"\n"
            + "}";

    private static final String XML = "<Patient xmlns=\"http://hl7.org/fhir\">"
            + "<id value=\"find-1\"/><name><family value=\"Smith\"/><given value=\"Amy\"/></name>"
            + "<address><city value=\"Springfield\"/></address>"
            + "<address><city value=\"Shelbyville\"/></address>"
            + "<gender value=\"female\"/></Patient>";

    @Test
    @DisplayName("TextMatcher counts case-insensitive non-overlapping matches and wraps")
    void matcherCountsAndWraps() {
        TextMatcher matcher = new TextMatcher();
        assertEquals(3, matcher.update("Smith smith SMITH", "smith"),
                "case must be ignored");
        assertEquals(1, matcher.current());
        assertEquals(0, matcher.currentOffset());
        assertTrue(matcher.next());
        assertEquals(2, matcher.current());
        assertEquals(6, matcher.currentOffset());
        assertTrue(matcher.next());
        assertEquals(3, matcher.current());
        assertEquals(12, matcher.currentOffset());
        assertTrue(matcher.next(), "next must wrap around");
        assertEquals(1, matcher.current());
        assertTrue(matcher.previous(), "previous must wrap around");
        assertEquals(3, matcher.current());

        assertEquals(2, matcher.update("aaaa", "aa"),
                "matches must not overlap");
        assertEquals(0, matcher.update("aaaa", "zzz"));
        assertEquals(0, matcher.current());
        assertEquals(-1, matcher.currentOffset());
        assertFalse(matcher.next());
        assertFalse(matcher.previous());
    }

    @Test
    @DisplayName("A JSON offset maps to the resource tree path of the field at that offset")
    void jsonOffsetMapsToTreePath() {
        assertEquals(List.of("Patient.address[0].city"),
                TextPathIndex.jsonCandidatesAt(JSON, JSON.indexOf("Springfield")));
        assertEquals(List.of("Patient.address[1].city"),
                TextPathIndex.jsonCandidatesAt(JSON, JSON.indexOf("Shelbyville")));
        assertEquals(List.of("Patient.name[0].family"),
                TextPathIndex.jsonCandidatesAt(JSON, JSON.indexOf("Smith")));
        assertEquals(List.of("Patient.name[0].given[0]"),
                TextPathIndex.jsonCandidatesAt(JSON, JSON.indexOf("Amy")));
        assertEquals(List.of("Patient.gender"),
                TextPathIndex.jsonCandidatesAt(JSON, JSON.indexOf("female")));
        assertEquals(List.of("Patient"),
                TextPathIndex.jsonCandidatesAt(JSON, 0),
                "the start of the document belongs to the resource root");
    }

    @Test
    @DisplayName("An XML offset maps to indexed and plain tree path candidates")
    void xmlOffsetMapsToCandidates() {
        List<String> smith = TextPathIndex.xmlCandidatesAt(XML, XML.indexOf("Smith"));
        assertEquals("Patient.name[0].family[0]", smith.get(0));
        assertEquals("Patient.name[0].family", smith.get(1));

        List<String> shelbyville = TextPathIndex.xmlCandidatesAt(XML, XML.indexOf("Shelbyville"));
        assertEquals("Patient.address[1].city[0]", shelbyville.get(0),
                "the second address is index 1 among its siblings");
        assertEquals("Patient.address[1].city", shelbyville.get(1));

        assertEquals(List.of("Patient"), TextPathIndex.xmlCandidatesAt(XML, 0));
    }
}
