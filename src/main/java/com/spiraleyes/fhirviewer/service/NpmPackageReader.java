// Copyright (c) 2026 FHIRViewer contributors. SPDX-License-Identifier: GPL-3.0-only.
package com.spiraleyes.fhirviewer.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.hl7.fhir.utilities.json.model.JsonObject;
import org.hl7.fhir.utilities.json.model.JsonProperty;
import org.hl7.fhir.utilities.npm.NpmPackage;

/**
 * Reads FHIR NPM package archives (.tgz): the package.json metadata, the
 * declared dependencies and the conformance resources they carry.
 *
 * <p>Deliberately free of any {@code FhirContext}: the package installer needs
 * dependency metadata before a validation context exists, so parsing of
 * resources into FHIR model objects happens in {@link IgPackageManager}.</p>
 */
public final class NpmPackageReader {

    private static final Logger logger = LoggerFactory.getLogger(NpmPackageReader.class);

    /** Largest compressed package archive accepted. */
    public static final long MAX_ARCHIVE_BYTES = 128L * 1024 * 1024;

    /** Largest number of tar entries accepted in one package archive. */
    public static final int MAX_ARCHIVE_ENTRIES = 10_000;

    /** Total uncompressed bytes accepted while scanning the archive. */
    private static final long MAX_UNCOMPRESSED_BYTES = 512L * 1024 * 1024;

    /** Largest PAX extended header accepted while scanning. */
    private static final long MAX_PAX_HEADER_BYTES = 1024L * 1024;

    private static final int TAR_BLOCK_BYTES = 512;

    private NpmPackageReader() {
    }

    /**
     * Package identity as declared in package.json.
     *
     * @param name         the official FHIR package id, for example {@code hl7.fhir.us.core}
     * @param version      the exact package version, for example {@code 9.0.0}
     * @param fhirVersion  the FHIR version the package targets, for example {@code 4.0.1}
     * @param canonical    the declared canonical base
     * @param description  the human readable description
     * @param dependencies declared dependency keys, each {@code name} or {@code name#version}
     */
    public record PackageMetadata(String name, String version, String fhirVersion,
            String canonical, String description, List<String> dependencies) {

        public PackageMetadata {
            dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        }
    }

    /**
     * Parses an archive. The returned {@link NpmPackage} keeps its content in
     * memory, so the stream can be closed by the caller.
     *
     * @throws IOException when the stream is not a readable NPM package
     */
    public static NpmPackage read(InputStream in) throws IOException {
        byte[] archive = readArchive(in);
        validateArchive(archive);
        NpmPackage npm;
        try {
            npm = NpmPackage.fromPackage(new ByteArrayInputStream(archive));
        } catch (RuntimeException e) {
            throw new IOException("Not a readable FHIR NPM package: " + e.getMessage(), e);
        }
        if (!npm.getFolders().containsKey("package")) {
            throw new IOException("Not a FHIR NPM package: no 'package' folder in the archive");
        }
        return npm;
    }

    /** Reads the archive while enforcing the compressed size cap. */
    private static byte[] readArchive(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_ARCHIVE_BYTES) {
                throw new IOException("Package archive is larger than "
                        + (MAX_ARCHIVE_BYTES / (1024 * 1024)) + " MB");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /** Scans the gzip/tar entry headers before the archive is handed to FHIR parsing. */
    private static void validateArchive(byte[] archive) throws IOException {
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(archive))) {
            byte[] header = new byte[TAR_BLOCK_BYTES];
            int entries = 0;
            long totalUncompressed = 0;
            Long pendingSize = null;
            Long globalSize = null;
            while (true) {
                int read = readHeader(gzip, header);
                if (read == 0) {
                    return;
                }
                if (read < header.length) {
                    throw new IOException("Package archive has an incomplete tar header");
                }
                if (isZeroBlock(header)) {
                    checkTrailingData(gzip, totalUncompressed);
                    return;
                }
                entries++;
                if (entries > MAX_ARCHIVE_ENTRIES) {
                    throw new IOException("Package archive exceeds entry limit of "
                            + MAX_ARCHIVE_ENTRIES);
                }
                long headerSize = tarSize(header);
                char type = (char) header[156];
                boolean paxHeader = type == 'x' || type == 'g';
                boolean metadata = paxHeader || type == 'L' || type == 'K';
                long size = metadata ? headerSize
                        : pendingSize != null ? pendingSize
                        : globalSize != null ? globalSize : headerSize;
                if (size > MAX_UNCOMPRESSED_BYTES - totalUncompressed) {
                    throw new IOException("Package archive expands beyond the accepted size");
                }
                totalUncompressed += size;
                if (paxHeader) {
                    if (size > MAX_PAX_HEADER_BYTES) {
                        throw new IOException("Package archive has an oversized extended header");
                    }
                    byte[] payload = readFully(gzip, (int) size);
                    Long override = paxSize(payload);
                    skipFully(gzip, padding(size));
                    if (override != null) {
                        if (type == 'g') {
                            globalSize = override;
                        } else {
                            pendingSize = override;
                        }
                    }
                } else {
                    if (!metadata) {
                        pendingSize = null;
                    }
                    skipFully(gzip, size + padding(size));
                }
            }
        }
    }

    /** Rejects hidden entries or payload after the tar end marker. */
    private static void checkTrailingData(InputStream in, long usedBytes) throws IOException {
        byte[] buffer = new byte[8192];
        long trailing = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            for (int i = 0; i < read; i++) {
                if (buffer[i] != 0) {
                    throw new IOException("Package archive has data after its end marker");
                }
            }
            trailing += read;
            if (trailing > MAX_UNCOMPRESSED_BYTES - usedBytes) {
                throw new IOException("Package archive expands beyond the accepted size");
            }
        }
    }

    private static long padding(long size) {
        return (TAR_BLOCK_BYTES - (size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES;
    }

    private static byte[] readFully(InputStream in, int bytes) throws IOException {
        byte[] data = new byte[bytes];
        int offset = 0;
        while (offset < bytes) {
            int read = in.read(data, offset, bytes - offset);
            if (read < 0) {
                throw new IOException("Package archive ended before its extended header did");
            }
            offset += read;
        }
        return data;
    }

    /** Reads a PAX size override from one extended header's payload. */
    private static Long paxSize(byte[] payload) throws IOException {
        Long override = null;
        int position = 0;
        while (position < payload.length) {
            int space = position;
            while (space < payload.length && payload[space] != ' ') {
                space++;
            }
            if (space == position || space >= payload.length) {
                throw invalidPaxHeader();
            }
            int length;
            try {
                length = Integer.parseInt(new String(payload, position, space - position,
                        StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                throw invalidPaxHeader();
            }
            if (length <= 0 || length > payload.length - position) {
                throw invalidPaxHeader();
            }
            int end = position + length;
            if (payload[end - 1] != '\n') {
                throw invalidPaxHeader();
            }
            int separator = space + 1;
            while (separator < end - 1 && payload[separator] != '=') {
                separator++;
            }
            if (separator == space + 1 || separator >= end - 1) {
                throw invalidPaxHeader();
            }
            String key = new String(payload, space + 1, separator - space - 1,
                    StandardCharsets.UTF_8);
            if ("size".equals(key)) {
                if (override != null) {
                    throw invalidPaxHeader();
                }
                String value = new String(payload, separator + 1,
                        end - 1 - separator - 1, StandardCharsets.UTF_8);
                try {
                    override = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    throw invalidPaxHeader();
                }
                if (override < 0) {
                    throw invalidPaxHeader();
                }
            }
            position = end;
        }
        return override;
    }

    private static IOException invalidPaxHeader() {
        return new IOException("Package archive has an invalid extended header");
    }

    private static int readHeader(InputStream in, byte[] header) throws IOException {
        int offset = 0;
        while (offset < header.length) {
            int read = in.read(header, offset, header.length - offset);
            if (read < 0) {
                return offset;
            }
            offset += read;
        }
        return offset;
    }

    private static boolean isZeroBlock(byte[] header) {
        for (byte b : header) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static long tarSize(byte[] header) throws IOException {
        String field = new String(header, 124, 12, StandardCharsets.US_ASCII);
        int end = 0;
        while (end < field.length() && field.charAt(end) != 0
                && field.charAt(end) != ' ') {
            end++;
        }
        String digits = field.substring(0, end);
        if (digits.isEmpty()) {
            return 0;
        }
        try {
            long size = Long.parseLong(digits, 8);
            if (size < 0) {
                throw new IOException("Package archive has an invalid entry size");
            }
            return size;
        } catch (NumberFormatException e) {
            throw new IOException("Package archive has an invalid entry size", e);
        }
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        byte[] discard = new byte[8192];
        while (remaining > 0) {
            int read = in.read(discard, 0, (int) Math.min(discard.length, remaining));
            if (read < 0) {
                throw new IOException("Package archive ended before its entries did");
            }
            remaining -= read;
        }
    }

    /** Parses an archive from disk. */
    public static NpmPackage read(Path packageFile) throws IOException {
        if (!Files.exists(packageFile)) {
            throw new IOException("Package file not found: " + packageFile);
        }
        if (Files.size(packageFile) > MAX_ARCHIVE_BYTES) {
            throw new IOException("Package archive is larger than "
                    + (MAX_ARCHIVE_BYTES / (1024 * 1024)) + " MB");
        }
        try (InputStream in = Files.newInputStream(packageFile)) {
            return read(in);
        }
    }

    /** Metadata only, without keeping the archive. */
    public static PackageMetadata readMetadata(Path packageFile) throws IOException {
        return metadataOf(read(packageFile));
    }

    /** The metadata declared by a parsed package. */
    public static PackageMetadata metadataOf(NpmPackage npm) {
        String name = safe(npm.name());
        String version = safe(npm.version());
        String canonical = safe(npm.canonical());
        if (canonical.isEmpty()) {
            canonical = name;
        }
        return new PackageMetadata(name, version, fhirVersionOf(npm, canonical),
                canonical, safe(npm.description()), dependenciesOf(npm));
    }

    /** Dependency keys ({@code name} or {@code name#version}) declared in package.json. */
    public static List<String> dependenciesOf(NpmPackage npm) {
        JsonObject packageJson = npm.getNpm();
        if (packageJson == null || !packageJson.hasObject("dependencies")) {
            return List.of();
        }
        List<String> keys = new ArrayList<>();
        for (JsonProperty property : packageJson.getJsonObject("dependencies").getProperties()) {
            String name = property.getName();
            String version = property.getValue() == null
                    ? null
                    : property.getValue().asString();
            keys.add(name.contains("#") || version == null || version.isBlank()
                    ? name
                    : name + "#" + version.trim());
        }
        return keys;
    }

    /**
     * The FHIR version a package targets. {@code NpmPackage.fhirVersion()}
     * throws when package.json declares neither {@code fhirVersions} nor a
     * core dependency, so the raw fields are read first and the accessor is
     * only used as a fallback.
     */
    private static String fhirVersionOf(NpmPackage npm, String canonical) {
        JsonObject packageJson = npm.getNpm();
        if (packageJson != null) {
            var array = packageJson.getJsonArray("fhirVersions");
            if (array != null && array.size() != null && array.size() > 0) {
                String first = array.get(0).asString();
                if (first != null && !first.isBlank()) {
                    return first;
                }
            }
            String single = packageJson.asString("fhirVersion");
            if (single != null && !single.isBlank()) {
                return single;
            }
        }
        try {
            return safe(npm.fhirVersion());
        } catch (RuntimeException e) {
            logger.debug("Package " + canonical + " declares no FHIR version: " + e.getMessage());
            return "";
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
