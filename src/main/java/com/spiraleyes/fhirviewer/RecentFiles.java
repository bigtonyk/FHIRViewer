package com.spiraleyes.fhirviewer;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * The files opened most recently, kept as paths only.
 *
 * <p>Stored in {@link Preferences} so the list survives a restart. Only the path text is
 * written: no content, no credentials and no tokens belong here.</p>
 */
public final class RecentFiles {

    /** The preference node this class owns. */
    public static final String PREFERENCES_NODE = "com/spiraleyes/fhirviewer/recent";

    /** The most paths kept; older ones drop off the end. */
    public static final int MAX_ENTRIES = 10;

    private static final String KEY_COUNT = "count";
    private static final String KEY_PATH_PREFIX = "path.";

    private final Preferences prefs;

    /** Opens the application's recent-files preference node. */
    public RecentFiles() {
        this(Preferences.userRoot().node(PREFERENCES_NODE));
    }

    /** Uses an explicit node, for tests. */
    RecentFiles(Preferences prefs) {
        this.prefs = Objects.requireNonNull(prefs, "prefs");
    }

    /**
     * The recent paths, most recent first.
     *
     * <p>An unreadable store or a hand-edited bad entry is skipped, not a reason to fail.</p>
     */
    public List<Path> list() {
        List<Path> paths = new ArrayList<>();
        try {
            int count = Math.min(Math.max(prefs.getInt(KEY_COUNT, 0), 0), MAX_ENTRIES);
            for (int index = 0; index < count; index++) {
                String stored = prefs.get(KEY_PATH_PREFIX + index, null);
                if (stored == null || stored.isBlank()) {
                    continue;
                }
                try {
                    paths.add(Path.of(stored));
                } catch (InvalidPathException unusable) {
                    // Skip an entry that is no longer a valid path.
                }
            }
        } catch (RuntimeException unavailable) {
            return List.of();
        }
        return List.copyOf(paths);
    }

    /**
     * Records a file as the most recent. A path already in the list moves to the front
     * instead of appearing twice.
     */
    public void add(Path path) {
        Objects.requireNonNull(path, "path");
        Path absolute = path.toAbsolutePath().normalize();
        List<Path> kept = new ArrayList<>();
        kept.add(absolute);
        for (Path existing : list()) {
            if (kept.size() >= MAX_ENTRIES) {
                break;
            }
            if (!existing.toAbsolutePath().normalize().equals(absolute)) {
                kept.add(existing);
            }
        }
        write(kept);
    }

    private void write(List<Path> paths) {
        try {
            int previous = prefs.getInt(KEY_COUNT, 0);
            for (int index = 0; index < paths.size(); index++) {
                prefs.put(KEY_PATH_PREFIX + index, paths.get(index).toString());
            }
            for (int index = paths.size(); index < previous; index++) {
                prefs.remove(KEY_PATH_PREFIX + index);
            }
            prefs.putInt(KEY_COUNT, paths.size());
            prefs.flush();
        } catch (RuntimeException | BackingStoreException ignored) {
            // The list stays usable for this session even if the store cannot save it now.
        }
    }
}
