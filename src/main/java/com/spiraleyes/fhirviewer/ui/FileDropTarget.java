package com.spiraleyes.fhirviewer.ui;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import javafx.scene.Node;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;

/**
 * Opens a file dropped onto a node, usually the root of the main window.
 *
 * <p>Any file type is accepted here: the loader detects JSON or XML from the content and
 * reports a friendly error for anything else. Only readable regular files are opened, so a
 * dropped folder is rejected with a short message instead of a load error.</p>
 */
final class FileDropTarget {

    /** Shown when the drop holds no file that can be opened. */
    static final String NOT_A_FILE = "Drop a FHIR JSON or XML file onto the window.";

    private FileDropTarget() {
    }

    /**
     * Installs drag-over and drop handlers on the node.
     *
     * @param target the node that accepts the drop
     * @param open called with the dropped file on the JavaFX thread
     * @param reject called with a message when the drop holds no readable file
     */
    static void install(Node target, Consumer<Path> open, Consumer<String> reject) {
        target.setOnDragOver(event -> {
            Dragboard board = event.getDragboard();
            if (board != null && board.hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        target.setOnDragDropped(event -> {
            Dragboard board = event.getDragboard();
            List<File> files = board != null && board.hasFiles() ? board.getFiles() : List.of();
            Path file = firstRegularFile(files);
            if (file == null) {
                reject.accept(NOT_A_FILE);
            } else {
                open.accept(file);
            }
            event.setDropCompleted(file != null);
            event.consume();
        });
    }

    /** Returns the first dropped entry that is a regular file, or {@code null}. */
    static Path firstRegularFile(List<File> files) {
        if (files == null) {
            return null;
        }
        for (File file : files) {
            if (file == null) {
                continue;
            }
            Path path = file.toPath();
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        return null;
    }
}
