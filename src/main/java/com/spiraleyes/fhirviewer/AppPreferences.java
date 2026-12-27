package com.spiraleyes.fhirviewer;

import java.util.Objects;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * Small application-wide preferences that a later process must read before JavaFX starts.
 *
 * <p>Stored in {@link Preferences} rather than a window field so a second launch sees the
 * current choice.</p>
 */
public final class AppPreferences {

    /** The preference node this class owns. */
    public static final String PREFERENCES_NODE = "com/spiraleyes/fhirviewer/app";

    private static final String KEY_ALLOW_MULTIPLE_WINDOWS = "allowMultipleWindows";
    private static final String KEY_THEME = "theme";

    private final Preferences prefs;

    /** Opens the application's own preference node. */
    public AppPreferences() {
        this(Preferences.userRoot().node(PREFERENCES_NODE));
    }

    /** Uses an explicit node, for tests. */
    AppPreferences(Preferences prefs) {
        this.prefs = Objects.requireNonNull(prefs, "prefs");
    }

    /**
     * True when new starts should open a new window instead of reusing the running one.
     * An unreadable store means false, which keeps the one-window default.
     */
    public boolean allowMultipleWindows() {
        try {
            return prefs.getBoolean(KEY_ALLOW_MULTIPLE_WINDOWS, false);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Sets whether new starts open a new window. */
    public void setAllowMultipleWindows(boolean allow) {
        prefs.putBoolean(KEY_ALLOW_MULTIPLE_WINDOWS, allow);
        flushQuietly();
    }

    /**
     * The theme chosen last time, as its {@code ThemeManager.Theme} constant name, or
     * {@code null} when no theme was saved. An unreadable store means {@code null}.
     */
    public String theme() {
        try {
            return prefs.get(KEY_THEME, null);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Saves the chosen theme constant name, for example {@code DRACULA}. */
    public void setTheme(String themeName) {
        prefs.put(KEY_THEME, themeName);
        flushQuietly();
    }

    private void flushQuietly() {
        try {
            prefs.flush();
        } catch (BackingStoreException ignored) {
            // The value is usable for this session even if the store cannot save it now.
        }
    }
}
