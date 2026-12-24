package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ResourceHistoryPage;
import com.spiraleyes.fhirviewer.server.ResourceVersion;
import com.spiraleyes.fhirviewer.server.ServerCapabilities;
import com.spiraleyes.fhirviewer.server.ServerInteraction;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Read-only version history for one resource on a FHIR server.
 *
 * <p>Loads the resource's {@code $history} Bundle, lists versions newest first, shows a
 * selected version read-only, and compares two versions field by field with
 * {@link FhirFieldDiff}. Nothing in this dialog writes to the server or replaces the
 * editor's document, so unsaved edits in the main window stay untouched.</p>
 */
final class ResourceHistoryDialog extends Dialog<Void> {

    private final FhirServerService serverService;
    private final FhirServerConfiguration server;
    private final ServerOrigin origin;

    private final List<ResourceVersion> versions = new ArrayList<>();
    private final Map<String, IBaseResource> loadedResources = new HashMap<>();
    private final ListView<ResourceVersion> versionList = new ListView<>();
    private final ComboBox<ResourceVersion> olderBox = new ComboBox<>();
    private final ComboBox<ResourceVersion> newerBox = new ComboBox<>();
    private final Button compareButton = new Button("Compare");
    private final Button loadMoreButton = new Button("Load more");
    private final Label selectedLabel = new Label("Select a version to view it read-only.");
    private final TextArea previewArea = new TextArea();
    private final TableView<FieldChange> diffTable = new TableView<>();
    private final Label statusLabel = new Label(" ");

    private String nextPageUrl;
    private BackgroundTasks.Running historyTask;
    private BackgroundTasks.Running previewTask;
    private BackgroundTasks.Running compareTask;
    private int previewRequest;
    private int compareRequest;
    private boolean closed;

    ResourceHistoryDialog(FhirServerService serverService, FhirServerConfiguration server,
            ServerOrigin origin) {
        this.serverService = serverService;
        this.server = server;
        this.origin = origin;
        setTitle("Version History");
        setHeaderText(origin.resourceType() + "/" + origin.resourceId() + " on " + server.name());

        versionList.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(ResourceVersion version, boolean empty) {
                super.updateItem(version, empty);
                if (empty || version == null) {
                    setText(null);
                    return;
                }
                String current = origin.hasVersion()
                        && origin.versionId().trim().equals(version.versionId())
                        ? " (current)" : "";
                String change = version.method() == null ? "" : " · " + version.method();
                setText(version + change + current);
            }
        });
        versionList.setPlaceholder(new Label("No versions loaded."));
        loadMoreButton.setDisable(true);
        loadMoreButton.setOnAction(event -> loadMore());
        compareButton.setDisable(true);
        compareButton.setOnAction(event -> compareVersions());
        olderBox.setPromptText("Older version");
        newerBox.setPromptText("Newer version");
        olderBox.setMaxWidth(Double.MAX_VALUE);
        newerBox.setMaxWidth(Double.MAX_VALUE);

        previewArea.setEditable(false);
        previewArea.setWrapText(false);
        previewArea.setPrefRowCount(10);
        previewArea.setPromptText("The selected version appears here, read-only.");
        previewArea.setStyle("-fx-font-family: monospace;");

        configureDiffTable();
        VBox versionBox = new VBox(8, new Label("Versions"), versionList, loadMoreButton);
        VBox.setVgrow(versionList, Priority.ALWAYS);
        versionBox.setPrefWidth(320);

        VBox detailsBox = new VBox(8,
                selectedLabel,
                previewArea,
                new Label("Compare two versions"),
                newerBox,
                olderBox,
                compareButton,
                diffTable);
        VBox.setVgrow(previewArea, Priority.ALWAYS);
        VBox.setVgrow(diffTable, Priority.ALWAYS);

        SplitPane split = new SplitPane(versionBox, detailsBox);
        split.setOrientation(Orientation.HORIZONTAL);
        split.setDividerPositions(0.32);

        VBox content = new VBox(8, split, statusLabel);
        content.setPadding(new Insets(8));
        VBox.setVgrow(split, Priority.ALWAYS);
        content.setPrefWidth(980);
        content.setPrefHeight(640);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        versionList.getSelectionModel().selectedItemProperty()
                .addListener((observable, previous, selected) -> {
                    if (selected != null) {
                        onVersionSelected(selected);
                    }
                });
        setOnShown(event -> loadHistory());
        setOnHidden(event -> {
            closed = true;
            cancelTask(historyTask);
            cancelTask(previewTask);
            cancelTask(compareTask);
        });
    }

    private void configureDiffTable() {
        TableColumn<FieldChange, String> kindColumn = new TableColumn<>("Change");
        kindColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().kind().name()));
        kindColumn.setPrefWidth(95);

        TableColumn<FieldChange, String> pathColumn = new TableColumn<>("Field");
        pathColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().path()));
        pathColumn.setPrefWidth(300);

        TableColumn<FieldChange, String> oldColumn = new TableColumn<>("Old value");
        oldColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().oldValue()));
        oldColumn.setPrefWidth(220);

        TableColumn<FieldChange, String> newColumn = new TableColumn<>("New value");
        newColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().newValue()));
        newColumn.setPrefWidth(220);

        diffTable.getColumns().setAll(List.of(kindColumn, pathColumn, oldColumn, newColumn));
        diffTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        diffTable.setPlaceholder(new Label("Select two versions and press Compare."));
        diffTable.setPrefHeight(220);
    }

    /** Checks the capability statement, then loads the first page of history. */
    private void loadHistory() {
        statusLabel.setText("Checking server capabilities...");
        historyTask = BackgroundTasks.run("resource-history", () -> {
            ServerCapabilities capabilities = serverService.capabilities(server);
            String type = origin.resourceType();
            if (!capabilities.supports(type, ServerInteraction.HISTORY)) {
                return new InitialLoad(null, "Version history is not available: " + server.name()
                        + "'s capability statement does not list history for " + type + ".");
            }
            return new InitialLoad(serverService.history(server, type, origin.resourceId()),
                    null);
        }, attempt -> {
            if (closed) {
                return;
            }
            if (!attempt.succeeded()) {
                statusLabel.setText(attempt.failure());
                return;
            }
            InitialLoad load = attempt.value();
            if (load.message() != null) {
                statusLabel.setText(load.message());
                compareButton.setDisable(true);
                return;
            }
            applyHistoryPage(load.page(), false);
        });
    }

    private record InitialLoad(ResourceHistoryPage page, String message) {
    }

    private void applyHistoryPage(ResourceHistoryPage page, boolean append) {
        List<ResourceVersion> added = new ArrayList<>();
        if (page != null) {
            for (ResourceVersion version : page.versions()) {
                boolean exists = versions.stream()
                        .anyMatch(known -> known.versionId().equals(version.versionId()));
                if (!exists) {
                    versions.add(version);
                    added.add(version);
                }
            }
            nextPageUrl = page.nextPageUrl();
        }
        loadMoreButton.setDisable(nextPageUrl == null);
        if (append) {
            // Adding only the new versions keeps the selection, the open preview and the
            // diff in place; replacing the items would clear all three.
            versionList.getItems().addAll(added);
            olderBox.getItems().addAll(added);
            newerBox.getItems().addAll(added);
        } else {
            versionList.getItems().setAll(FXCollections.observableArrayList(versions));
            olderBox.getItems().setAll(FXCollections.observableArrayList(versions));
            newerBox.getItems().setAll(FXCollections.observableArrayList(versions));
        }
        compareButton.setDisable(versions.size() < 2);
        if (versions.isEmpty()) {
            statusLabel.setText("The server returned no version history for "
                    + origin.resourceType() + "/" + origin.resourceId() + ".");
            return;
        }
        statusLabel.setText(versions.size() + (versions.size() == 1 ? " version" : " versions")
                + " loaded from " + server.name() + ".");
        if (!append) {
            versionList.getSelectionModel().select(0);
        }
    }

    private void loadMore() {
        if (nextPageUrl == null) {
            return;
        }
        loadMoreButton.setDisable(true);
        statusLabel.setText("Loading more versions...");
        String pageUrl = nextPageUrl;
        historyTask = BackgroundTasks.run("resource-history-more",
                () -> serverService.historyNextPage(server, pageUrl), attempt -> {
                    if (closed) {
                        return;
                    }
                    if (!attempt.succeeded()) {
                        loadMoreButton.setDisable(false);
                        statusLabel.setText(attempt.failure());
                        return;
                    }
                    applyHistoryPage(attempt.value(), true);
                });
    }

    private void onVersionSelected(ResourceVersion version) {
        selectedLabel.setText("Selected " + version + " (read-only)");
        int index = versions.indexOf(version);
        newerBox.getSelectionModel().select(version);
        if (index >= 0 && index + 1 < versions.size()) {
            olderBox.getSelectionModel().select(versions.get(index + 1));
        } else {
            olderBox.getSelectionModel().clearSelection();
        }
        loadPreview(version);
        diffTable.getItems().clear();
        // A compare from the previous selection belongs to that selection: cancel it and
        // ignore any answer already on its way back.
        cancelTask(compareTask);
        compareRequest++;
        compareButton.setDisable(olderBox.getValue() == null);
        if (olderBox.getValue() != null) {
            compareVersions();
        }
    }

    private void loadPreview(ResourceVersion version) {
        int request = ++previewRequest;
        cancelTask(previewTask);
        if (version.deleted()) {
            previewArea.setText(deletedMessage(version));
            return;
        }
        IBaseResource cached = loadedResources.get(version.versionId());
        if (cached != null) {
            previewArea.setText(prettyJson(cached));
            return;
        }
        previewArea.setText("Loading version " + version.versionId() + "...");
        previewTask = BackgroundTasks.run("resource-history-vread",
                () -> serverService.vread(server, origin.resourceType(), origin.resourceId(),
                        version.versionId()), attempt -> {
                    if (closed || request != previewRequest) {
                        return;
                    }
                    if (!attempt.succeeded()) {
                        previewArea.setText("Could not load version " + version.versionId()
                                + ": " + attempt.failure());
                        return;
                    }
                    loadedResources.put(version.versionId(), attempt.value());
                    previewArea.setText(prettyJson(attempt.value()));
                });
    }

    private void compareVersions() {
        ResourceVersion older = olderBox.getValue();
        ResourceVersion newer = newerBox.getValue();
        if (older == null || newer == null) {
            diffTable.getItems().clear();
            return;
        }
        if (older.versionId().equals(newer.versionId())) {
            diffTable.getItems().clear();
            statusLabel.setText("Choose two different versions to compare.");
            return;
        }
        if (older.deleted() || newer.deleted()) {
            diffTable.getItems().clear();
            statusLabel.setText("Version " + (older.deleted() ? older.versionId()
                    : newer.versionId()) + " was deleted, so it has no resource to compare.");
            return;
        }
        int request = ++compareRequest;
        compareButton.setDisable(true);
        statusLabel.setText("Comparing version " + older.versionId() + " with version "
                + newer.versionId() + "...");
        compareTask = BackgroundTasks.run("resource-history-diff", () -> {
            IBaseResource oldResource = loadedResources.get(older.versionId());
            if (oldResource == null) {
                oldResource = serverService.vread(server, origin.resourceType(),
                        origin.resourceId(), older.versionId());
            }
            IBaseResource newResource = loadedResources.get(newer.versionId());
            if (newResource == null) {
                newResource = serverService.vread(server, origin.resourceType(),
                        origin.resourceId(), newer.versionId());
            }
            String oldJson = FhirContextFactory.r4().newJsonParser()
                    .encodeResourceToString(oldResource);
            String newJson = FhirContextFactory.r4().newJsonParser()
                    .encodeResourceToString(newResource);
            return new CompareResult(oldResource, newResource,
                    FhirFieldDiff.compareJson(oldJson, newJson));
        }, attempt -> {
            if (closed || request != compareRequest) {
                return;
            }
            compareButton.setDisable(false);
            if (!attempt.succeeded()) {
                diffTable.getItems().clear();
                statusLabel.setText("Could not compare versions: " + attempt.failure());
                return;
            }
            CompareResult result = attempt.value();
            loadedResources.put(older.versionId(), result.oldResource());
            loadedResources.put(newer.versionId(), result.newResource());
            diffTable.getItems().setAll(result.changes());
            if (result.changes().isEmpty()) {
                statusLabel.setText("No field differs between version " + older.versionId()
                        + " and version " + newer.versionId() + ".");
            } else {
                statusLabel.setText(result.changes().size()
                        + (result.changes().size() == 1 ? " field differs" : " fields differ")
                        + " between version " + older.versionId() + " and version "
                        + newer.versionId() + ".");
            }
        });
    }

    private record CompareResult(IBaseResource oldResource, IBaseResource newResource,
            List<FieldChange> changes) {
    }

    private static String deletedMessage(ResourceVersion version) {
        StringBuilder message = new StringBuilder("Version ").append(version.versionId())
                .append(" was deleted. The server has no resource for this version.");
        if (version.method() != null) {
            message.append("\nRequest method: ").append(version.method());
        }
        if (version.lastUpdated() != null) {
            message.append("\nLast updated: ").append(version.lastUpdated());
        }
        return message.toString();
    }

    private static String prettyJson(IBaseResource resource) {
        String compact = FhirContextFactory.r4().newJsonParser().encodeResourceToString(resource);
        try {
            return new ObjectMapper().readTree(compact).toPrettyString();
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException notJson) {
            return compact;
        }
    }

    private static void cancelTask(BackgroundTasks.Running task) {
        if (task != null) {
            task.cancel();
        }
    }

    ListView<ResourceVersion> versionList() {
        return versionList;
    }

    ComboBox<ResourceVersion> olderBox() {
        return olderBox;
    }

    ComboBox<ResourceVersion> newerBox() {
        return newerBox;
    }

    Button compareButton() {
        return compareButton;
    }

    Button loadMoreButton() {
        return loadMoreButton;
    }

    TextArea previewArea() {
        return previewArea;
    }

    TableView<FieldChange> diffTable() {
        return diffTable;
    }

    Label statusLabel() {
        return statusLabel;
    }
}
