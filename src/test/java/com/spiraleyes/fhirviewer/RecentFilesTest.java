package com.spiraleyes.fhirviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.prefs.Preferences;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecentFilesTest {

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
    @DisplayName("The recent list starts empty")
    void startsEmpty() {
        assertTrue(new RecentFiles(node).list().isEmpty(),
                "a new store must have no recent files");
    }

    @Test
    @DisplayName("Added paths are kept newest first and survive a restart")
    void pathsPersistNewestFirst(@TempDir Path tempDir) {
        Path first = tempDir.resolve("first.json");
        Path second = tempDir.resolve("second.xml");
        RecentFiles recent = new RecentFiles(node);
        recent.add(first);
        recent.add(second);

        assertEquals(List.of(second.toAbsolutePath().normalize(), first.toAbsolutePath().normalize()),
                new RecentFiles(node).list(),
                "a new instance on the same node must see the paths, newest first");
    }

    @Test
    @DisplayName("Adding a path again moves it to the front without duplicates")
    void addingAgainMovesToFront(@TempDir Path tempDir) {
        Path first = tempDir.resolve("first.json");
        Path second = tempDir.resolve("second.xml");
        RecentFiles recent = new RecentFiles(node);
        recent.add(first);
        recent.add(second);
        recent.add(first);

        assertEquals(List.of(first.toAbsolutePath().normalize(), second.toAbsolutePath().normalize()),
                recent.list(),
                "the repeated path must appear once, at the front");
    }

    @Test
    @DisplayName("Only the newest paths are kept and only path text is stored")
    void keepsOnlyNewestPaths(@TempDir Path tempDir) {
        RecentFiles recent = new RecentFiles(node);
        Path newest = null;
        for (int index = 0; index <= RecentFiles.MAX_ENTRIES; index++) {
            Path file = tempDir.resolve("file-" + index + ".json");
            recent.add(file);
            newest = file;
        }

        List<Path> stored = recent.list();
        assertEquals(RecentFiles.MAX_ENTRIES, stored.size(),
                "the list must be capped at " + RecentFiles.MAX_ENTRIES);
        assertEquals(newest.toAbsolutePath().normalize(), stored.get(0));
        assertTrue(recent.list().stream().noneMatch(path ->
                        path.getFileName().toString().equals("file-0.json")),
                "the oldest path must drop off the end");

        // Every stored value is a path, and nothing else: no file content, no secrets.
        try {
            for (String key : node.keys()) {
                if (key.startsWith("path.")) {
                    assertEquals(Path.of(node.get(key, "")).toString(), node.get(key, ""),
                            "the value of " + key + " must be a path string");
                    assertTrue(node.get(key, "").startsWith(tempDir.toAbsolutePath().toString()),
                            "the stored value must point at the added file: " + node.get(key, ""));
                }
            }
        } catch (Exception problem) {
            throw new AssertionError("could not inspect the stored keys", problem);
        }
    }
}
