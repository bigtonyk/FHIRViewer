package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

import com.spiraleyes.fhirviewer.service.PackageRegistryService.PackageInfo;

/**
 * Tests npm-style packument parsing used to look up packages on
 * https://packages.fhir.org (no network access required).
 */
class PackageRegistryServiceTest {

    private static final String PACKUMENT = "{"
            + "\"name\": \"hl7.fhir.us.core\","
            + "\"description\": \"US Core Implementation Guide\","
            + "\"dist-tags\": {\"latest\": \"3.1.0\"},"
            + "\"versions\": {"
            + "  \"3.0.0\": {"
            + "    \"name\": \"hl7.fhir.us.core\","
            + "    \"version\": \"3.0.0\","
            + "    \"description\": \"None.\","
            + "    \"fhirVersion\": \"R4\","
            + "    \"dist\": {\"tarball\": \"https://packages.simplifier.net/hl7.fhir.us.core/3.0.0\"}"
            + "  },"
            + "  \"3.1.0\": {"
            + "    \"name\": \"hl7.fhir.us.core\","
            + "    \"version\": \"3.1.0\","
            + "    \"description\": \"Latest release\","
            + "    \"fhirVersion\": \"R4\","
            + "    \"dist\": {\"tarball\": \"https://packages.simplifier.net/hl7.fhir.us.core/3.1.0\"}"
            + "  }"
            + "}"
            + "}";

    @Test
    @DisplayName("Packument parses all versions, newest first")
    void parsePackumentReturnsNewestFirst() throws Exception {
        PackageRegistryService service = new PackageRegistryService();
        List<PackageInfo> results = service.parsePackument(PACKUMENT, null);

        assertEquals(2, results.size());
        assertEquals("3.1.0", results.get(0).getVersion());
        assertEquals("3.0.0", results.get(1).getVersion());
        assertEquals("hl7.fhir.us.core", results.get(0).getName());
        assertEquals("hl7.fhir.us.core", results.get(0).getTitle());
        assertEquals("R4", results.get(0).getFhirVersion());
        assertEquals("https://packages.simplifier.net/hl7.fhir.us.core/3.1.0",
                results.get(0).getDownloadUrl());
        assertEquals("Latest release", results.get(0).getDescription());
    }

    @Test
    @DisplayName("Version filter selects a single version")
    void parsePackumentFiltersByVersion() throws Exception {
        PackageRegistryService service = new PackageRegistryService();
        List<PackageInfo> results = service.parsePackument(PACKUMENT, "3.0.0");

        assertEquals(1, results.size());
        assertEquals("3.0.0", results.get(0).getVersion());
    }

    @Test
    @DisplayName("Placeholder version descriptions fall back to package description")
    void parsePackumentFallsBackToRootDescription() throws Exception {
        PackageRegistryService service = new PackageRegistryService();
        List<PackageInfo> results = service.parsePackument(PACKUMENT, "3.0.0");

        assertEquals("US Core Implementation Guide", results.get(0).getDescription());
    }

    @Test
    @DisplayName("Empty query returns no results without contacting the registry")
    void emptyQueryReturnsEmpty() {
        PackageRegistryService service = new PackageRegistryService();
        assertTrue(service.searchPackages(" ").isEmpty());
        assertTrue(service.searchPackages(null).isEmpty());
    }

    @Test
    @DisplayName("A package id or version that cannot be a file name is rejected")
    void fileNameRejectsAnythingThatIsNotAPackageIdOrVersion() {
        assertEquals("hl7.fhir.us.core-3.1.0.tgz",
                PackageRegistryService.fileNameOf(info("hl7.fhir.us.core", "3.1.0")));

        assertThrows(PackageRegistryService.PackageRegistryException.class,
                () -> PackageRegistryService.fileNameOf(info("../../evil", "1.0.0")));
        assertThrows(PackageRegistryService.PackageRegistryException.class,
                () -> PackageRegistryService.fileNameOf(info("hl7.fhir.us.core", "../../1.0.0")));
        assertThrows(PackageRegistryService.PackageRegistryException.class,
                () -> PackageRegistryService.fileNameOf(info("C:\\evil", "1.0.0")));
    }

    @Test
    @DisplayName("Registry metadata larger than the streaming cap is refused")
    void oversizedPackumentIsRefused() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(new byte[200]);
            }
        });
        server.start();
        try {
            PackageRegistryService service = new PackageRegistryService(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    HttpClient.newHttpClient(), 100, 100);
            PackageRegistryService.PackageRegistryException failure = assertThrows(
                    PackageRegistryService.PackageRegistryException.class,
                    () -> service.resolveVersion("example.ig", null, null));
            assertTrue(failure.getMessage().contains("larger than"), failure.getMessage());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("A package download larger than the streaming cap is refused and removed")
    void oversizedDownloadIsRefused(@TempDir Path dir) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            try {
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(new byte[200]);
                }
            } catch (IOException clientStopped) {
                // Expected once the cap is crossed.
            }
        });
        server.start();
        try {
            PackageRegistryService service = new PackageRegistryService(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    HttpClient.newHttpClient(), 100, 100);
            PackageInfo pkg = new PackageInfo("example.ig", "1.0.0", "Example", "", "R4",
                    "https://example.org/",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/pkg",
                    "example.ig", "", "0000000000000000000000000000000000000000");
            PackageRegistryService.PackageRegistryException failure = assertThrows(
                    PackageRegistryService.PackageRegistryException.class,
                    () -> service.downloadPackage(pkg, dir));
            assertTrue(failure.getMessage().contains("larger than"), failure.getMessage());
            assertFalse(Files.exists(dir.resolve("example.ig-1.0.0.tgz")));
            assertFalse(Files.exists(dir.resolve("example.ig-1.0.0.tgz.part")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Packument reads the published integrity hash and shasum")
    void parsePackumentReadsIntegrityAndShasum() throws Exception {
        String packument = "{\"name\": \"example.ig\", \"versions\": { \"1.0.0\": {"
                + "\"name\": \"example.ig\", \"version\": \"1.0.0\", \"fhirVersion\": \"R4\","
                + "\"dist\": { \"tarball\": \"https://example.org/pkg.tgz\","
                + "\"integrity\": \"sha512-AAAA\", \"shasum\": \"abcdef\" } } } }";
        List<PackageInfo> results = new PackageRegistryService().parsePackument(packument, null);

        assertEquals("sha512-AAAA", results.get(0).getIntegrity());
        assertEquals("abcdef", results.get(0).getShasum());
    }

    @Test
    @DisplayName("A plain HTTP download from a remote host is refused before any request")
    void plainHttpDownloadIsRefused(@TempDir Path dir) {
        PackageRegistryService service = new PackageRegistryService();
        PackageInfo pkg = new PackageInfo("example.ig", "1.0.0", "Example", "", "R4",
                "https://example.org/", "http://example.org/package.tgz", "example.ig",
                "sha512-AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA==",
                "");
        PackageRegistryService.PackageRegistryException failure = assertThrows(
                PackageRegistryService.PackageRegistryException.class,
                () -> service.downloadPackage(pkg, dir));
        assertTrue(failure.getMessage().contains("HTTPS"), failure.getMessage());
        assertFalse(Files.exists(dir.resolve("example.ig-1.0.0.tgz")));
    }

    @Test
    @DisplayName("A download is verified against the published integrity hash")
    void downloadVerifiesIntegrity(@TempDir Path dir) throws Exception {
        byte[] content = "package-bytes".getBytes(StandardCharsets.UTF_8);
        String base64Sha512 = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-512").digest(content));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(content);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/pkg";
        try {
            PackageRegistryService service = new PackageRegistryService(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    HttpClient.newHttpClient(), 1000, 1000);

            PackageInfo good = new PackageInfo("example.ig", "1.0.0", "Example", "", "R4",
                    "https://example.org/", url, "example.ig", "sha512-" + base64Sha512, "");
            Path saved = service.downloadPackage(good, dir);
            assertEquals("package-bytes", Files.readString(saved));

            // The expected hash does not match the bytes the server sends.
            byte[] wrong = new byte[content.length];
            PackageInfo mismatch = new PackageInfo("example.ig", "1.0.2", "Example", "", "R4",
                    "https://example.org/", url, "example.ig",
                    "sha512-" + Base64.getEncoder().encodeToString(
                            MessageDigest.getInstance("SHA-512").digest(wrong)),
                    "");
            PackageRegistryService.PackageRegistryException failure = assertThrows(
                    PackageRegistryService.PackageRegistryException.class,
                    () -> service.downloadPackage(mismatch, dir));
            assertTrue(failure.getMessage().contains("does not match"), failure.getMessage());
            assertFalse(Files.exists(dir.resolve("example.ig-1.0.2.tgz")));
            assertFalse(Files.exists(dir.resolve("example.ig-1.0.2.tgz.part")));

            PackageInfo noHash = new PackageInfo("example.ig", "1.0.3", "Example", "", "R4",
                    "https://example.org/", url, "example.ig");
            PackageRegistryService.PackageRegistryException refused = assertThrows(
                    PackageRegistryService.PackageRegistryException.class,
                    () -> service.downloadPackage(noHash, dir));
            assertTrue(refused.getMessage().contains("no integrity hash"), refused.getMessage());
            assertFalse(Files.exists(dir.resolve("example.ig-1.0.3.tgz")));
        } finally {
            server.stop(0);
        }
    }

    private static PackageInfo info(String packageId, String version) {
        return new PackageInfo(packageId, version, packageId, "", "R4",
                "https://example.org/" + packageId, "https://example.org/package.tgz", packageId);
    }
}
