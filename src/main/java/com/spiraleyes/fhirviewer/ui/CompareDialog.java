package com.spiraleyes.fhirviewer.ui;

import java.io.File;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ResourceComparison;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/**
 * Compares the resource in the window with another local file or with its copy on a
 * configured FHIR server, field by field with {@link ResourceComparison} (which uses
 * {@link com.spiraleyes.fhirviewer.service.FhirFieldDiff}).
 *
 * <p>Read-only: nothing here writes to a file, a server or the editor's document. The
 * current resource is rendered to JSON on the JavaFX thread before the background task
 * starts, so the model is never touched from another thread.</p>
 */
final class CompareDialog extends Dialog<Void> {

    private final FhirService fhirService;
    private final FhirServerService serverService;
    private final ResourceComparison comparison;
    private final IBaseResource current;
    private final String currentLabel;

    private final RadioButton fileChoice = new RadioButton("A local file");
    private final RadioButton serverChoice = new RadioButton("The copy on a FHIR server");
    private final TextField fileField = new TextField();
    private final Button browseButton = new Button("Browse...");
    private final ComboBox<FhirServerConfiguration> serverBox = new ComboBox<>();
    private final TextField typeField = new TextField();
    private final TextField idField = new TextField();
    private final Button compareButton = new Button("Compare");
    private final Label statusLabel = new Label(" ");
    private final TableView<FieldChange> diffTable = new TableView<>();

    private BackgroundTasks.Running task;
    private boolean closed;

    CompareDialog(FhirService fhirService, FhirServerService serverService,
            List<FhirServerConfiguration> servers, FhirServerConfiguration preselect,
            IBaseResource current, String currentLabel, ServerOrigin origin) {
        this.fhirService = Objects.requireNonNull(fhirService, "fhirService");
        this.serverService = Objects.requireNonNull(serverService, "serverService");
        this.comparison = new ResourceComparison(fhirService);
        this.current = Objects.requireNonNull(current, "current");
        this.currentLabel = currentLabel == null || currentLabel.isBlank()
                ? current.fhirType() : currentLabel;

        setTitle("Compare Resources");
        setHeaderText("Compare " + this.currentLabel + " with another resource");
        setResizable(true);

        ToggleGroup choice = new ToggleGroup();
        fileChoice.setToggleGroup(choice);
        serverChoice.setToggleGroup(choice);
        choice.selectedToggleProperty().addListener((observable, previous, selected) -> {
            if (selected == null && previous != null) {
                previous.setSelected(true);
                return;
            }
            updateEnabled();
        });
        fileChoice.setSelected(true);

        fileField.setPromptText("Path to a FHIR JSON or XML file");
        fileField.setPrefWidth(520);
        HBox.setHgrow(fileField, Priority.ALWAYS);
        browseButton.setOnAction(event -> browseForFile());

        serverBox.getItems().setAll(servers);
        if (preselect != null && serverBox.getItems().contains(preselect)) {
            serverBox.setValue(preselect);
        } else if (!serverBox.getItems().isEmpty()) {
            serverBox.setValue(serverBox.getItems().get(0));
        }
        serverBox.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(FhirServerConfiguration item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.name() + "  —  " + item.baseUrl());
            }
        });
        serverBox.setMaxWidth(Double.MAX_VALUE);
        if (servers.isEmpty()) {
            serverChoice.setDisable(true);
            serverChoice.setTooltip(new Tooltip(
                    "No FHIR server is configured. Add one under Tools > FHIR Servers..."));
        }

        typeField.setText(origin != null ? origin.resourceType() : current.fhirType());
        typeField.setPromptText("Resource type, for example Patient");
        typeField.setPrefWidth(200);
        idField.setText(initialId(origin, current));
        idField.setPromptText("Resource id on the server");
        idField.setPrefWidth(260);

        compareButton.setDefaultButton(true);
        compareButton.setOnAction(event -> compare());
        ResourceDiffTable.configure(diffTable,
                "Choose what to compare with and press Compare.");
        diffTable.setPrefHeight(320);
        VBox.setVgrow(diffTable, Priority.ALWAYS);

        GridPane serverGrid = new GridPane();
        serverGrid.setHgap(8);
        serverGrid.setVgap(6);
        serverGrid.add(new Label("Server:"), 0, 0);
        serverGrid.add(serverBox, 1, 0);
        serverGrid.add(new Label("Type:"), 0, 1);
        serverGrid.add(typeField, 1, 1);
        serverGrid.add(new Label("Id:"), 0, 2);
        serverGrid.add(idField, 1, 2);
        GridPane.setHgrow(serverBox, Priority.ALWAYS);

        VBox content = new VBox(8,
                new Label("Current resource: " + this.currentLabel),
                fileChoice,
                new HBox(8, fileField, browseButton),
                serverChoice,
                serverGrid,
                new HBox(8, compareButton, statusLabel),
                diffTable);
        content.setPadding(new Insets(10));
        content.setPrefWidth(960);
        content.setPrefHeight(580);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        updateEnabled();
        setOnHidden(event -> {
            closed = true;
            if (task != null) {
                task.cancel();
            }
        });
    }

    private static String initialId(ServerOrigin origin, IBaseResource current) {
        if (origin != null && origin.isSaved()) {
            return origin.resourceId();
        }
        IIdType id = current.getIdElement();
        return id == null || !id.hasIdPart() ? "" : id.getIdPart();
    }

    /** Enables only the controls for the chosen side. */
    private void updateEnabled() {
        boolean file = fileChoice.isSelected();
        fileField.setDisable(!file);
        browseButton.setDisable(!file);
        serverBox.setDisable(file);
        typeField.setDisable(file);
        idField.setDisable(file);
    }

    private void browseForFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Choose a file to compare with");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("FHIR resources", "*.json", "*.xml"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        File file = chooser.showOpenDialog(getOwner());
        if (file != null) {
            fileField.setText(file.getAbsolutePath());
        }
    }

    /** Starts the comparison on a background thread; the diff appears when it finishes. */
    private void compare() {
        final String rightLabel;
        final Callable<String> rightJson;
        if (fileChoice.isSelected()) {
            String text = fileField.getText() == null ? "" : fileField.getText().trim();
            if (text.isEmpty()) {
                statusLabel.setText("Choose a local file to compare with.");
                return;
            }
            Path path;
            try {
                path = Path.of(text);
            } catch (InvalidPathException invalid) {
                statusLabel.setText("That is not a valid file path.");
                return;
            }
            rightLabel = path.getFileName() == null ? text : path.getFileName().toString();
            rightJson = () -> fhirService.toJson(fhirService.openFile(path).getResource());
        } else {
            FhirServerConfiguration server = serverBox.getValue();
            String type = typeField.getText() == null ? "" : typeField.getText().trim();
            String id = idField.getText() == null ? "" : idField.getText().trim();
            if (server == null) {
                statusLabel.setText("Choose a server to compare with.");
                return;
            }
            if (type.isEmpty() || id.isEmpty()) {
                statusLabel.setText("Enter the resource type and id of the server copy.");
                return;
            }
            rightLabel = type + "/" + id + " on " + server.name();
            rightJson = () -> fhirService.toJson(serverService.read(server, type, id));
        }

        if (task != null) {
            task.cancel();
        }
        compareButton.setDisable(true);
        statusLabel.setText("Comparing with " + rightLabel + " ...");
        // Render the current resource now, on the JavaFX thread: the background task
        // compares JSON text and never touches the live model.
        final String currentJson;
        try {
            currentJson = fhirService.toJson(current);
        } catch (RuntimeException problem) {
            compareButton.setDisable(false);
            statusLabel.setText("Could not compare: the current resource cannot be rendered.");
            return;
        }
        task = BackgroundTasks.run("compare-resources", () -> new CompareResult(
                rightLabel, comparison.compareJson(currentJson, rightJson.call())), attempt -> {
            if (closed) {
                return;
            }
            compareButton.setDisable(false);
            if (!attempt.succeeded()) {
                diffTable.getItems().clear();
                statusLabel.setText("Could not compare: " + attempt.failure());
                return;
            }
            CompareResult result = attempt.value();
            diffTable.getItems().setAll(result.changes());
            int count = result.changes().size();
            statusLabel.setText(count == 0
                    ? "No field differs between " + currentLabel + " and " + result.rightLabel() + "."
                    : count + (count == 1 ? " field differs" : " fields differ")
                            + " between " + currentLabel + " and " + result.rightLabel() + ".");
        });
    }

    private record CompareResult(String rightLabel, List<FieldChange> changes) {
    }

    RadioButton fileChoice() {
        return fileChoice;
    }

    RadioButton serverChoice() {
        return serverChoice;
    }

    TextField fileField() {
        return fileField;
    }

    ComboBox<FhirServerConfiguration> serverBox() {
        return serverBox;
    }

    TextField typeField() {
        return typeField;
    }

    TextField idField() {
        return idField;
    }

    Button compareButton() {
        return compareButton;
    }

    Label statusLabel() {
        return statusLabel;
    }

    TableView<FieldChange> diffTable() {
        return diffTable;
    }
}
