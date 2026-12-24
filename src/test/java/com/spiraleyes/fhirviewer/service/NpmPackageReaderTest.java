package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests the limits applied before an IG package archive is parsed. */
class NpmPackageReaderTest {

    @Test
    @DisplayName("A package archive larger than the compressed size cap is refused")
    void oversizedArchiveIsRefused(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("huge.tgz");
        try (RandomAccessFile random = new RandomAccessFile(file.toFile(), "rw")) {
            random.setLength(NpmPackageReader.MAX_ARCHIVE_BYTES + 1);
        }

        IOException failure = assertThrows(IOException.class,
                () -> NpmPackageReader.readMetadata(file));
        assertTrue(failure.getMessage().contains("larger than"), failure.getMessage());
    }

    @Test
    @DisplayName("A package archive with too many entries is refused before parsing")
    void tooManyEntriesAreRefused(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("many.tgz");
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(file))) {
            byte[] header = new byte[512];
            header[0] = 'p';
            for (int i = 0; i <= NpmPackageReader.MAX_ARCHIVE_ENTRIES; i++) {
                gzip.write(header);
            }
            gzip.write(new byte[1024]);
        }

        IOException failure = assertThrows(IOException.class,
                () -> NpmPackageReader.readMetadata(file));
        assertTrue(failure.getMessage().contains("entry limit"), failure.getMessage());
    }
}
