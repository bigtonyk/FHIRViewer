package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenTarget;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Shows the references found in the open resource and whether each target exists.
 *
 * <p>The list marks missing references clearly and can hide everything else. When the
 * resource came from a configured server, unresolved references are checked on that server
 * when the dialog opens and again through the button. Selecting a row asks the window to
 * select the matching element in the resource tree.</p>
 */
final class ReferenceIntegrityDialog extends Dialog<Void> {

    private final FhirServerService serverService;
    private final FhirServerConfiguration server;
    private final Consumer<String> locate;
    private final Function<Entry, OpenTarget> openTargets;

    private final List<Entry> entries = new ArrayList<>();
    private final TableView<Entry> table = new TableView<>();
    private TableColumn<Entry, String> openColumn;
    private final Label summaryLabel = new Label();
    private final Label statusLabel = new Label(" ");
    private final CheckBox problemsOnly = new CheckBox("Show only missing or external references");
    private final Button checkServerButton = new Button("Check on server");

    private BackgroundTasks.Running checkTask;
    private boolean closed;

    ReferenceIntegrityDialog(FhirServerService serverService, FhirServerConfiguration server,
            ReferenceIntegrityChecker.Report report, Consumer<String> locate,
            Function<Entry, OpenTarget> openTargets) {
        this.serverService = serverService;
        this.server = server;
        this.locate = locate == null ? path -> { } : locate;
        this.openTargets = openTargets == null ? entry -> null : openTargets;
        entries.addAll(report.entries());

        setTitle("Reference Integrity");
        setHeaderText("References in the open resource");

        configureTable();
        problemsOnly.setOnAction(event -> refreshTable());
        checkServerButton.setOnAction(event -> checkOnServer());
        HBox controls = new HBox(12, problemsOnly, checkServerButton);
        controls.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox content = new VBox(8, summaryLabel, controls, table, statusLabel);
        content.setPadding(new Insets(8));
        VBox.setVgrow(table, Priority.ALWAYS);
        content.setPrefWidth(920);
        content.setPrefHeight(520);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        refreshTable();
        updateSummary();
        statusLabel.setText(initialStatus());
        setOnShown(event -> {
            if (server != null && hasServerCheckable()) {
                checkOnServer();
            }
        });
        setOnHidden(event -> {
            closed = true;
            if (checkTask != null) {
                checkTask.cancel();
            }
        });
    }

    private void configureTable() {
        TableColumn<Entry, String> statusColumn = new TableColumn<>("Status");
        statusColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().status().label()));
        statusColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                getStyleClass().removeAll("status-error", "status-warning");
                if (empty || value == null) {
                    setText(null);
                    return;
                }
                setText(value);
                Entry row = getTableRow() == null ? null : getTableRow().getItem();
                if (row != null) {
                    if (row.status() == Status.MISSING) {
                        getStyleClass().add("status-error");
                    } else if (row.status() == Status.EXTERNAL
                            || row.status() == Status.UNCHECKED) {
                        getStyleClass().add("status-warning");
                    }
                }
            }
        });
        statusColumn.setPrefWidth(105);

        TableColumn<Entry, String> pathColumn = new TableColumn<>("Element");
        pathColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().path()));
        pathColumn.setPrefWidth(270);

        TableColumn<Entry, String> targetColumn = new TableColumn<>("Reference");
        targetColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().target()));
        targetColumn.setPrefWidth(230);

        openColumn = new TableColumn<>("Open");
        openColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                openHint(cell.getValue(), openTargets.apply(cell.getValue()))));
        openColumn.setPrefWidth(110);

        TableColumn<Entry, String> detailColumn = new TableColumn<>("Detail");
        detailColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().detail()));

        table.getColumns().setAll(List.of(statusColumn, pathColumn, targetColumn, openColumn,
                detailColumn));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("No references found in the open resource."));
        table.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, selected) -> {
                    if (selected != null) {
                        locate.accept(selected.path());
                    }
                });
    }

    private void refreshTable() {
        boolean onlyProblems = problemsOnly.isSelected();
        List<Entry> shown = entries.stream()
                .filter(entry -> !onlyProblems || entry.isProblem())
                .toList();
        table.getItems().setAll(shown);
        checkServerButton.setDisable(server == null || !hasServerCheckable());
    }

    private boolean hasServerCheckable() {
        return entries.stream().anyMatch(Entry::canCheckOnServer);
    }

    /** Short text for the Open column: "Open" or why the row cannot open. */
    private static String openHint(Entry entry, OpenTarget target) {
        if (target == null) {
            return "Cannot open";
        }
        if (target.canOpen()) {
            return "Open";
        }
        if (entry == null) {
            return "Cannot open";
        }
        return switch (entry.status()) {
            case MISSING -> "Not loaded";
            case EXTERNAL -> "Another server";
            case UNCHECKED -> "Not checked";
            case RESOLVED, CONTAINED, FOUND_ON_SERVER ->
                    target.reason() != null && target.reason().contains("itself")
                            ? "This resource"
                            : "Not loaded";
        };
    }

    private void updateSummary() {
        long openable = entries.stream()
                .filter(entry -> {
                    OpenTarget target = openTargets.apply(entry);
                    return target != null && target.canOpen();
                })
                .count();
        String summary = new ReferenceIntegrityChecker.Report(entries).summary();
        if (!entries.isEmpty()) {
            summary = summary + " " + openable + (openable == 1 ? " row" : " rows")
                    + " can be opened.";
        }
        summaryLabel.setText(summary);
    }

    private String initialStatus() {
        long missing = entries.stream().filter(entry -> entry.status() == Status.MISSING).count();
        long external = entries.stream().filter(entry -> entry.status() == Status.EXTERNAL).count();
        if (server != null && hasServerCheckable()) {
            return "Checking references on " + server.name() + "...";
        }
        if (missing > 0) {
            return missing + (missing == 1 ? " reference is" : " references are")
                    + " not in the loaded data."
                    + (external > 0 ? " " + external + " point to another server." : "");
        }
        if (external > 0) {
            return external + (external == 1 ? " reference points" : " references point")
                    + " to another server and was not checked.";
        }
        return "All references resolve in the loaded data.";
    }

    /** Checks the unresolved references on the server, one read per target. */
    private void checkOnServer() {
        if (server == null || serverService == null) {
            return;
        }
        List<Integer> indices = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            if (entries.get(index).canCheckOnServer()) {
                indices.add(index);
            }
        }
        if (indices.isEmpty()) {
            statusLabel.setText("There is nothing to check on " + server.name() + ".");
            checkServerButton.setDisable(true);
            return;
        }
        List<Entry> snapshot = List.copyOf(entries);
        checkServerButton.setDisable(true);
        statusLabel.setText("Checking " + indices.size()
                + (indices.size() == 1 ? " reference" : " references") + " on "
                + server.name() + "...");
        checkTask = BackgroundTasks.run("reference-integrity-check", () -> {
            List<ServerOutcome> outcomes = new ArrayList<>();
            for (int index : indices) {
                outcomes.add(checkOne(index, snapshot.get(index)));
            }
            return outcomes;
        }, attempt -> {
            if (closed) {
                return;
            }
            if (!attempt.succeeded()) {
                statusLabel.setText("Could not check references: " + attempt.failure());
                refreshTable();
                return;
            }
            for (ServerOutcome outcome : attempt.value()) {
                if (outcome.index() >= 0 && outcome.index() < entries.size()) {
                    entries.set(outcome.index(), entries.get(outcome.index())
                            .withStatus(outcome.status(), outcome.detail()));
                }
            }
            refreshTable();
            updateSummary();
            long found = attempt.value().stream()
                    .filter(outcome -> outcome.status() == Status.FOUND_ON_SERVER).count();
            long missing = attempt.value().stream()
                    .filter(outcome -> outcome.status() == Status.MISSING).count();
            long unchecked = attempt.value().stream()
                    .filter(outcome -> outcome.status() == Status.UNCHECKED).count();
            StringBuilder status = new StringBuilder("Checked " + attempt.value().size()
                    + (attempt.value().size() == 1 ? " reference" : " references")
                    + " on " + server.name() + ": " + found + " found, " + missing
                    + " missing");
            if (unchecked > 0) {
                status.append(", ").append(unchecked).append(" could not be checked");
            }
            status.append('.');
            statusLabel.setText(status.toString());
        });
    }

    private ServerOutcome checkOne(int index, Entry entry) {
        try {
            serverService.read(server, entry.targetType(), entry.targetId());
            return new ServerOutcome(index, Status.FOUND_ON_SERVER,
                    "The server has " + entry.targetType() + "/" + entry.targetId() + ".");
        } catch (ServerOperationException failure) {
            if (failure.kind() == ServerOperationException.Kind.NOT_FOUND) {
                return new ServerOutcome(index, Status.MISSING,
                        "Neither the loaded data nor the server has "
                                + entry.targetType() + "/" + entry.targetId() + ".");
            }
            return new ServerOutcome(index, Status.UNCHECKED,
                    "Could not check on the server: " + ServerErrors.describe(failure));
        } catch (RuntimeException failure) {
            return new ServerOutcome(index, Status.UNCHECKED,
                    "Could not check on the server: " + ServerErrors.describe(failure));
        }
    }

    private record ServerOutcome(int index, Status status, String detail) {
    }

    TableView<Entry> table() {
        return table;
    }

    Label summaryLabel() {
        return summaryLabel;
    }

    Label statusLabel() {
        return statusLabel;
    }

    CheckBox problemsOnly() {
        return problemsOnly;
    }

    Button checkServerButton() {
        return checkServerButton;
    }

    TableColumn<Entry, String> openColumn() {
        return openColumn;
    }
}
