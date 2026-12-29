package com.spiraleyes.fhirviewer.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/**
 * Small helpers for reading and writing resource files.
 */
public final class FileSupport {

    private static final char BYTE_ORDER_MARK = '\uFEFF';

    /** Largest text file read into memory; a FHIR resource far smaller than this. */
    public static final long MAX_TEXT_BYTES = 64L * 1024 * 1024;

    private FileSupport() {
        // static helpers
    }

    /**
     * Reads a file as UTF-8 text, stripping a leading byte order mark if present
     * (editors on Windows sometimes add one, and FHIR parsers reject it).
     */
    public static String readText(Path path) throws IOException {
        if (Files.size(path) > MAX_TEXT_BYTES) {
            throw new IOException("File is too large to open (limit "
                    + (MAX_TEXT_BYTES / (1024 * 1024)) + " MB): " + fileName(path));
        }
        return stripByteOrderMark(Files.readString(path, StandardCharsets.UTF_8));
    }

    /** Reads a classpath resource such as <code>/samples/patient-example.json</code>. */
    public static String readClasspathText(String resourcePath) throws IOException {
        try (InputStream stream = FileSupport.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IOException("Resource not found on the classpath: " + resourcePath);
            }
            return stripByteOrderMark(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * Writes text as UTF-8, creating parent directories when needed. The text goes to a
     * temporary file in the same directory first, so an interrupted write cannot truncate
     * or corrupt the existing file.
     */
    public static void writeText(Path path, String text) throws IOException {
        Path absolute = path.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temporary = path.resolveSibling(path.getFileName().toString() + ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException noAtomicMove) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Best effort cleanup; the original failure is the one to report.
            }
            throw failure;
        }
    }

    /**
     * Makes a file readable and writable by its owner only, where the file system supports
     * POSIX permissions. Best effort on other systems.
     */
    public static void restrictFileToOwner(Path path) {
        restrictToOwner(path, "rw-------");
    }

    /**
     * Makes a directory usable by its owner only, where the file system supports POSIX
     * permissions. Best effort on other systems.
     */
    public static void restrictDirectoryToOwner(Path path) {
        restrictToOwner(path, "rwx------");
    }

    private static void restrictToOwner(Path path, String permissions) {
        try {
            if (!Files.getFileStore(path).supportsFileAttributeView("posix")) {
                return;
            }
            Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString(permissions);
            Files.setPosixFilePermissions(path, ownerOnly);
        } catch (IOException | RuntimeException ignored) {
            // Best effort: a file system without POSIX permissions keeps its defaults.
        }
    }

    /** The file name of a path, or the full path when it has no name part. */
    public static String fileName(Path path) {
        Path name = path.getFileName();
        return name == null ? path.toString() : name.toString();
    }

    /**
     * Strips a leading byte order mark if present. Editors on Windows sometimes add
     * one, and FHIR parsers reject it.
     */
    public static String stripByteOrderMark(String text) {
        if (text != null && !text.isEmpty() && text.charAt(0) == BYTE_ORDER_MARK) {
            return text.substring(1);
        }
        return text;
    }
}