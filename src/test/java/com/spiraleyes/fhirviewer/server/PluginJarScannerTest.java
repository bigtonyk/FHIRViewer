package com.spiraleyes.fhirviewer.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests the resource limits applied while scanning plugin jars. */
class PluginJarScannerTest {

    @Test
    @DisplayName("A folder scan inspects no more than the jar cap")
    void scanStopsAtJarCap(@TempDir Path dir) throws IOException {
        for (int i = 0; i < PluginJarScanner.MAX_JARS + 5; i++) {
            Files.writeString(dir.resolve("plugin-" + i + ".jar"), "not a jar");
        }

        List<PluginJarScanner.ScannedJar> scanned = PluginJarScanner.scan(dir);

        assertEquals(PluginJarScanner.MAX_JARS, scanned.size());
    }

    @Test
    @DisplayName("A folder scan stops reading entries at the jar cap before sorting")
    void scanStopsReadingBeforeSorting(@TempDir Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < PluginJarScanner.MAX_JARS + 20; i++) {
            files.add(Files.writeString(dir.resolve("plugin-" + i + ".jar"), "not a jar"));
        }
        AtomicInteger read = new AtomicInteger();
        List<PluginJarScanner.ScannedJar> scanned = PluginJarScanner.scanEntries(
                files.stream().peek(path -> read.incrementAndGet()));

        assertEquals(PluginJarScanner.MAX_JARS, scanned.size());
        assertEquals(PluginJarScanner.MAX_JARS, read.get(),
                "scan must stop reading directory entries before sorting all jars");
    }

    @Test
    @DisplayName("An oversized jar file is refused without opening it")
    void oversizedJarIsRefused(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("huge.jar");
        try (RandomAccessFile random = new RandomAccessFile(jar.toFile(), "rw")) {
            random.setLength(PluginJarScanner.MAX_JAR_BYTES + 1);
        }

        PluginJarScanner.ScannedJar result = PluginJarScanner.inspect(jar);

        assertTrue(result.note().contains("too large"), result.note());
        assertTrue(result.declaredClasses().isEmpty());
    }

    @Test
    @DisplayName("An oversized service declaration is refused")
    void oversizedServiceEntryIsRefused(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("large-service.jar");
        String service = "META-INF/services/" + FhirServerPlugin.class.getName();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(service));
            byte[] bytes = new byte[PluginJarScanner.MAX_SERVICE_ENTRY_BYTES + 1];
            java.util.Arrays.fill(bytes, (byte) 'x');
            out.write(bytes);
            out.closeEntry();
        }

        PluginJarScanner.ScannedJar result = PluginJarScanner.inspect(jar);

        assertTrue(result.note().contains("too large"), result.note());
        assertTrue(result.declaredClasses().isEmpty());
    }

    @Test
    @DisplayName("A service declaration naming too many plugin classes is refused")
    void tooManyDeclaredClassesAreRefused(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("many-classes.jar");
        String service = "META-INF/services/" + FhirServerPlugin.class.getName();
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i <= PluginJarScanner.MAX_DECLARED_CLASSES; i++) {
            lines.append("com.example.Plugin").append(i).append('\n');
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(service));
            out.write(lines.toString().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }

        PluginJarScanner.ScannedJar result = PluginJarScanner.inspect(jar);

        assertTrue(result.note().contains("too many"), result.note());
        assertTrue(result.declaredClasses().isEmpty());
    }
}
