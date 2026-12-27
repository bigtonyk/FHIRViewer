package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.spiraleyes.fhirviewer.ui.ThemeManager.Theme;

/**
 * Tests the theme lookup used at startup and the per-theme colours the loading screen
 * paints with before any stylesheet exists.
 */
class ThemeManagerTest {

    @Test
    @DisplayName("A saved theme name maps to its theme; blank or unknown names give Primer Light")
    void fromNameMapsSavedNames() {
        assertEquals(Theme.DRACULA, Theme.fromName("DRACULA"));
        assertEquals(Theme.NORD_DARK, Theme.fromName(" NORD_DARK "));
        assertEquals(Theme.PRIMER_LIGHT, Theme.fromName(null));
        assertEquals(Theme.PRIMER_LIGHT, Theme.fromName(""));
        assertEquals(Theme.PRIMER_LIGHT, Theme.fromName("NOT_A_THEME"));
    }

    @Test
    @DisplayName("A theme manager starts on Primer Light unless given a theme")
    void managerStartsOnGivenTheme() {
        assertEquals(Theme.PRIMER_LIGHT, new ThemeManager().current());
        assertEquals(Theme.DRACULA, new ThemeManager(Theme.DRACULA).current());
        assertTrue(new ThemeManager(Theme.DRACULA).isDark());
        assertEquals(Theme.PRIMER_LIGHT, new ThemeManager(null).current());
    }

    @Test
    @DisplayName("Every theme has its own palette colours for the loading screen")
    void eachThemeHasItsOwnColours() {
        Set<String> backgrounds = new HashSet<>();
        for (Theme theme : Theme.values()) {
            String background = theme.getBackgroundColor();
            assertTrue(background.matches("#[0-9a-fA-F]{6}"),
                    theme + " background must be a hex colour: " + background);
            assertTrue(theme.getTextColor().matches("#[0-9a-fA-F]{6}"),
                    theme + " text colour must be a hex colour");
            assertTrue(theme.getMutedTextColor().matches("#[0-9a-fA-F]{6}"),
                    theme + " muted colour must be a hex colour");
            assertTrue(backgrounds.add(background.toLowerCase()),
                    theme + " must not reuse another theme's background");
            assertTrue(!theme.getTextColor().equalsIgnoreCase(background),
                    theme + " text must differ from its background");
        }
    }

    @Test
    @DisplayName("Dark themes have a dark loading background and light text")
    void darkThemesAreDarkAndLightThemesAreLight() {
        for (Theme theme : Theme.values()) {
            double background = luminance(theme.getBackgroundColor());
            double text = luminance(theme.getTextColor());
            if (theme.isDark()) {
                assertTrue(background < 0.2,
                        theme + " background must be dark: " + theme.getBackgroundColor());
                assertTrue(text > 0.6,
                        theme + " text must be light: " + theme.getTextColor());
            } else {
                assertTrue(background > 0.8,
                        theme + " background must be light: " + theme.getBackgroundColor());
                assertTrue(text < 0.35,
                        theme + " text must be dark: " + theme.getTextColor());
            }
        }
        assertNotEquals(Theme.PRIMER_DARK.getBackgroundColor(),
                Theme.PRIMER_LIGHT.getBackgroundColor());
    }

    private static double luminance(String hex) {
        int rgb = Integer.parseInt(hex.substring(1), 16);
        double red = ((rgb >> 16) & 0xff) / 255.0;
        double green = ((rgb >> 8) & 0xff) / 255.0;
        double blue = (rgb & 0xff) / 255.0;
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
    }
}
