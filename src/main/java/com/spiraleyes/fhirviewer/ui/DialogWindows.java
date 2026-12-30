package com.spiraleyes.fhirviewer.ui;

import javafx.scene.control.DialogPane;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Detects whether a dialog is showing on top of a main window.
 *
 * <p>JavaFX dialog windows ({@code Dialog}, {@code Alert} and custom dialogs) and other
 * stage windows are {@link Stage} instances. Popups such as tooltips and context menus are
 * not, so they do not count as dialogs and do not delay a launch link.</p>
 */
final class DialogWindows {

    private DialogWindows() {
    }

    /**
     * True when a showing dialog window other than {@code mainStage} exists. A second
     * application window is a Stage too, but its root is not a {@link DialogPane}, so it
     * does not count as a dialog.
     */
    static boolean isDialogShowing(Stage mainStage) {
        for (Window window : Window.getWindows()) {
            if (window != mainStage && window instanceof Stage stage && stage.isShowing()
                    && stage.getScene() != null
                    && stage.getScene().getRoot() instanceof DialogPane) {
                return true;
            }
        }
        return false;
    }
}
