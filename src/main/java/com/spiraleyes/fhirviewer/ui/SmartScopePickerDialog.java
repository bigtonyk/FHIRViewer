package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import com.spiraleyes.fhirviewer.server.smart.SmartScopeCatalog;

/**
 * Picks SMART scopes from the ones the server advertised.
 *
 * <p>Opened from the Scopes row after Discover. The checkboxes are the server's
 * {@code scopes_supported} values, grouped under headings, with the scopes already in the
 * form ticked. A custom scope can be added for a server whose list is incomplete. The
 * dialog only returns the ticked scopes; applying them to the form and warning about them
 * stays in {@link SmartLaunchDialog}. No network call happens here.</p>
 */
final class SmartScopePickerDialog extends Dialog<List<String>> {

    /** Every offered checkbox, in the order shown: server scopes first, then custom ones. */
    private final Map<String, CheckBox> boxes = new LinkedHashMap<>();
    private final VBox scopeList = new VBox(6);
    private final TextField customField = new TextField();
    private final Button addButton = new Button("Add");

    /** True once the heading for unlisted scopes has been added. */
    private boolean otherHeadingAdded;

    /**
     * @param supported the server's advertised scopes; may be empty
     * @param currentScopes the scopes currently in the form
     */
    SmartScopePickerDialog(List<String> supported, String currentScopes) {
        setTitle("Choose SMART scopes");
        setHeaderText("Pick the scopes to request. Only scopes the server listed are shown;"
                + " you can add a custom scope below.");
        setResizable(true);
        getDialogPane().setPrefWidth(560);
        getDialogPane().setPrefHeight(520);

        ButtonType applyType = new ButtonType("Apply scopes", ButtonBar.ButtonData.OK_DONE);
        getDialogPane().getButtonTypes().addAll(applyType,
                new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE));
        setResultConverter(button -> button == applyType ? selectedScopes() : null);

        List<String> offered = supported == null ? List.of() : supported;
        List<String> current = SmartScopeCatalog.parse(currentScopes);

        scopeList.setPadding(new Insets(8));
        if (offered.isEmpty()) {
            addNote("The server did not list scopes_supported. Add the scopes you need as"
                    + " custom scopes below.");
        } else {
            for (Map.Entry<SmartScopeCatalog.Group, List<String>> entry
                    : SmartScopeCatalog.group(offered).entrySet()) {
                addHeading(entry.getKey().label());
                for (String scope : entry.getValue()) {
                    addBox(scope, current.contains(scope));
                }
            }
        }
        // Current scopes the server did not list still get a checkbox, so the user can see
        // them and choose to keep or remove them.
        for (String scope : current) {
            if (!boxes.containsKey(scope)) {
                addOtherBox(scope, true);
            }
        }

        ScrollPane scroll = new ScrollPane(scopeList);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefHeight(320);

        customField.setPromptText("Custom scope, for example patient/Observation.read");
        HBox.setHgrow(customField, Priority.ALWAYS);
        customField.setOnAction(event -> addCustomScope(customField.getText()));
        addButton.setOnAction(event -> addCustomScope(customField.getText()));
        HBox customRow = new HBox(8, customField, addButton);

        Label hint = new Label("Unlisted scopes produce a warning, not a block: a server's"
                + " scopes_supported list can be incomplete.");
        hint.setWrapText(true);
        hint.getStyleClass().add("app-subtitle");

        VBox content = new VBox(10, scroll, customRow, hint);
        content.setPadding(new Insets(12));
        getDialogPane().setContent(content);
    }

    private void addHeading(String text) {
        Label heading = new Label(text);
        heading.getStyleClass().add("pretty-row-label");
        scopeList.getChildren().add(heading);
    }

    private void addNote(String text) {
        Label note = new Label(text);
        note.setWrapText(true);
        note.getStyleClass().add("app-subtitle");
        scopeList.getChildren().add(note);
    }

    private void addBox(String scope, boolean checked) {
        CheckBox box = new CheckBox(scope);
        box.setSelected(checked);
        boxes.put(scope, box);
        scopeList.getChildren().add(box);
    }

    private void addOtherBox(String scope, boolean checked) {
        if (!otherHeadingAdded) {
            addHeading(SmartScopeCatalog.Group.OTHER.label());
            otherHeadingAdded = true;
        }
        addBox(scope, checked);
    }

    /**
     * Adds a custom scope and ticks it. A scope already offered is ticked instead of being
     * added twice.
     */
    void addCustomScope(String raw) {
        if (raw == null) {
            return;
        }
        String scope = raw.trim();
        if (scope.isEmpty()) {
            return;
        }
        CheckBox existing = boxes.get(scope);
        if (existing != null) {
            existing.setSelected(true);
        } else {
            addOtherBox(scope, true);
        }
        customField.clear();
    }

    /** Every scope the dialog offers, in display order. */
    List<String> offeredScopes() {
        return List.copyOf(boxes.keySet());
    }

    /** The scopes ticked now, in display order. */
    List<String> selectedScopes() {
        List<String> selected = new ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : boxes.entrySet()) {
            if (entry.getValue().isSelected()) {
                selected.add(entry.getKey());
            }
        }
        return selected;
    }

    TextField customField() {
        return customField;
    }

    Button addButton() {
        return addButton;
    }

    CheckBox checkBox(String scope) {
        return boxes.get(scope);
    }
}
