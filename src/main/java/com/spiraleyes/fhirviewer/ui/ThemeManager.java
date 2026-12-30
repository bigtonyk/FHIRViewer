package com.spiraleyes.fhirviewer.ui;

import java.net.URL;
import java.util.List;

import atlantafx.base.theme.CupertinoDark;
import atlantafx.base.theme.CupertinoLight;
import atlantafx.base.theme.Dracula;
import atlantafx.base.theme.NordDark;
import atlantafx.base.theme.NordLight;
import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;

import javafx.scene.Scene;

/**
 * Applies the application theme to a {@link Scene}.
 *
 * <p>The base look is provided by an AtlantaFX theme; application specific
 * styling lives in <code>/css/app.css</code> plus a small token sheet
 * (<code>/css/light.css</code> for light themes, <code>/css/dark.css</code>
 * for dark themes) whose values derive from the palette of the applied
 * theme, so every theme keeps its own colors. The theme can be switched at
 * runtime; doing so replaces the stylesheets on the scene, which restyles
 * the whole application.</p>
 */
public final class ThemeManager {

    /** Supported application themes. */
    public enum Theme {
        /** Professional light theme (the default). */
        PRIMER_LIGHT("Primer Light", false,
                new PrimerLight().getUserAgentStylesheet(),
                "#f6f8fa", "#24292f", "#57606a"),
        /** Professional dark theme. */
        PRIMER_DARK("Primer Dark", true,
                new PrimerDark().getUserAgentStylesheet(),
                "#010409", "#c9d1d9", "#8b949e"),
        /** Cool, blue based light theme. */
        NORD_LIGHT("Nord Light", false,
                new NordLight().getUserAgentStylesheet(),
                "#e5e9f0", "#2e3440", "#4c566a"),
        /** Cool, blue based dark theme. */
        NORD_DARK("Nord Dark", true,
                new NordDark().getUserAgentStylesheet(),
                "#232730", "#eceff4", "#979fae"),
        /** macOS inspired light theme. */
        CUPERTINO_LIGHT("Cupertino Light", false,
                new CupertinoLight().getUserAgentStylesheet(),
                "#f2f2f7", "#000000", "#636366"),
        /** macOS inspired dark theme. */
        CUPERTINO_DARK("Cupertino Dark", true,
                new CupertinoDark().getUserAgentStylesheet(),
                "#0b0b0c", "#ffffff", "#aeaeb2"),
        /** Vibrant dark theme with a purple accent. */
        DRACULA("Dracula", true,
                new Dracula().getUserAgentStylesheet(),
                "#181920", "#f8f8f2", "#bfbfc3");

        private final String displayName;
        private final boolean dark;
        private final String userAgentStylesheet;
        private final String backgroundColor;
        private final String textColor;
        private final String mutedTextColor;

        Theme(String displayName, boolean dark, String userAgentStylesheet,
                String backgroundColor, String textColor, String mutedTextColor) {
            this.displayName = displayName;
            this.dark = dark;
            this.userAgentStylesheet = userAgentStylesheet;
            this.backgroundColor = backgroundColor;
            this.textColor = textColor;
            this.mutedTextColor = mutedTextColor;
        }

        /** The human readable name shown in menus, for example <code>Nord Light</code>. */
        public String getDisplayName() {
            return displayName;
        }

        /** True when this is a dark theme. */
        public boolean isDark() {
            return dark;
        }

        /** The AtlantaFX user agent stylesheet URL. */
        String getUserAgentStylesheet() {
            return userAgentStylesheet;
        }

        /**
         * The theme's window background colour, taken from the AtlantaFX palette's
         * {@code -color-bg-inset}. The early loading screen paints with it before any
         * stylesheet is loaded.
         */
        public String getBackgroundColor() {
            return backgroundColor;
        }

        /** The theme's main text colour, from {@code -color-fg-default}. */
        public String getTextColor() {
            return textColor;
        }

        /** The theme's secondary text colour, from {@code -color-fg-muted}. */
        public String getMutedTextColor() {
            return mutedTextColor;
        }

        /**
         * Maps a saved constant name, such as {@code DRACULA}, to a theme. A blank or
         * unknown name, such as one left by an older version, gives {@link #PRIMER_LIGHT}.
         */
        public static Theme fromName(String savedName) {
            if (savedName == null || savedName.isBlank()) {
                return PRIMER_LIGHT;
            }
            try {
                return valueOf(savedName.trim());
            } catch (IllegalArgumentException unknown) {
                return PRIMER_LIGHT;
            }
        }
    }

    private static final String APP_STYLESHEET = "/css/app.css";
    private static final String LIGHT_STYLESHEET = "/css/light.css";
    private static final String DARK_STYLESHEET = "/css/dark.css";

    private Theme current;

    /** Creates a manager on the default light theme. */
    public ThemeManager() {
        this(Theme.PRIMER_LIGHT);
    }

    /** Creates a manager already on the given theme, for example the saved theme at startup. */
    public ThemeManager(Theme initial) {
        this.current = initial == null ? Theme.PRIMER_LIGHT : initial;
    }

    /**
     * Applies the given theme to the scene: the AtlantaFX base theme plus the
     * application stylesheets. Applying a theme again at runtime restyles
     * every control in the scene.
     */
    public void apply(Scene scene, Theme theme) {
        current = theme == null ? Theme.PRIMER_LIGHT : theme;
        javafx.application.Application.setUserAgentStylesheet(current.getUserAgentStylesheet());
        scene.getStylesheets().setAll(stylesheets());
    }

    /**
     * The stylesheet list for a scene or a dialog pane: the application styles
     * plus the token sheet of the current theme. Dialogs live in their own
     * scene, so the About and error dialogs use this to pick up the design
     * tokens (<code>-surface</code>, <code>-text-strong</code>, ...) as well.
     */
    public List<String> stylesheets() {
        return List.of(
                stylesheet(APP_STYLESHEET),
                stylesheet(current.isDark() ? DARK_STYLESHEET : LIGHT_STYLESHEET));
    }

    /** The theme currently applied. */
    public Theme current() {
        return current;
    }

    /** True while a dark theme is active. */
    public boolean isDark() {
        return current.isDark();
    }

    private String stylesheet(String resource) {
        URL url = getClass().getResource(resource);
        if (url == null) {
            throw new IllegalStateException("Stylesheet not found on the class path: " + resource);
        }
        return url.toExternalForm();
    }
}
