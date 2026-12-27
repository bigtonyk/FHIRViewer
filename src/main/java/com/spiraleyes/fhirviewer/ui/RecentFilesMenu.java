package com.spiraleyes.fhirviewer.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;

/**
 * File &gt; Open Recent: the files opened most recently, newest first.
 *
 * <p>The item text is the stored path, so two files with the same name in different folders
 * stay distinct. The items are rebuilt whenever a file opens.</p>
 */
final class RecentFilesMenu {

    private final Menu menu = new Menu("Open Recent");

    /** The menu to place in the File menu. */
    Menu menu() {
        return menu;
    }

    /**
     * Rebuilds the items from the given paths.
     *
     * @param paths recent file paths, most recent first
     * @param open called with the chosen path
     */
    void refresh(List<Path> paths, Consumer<Path> open) {
        List<MenuItem> items = new ArrayList<>();
        if (paths == null || paths.isEmpty()) {
            MenuItem none = new MenuItem("No recent files");
            none.setDisable(true);
            items.add(none);
        } else {
            for (Path path : paths) {
                MenuItem item = new MenuItem(path.toString());
                item.setOnAction(event -> open.accept(path));
                items.add(item);
            }
        }
        menu.getItems().setAll(items);
    }
}
