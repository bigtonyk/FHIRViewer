package com.spiraleyes.fhirviewer.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Writes export text from {@link ValidationReportExporter} to a file as UTF-8.
 *
 * <p>The file is written to a temporary sibling first and then moved into place,
 * so a failed write does not leave a half-written report. The parent directory is
 * created when it is missing. I/O errors are returned as a {@link Result}
 * instead of thrown.</p>
 */
public final class ValidationReportFileWriter {

    private ValidationReportFileWriter() {
    }

    /** Outcome of a write. On failure, {@code error} holds a short readable reason. */
    public record Result(boolean success, String error) {

        public Result {
            error = error == null ? "" : error;
        }

        public static Result ok() {
            return new Result(true, "");
        }

        public static Result failed(String error) {
            return new Result(false, error == null || error.isBlank() ? "Write failed." : error);
        }
    }

    /** Writes {@code content} to {@code target} as UTF-8 and reports the outcome. */
    public static Result write(Path target, String content) {
        if (target == null) {
            return Result.failed("No file was chosen.");
        }
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        Path temp = null;
        try {
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            temp = absolute.resolveSibling(absolute.getFileName().toString() + ".tmp");
            Files.writeString(temp, content == null ? "" : content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException noAtomicMove) {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
            return Result.ok();
        } catch (IOException | RuntimeException failure) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best effort cleanup; the original failure is the one to report.
                }
            }
            String message = failure.getMessage();
            return Result.failed(message == null || message.isBlank()
                    ? failure.getClass().getSimpleName()
                    : message);
        }
    }
}
