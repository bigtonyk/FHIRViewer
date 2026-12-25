package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
    @DisplayName("A PAX size override beyond the expanded limit is refused")
    void paxSizeOverrideIsChecked(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pax-bypass.tgz");
        byte[] payload = paxRecord("size", String.valueOf(513L * 1024 * 1024))
                .getBytes(StandardCharsets.UTF_8);
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(file))) {
            gzip.write(tarHeader("PaxHeaders/package.json", 'x', payload.length));
            gzip.write(payload);
            gzip.write(new byte[padding(payload.length)]);
            gzip.write(tarHeader("package/package.json", '0', 0));
            gzip.write(new byte[1024]);
        }

        IOException failure = assertThrows(IOException.class,
                () -> NpmPackageReader.readMetadata(file));
        assertTrue(failure.getMessage().contains("expands beyond"), failure.getMessage());
    }

    @Test
    @DisplayName("A PAX header with two size records is refused")
    void duplicatePaxSizeIsRefused(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("duplicate-pax.tgz");
        String records = paxRecord("size", String.valueOf(513L * 1024 * 1024))
                + paxRecord("size", "0");
        byte[] payload = records.getBytes(StandardCharsets.UTF_8);
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(file))) {
            gzip.write(tarHeader("PaxHeaders/package.json", 'x', payload.length));
            gzip.write(payload);
            gzip.write(new byte[padding(payload.length)]);
            gzip.write(tarHeader("package/package.json", '0', 0));
            gzip.write(new byte[1024]);
        }

        IOException failure = assertThrows(IOException.class,
                () -> NpmPackageReader.readMetadata(file));
        assertTrue(failure.getMessage().contains("invalid extended header"), failure.getMessage());
    }

    @Test
    @DisplayName("Data after the tar end marker is refused")
    void trailingDataAfterEndMarkerIsRefused(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("trailing.tgz");
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(file))) {
            gzip.write(tarHeader("package/package.json", '0', 0));
            gzip.write(new byte[512]);
            gzip.write("hidden trailing entry".getBytes(StandardCharsets.US_ASCII));
        }

        IOException failure = assertThrows(IOException.class,
                () -> NpmPackageReader.readMetadata(file));
        assertTrue(failure.getMessage().contains("after its end marker"), failure.getMessage());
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

    private static byte[] tarHeader(String name, char type, long size) {
        byte[] header = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(nameBytes, 0, header, 0, Math.min(nameBytes.length, 100));
        writeOctal(header, 124, 12, size);
        header[156] = (byte) type;
        return header;
    }

    private static void writeOctal(byte[] header, int offset, int length, long value) {
        String octal = Long.toOctalString(value);
        Arrays.fill(header, offset, offset + length, (byte) '0');
        header[offset + length - 1] = 0;
        int start = offset + length - 1 - octal.length();
        for (int i = 0; i < octal.length(); i++) {
            header[start + i] = (byte) octal.charAt(i);
        }
    }

    private static String paxRecord(String key, String value) {
        String rest = " " + key + "=" + value + "\n";
        int length = rest.length() + 1;
        while (length != rest.length() + String.valueOf(length).length()) {
            length = rest.length() + String.valueOf(length).length();
        }
        return length + rest;
    }

    private static int padding(int length) {
        return (512 - (length % 512)) % 512;
    }
}
