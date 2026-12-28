package com.spiraleyes.fhirviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.service.ValidationReportFileWriter.Result;

/** Saving export text to a file as UTF-8 and reporting failures as a result. */
class ValidationReportFileWriterTest {

    @Test
    void writesUtf8ContentAndCreatesMissingParent(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("reports").resolve("validation.html");

        Result result = ValidationReportFileWriter.write(target, "<p>caf\u00e9 \u2014 valid</p>");

        assertTrue(result.success(), result.error());
        assertEquals("", result.error());
        assertEquals("<p>caf\u00e9 \u2014 valid</p>",
                Files.readString(target, StandardCharsets.UTF_8));
        assertTrue(Files.exists(target));
    }

    @Test
    void replacesAnExistingFile(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("report.csv");
        Files.writeString(target, "old", StandardCharsets.UTF_8);

        Result result = ValidationReportFileWriter.write(target, "new");

        assertTrue(result.success(), result.error());
        assertEquals("new", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    void reportsIoFailureAsAResultWithoutThrowing(@TempDir Path dir) throws IOException {
        Path blocker = dir.resolve("not-a-directory");
        Files.writeString(blocker, "x", StandardCharsets.UTF_8);
        Path target = blocker.resolve("report.json");

        Result result = ValidationReportFileWriter.write(target, "{}");

        assertFalse(result.success());
        assertFalse(result.error().isBlank(), "a readable error reason is expected");
    }

    @Test
    void reportsMissingTargetAsAResult() {
        Result result = ValidationReportFileWriter.write(null, "text");

        assertFalse(result.success());
        assertFalse(result.error().isBlank());
    }
}
