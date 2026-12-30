package com.spiraleyes.fhirviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.prefs.Preferences;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AppPreferencesTest {

    private Preferences node;

    @BeforeEach
    void setUp() {
        node = Preferences.userRoot().node(
                "com/spiraleyes/fhirviewer/test-" + UUID.randomUUID());
    }

    @AfterEach
    void tearDown() throws Exception {
        node.removeNode();
    }

    @Test
    void allowsMultipleWindowsIsOffByDefault() {
        assertFalse(new AppPreferences(node).allowMultipleWindows(),
                "the default must reuse the running window");
    }

    @Test
    void allowsMultipleWindowsPersistsAcrossReads() {
        AppPreferences preferences = new AppPreferences(node);
        preferences.setAllowMultipleWindows(true);
        assertTrue(new AppPreferences(node).allowMultipleWindows(),
                "a second process reading the same node must see the setting");

        preferences.setAllowMultipleWindows(false);
        assertFalse(new AppPreferences(node).allowMultipleWindows());
    }

    @Test
    void themeIsUnsetByDefault() {
        assertNull(new AppPreferences(node).theme(),
                "no saved theme must fall back to the default theme");
    }

    @Test
    void themePersistsAcrossReads() {
        new AppPreferences(node).setTheme("DRACULA");
        assertEquals("DRACULA", new AppPreferences(node).theme(),
                "the next start must see the saved theme");
    }
}
