package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.spiraleyes.fhirviewer.service.ReferenceBundleIssueFinder.Issue;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Lists every missing or external reference in the loaded Bundle.
 *
 * <p>Each row names the Bundle entry that holds the reference, the element path inside
 * that entry, the reference text, its status and the detail. Clicking a row opens the
 * entry in the viewer and selects the reference element. The dialog stays open, so the
 * user can walk through the other rows.</p>
 */
final class BundleReferenceIssuesDialog extends Dialog<Void> {

    private final List<Issue> issues = new ArrayList<>();
    private final TableView<Issue> table = new TableView<>();
    private final Label summaryLabel = new Label();
    private final Label statusLabel = new Label(" ");
    private final Function<Issue, String> opener;

    BundleReferenceIssuesDialog(String bundleName, List<Issue> issues,
            Function<Issue, String> opener) {
        if (issues != null) {
            this.issues.addAll(issues);
        }
        this.opener = opener == null ? issue -> null : opener;

        setTitle("Bundle Reference Check");
        setHeaderText("Missing and external references in " + bundleName);

        configureTable();

        VBox content = new VBox(8, summaryLabel, table, statusLabel);
        content.setPadding(new Insets(8));
        VBox.setVgrow(table, Priority.ALWAYS);
        content.setPrefWidth(980);
        content.setPrefHeight(460);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        updateSummary();
        table.getItems().setAll(this.issues);
        // Clicking a row opens the entry that holds the reference.
        table.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, selected) -> {
                    if (selected != null) {
                        openRow(selected);
                    }
                });
    }

    private void configureTable() {
        TableColumn<Issue, String> entryColumn = new TableColumn<>("Entry");
        entryColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().entryName()));
        entryColumn.setPrefWidth(180);

        TableColumn<Issue, String> pathColumn = new TableColumn<>("Element");
        pathColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().reference().path()));
        pathColumn.setPrefWidth(310);

        TableColumn<Issue, String> targetColumn = new TableColumn<>("Reference");
        targetColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().reference().target()));
        targetColumn.setPrefWidth(270);

        TableColumn<Issue, String> statusColumn = new TableColumn<>("Status");
        statusColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().reference().status().label()));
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
                Issue row = getTableRow() == null ? null : getTableRow().getItem();
                if (row != null) {
                    getStyleClass().add(row.reference().status() == Status.MISSING
                            ? "status-error" : "status-warning");
                }
            }
        });
        statusColumn.setPrefWidth(190);

        TableColumn<Issue, String> detailColumn = new TableColumn<>("Detail");
        detailColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().reference().detail()));
        detailColumn.setPrefWidth(190);

        table.getColumns().setAll(List.of(entryColumn, pathColumn, targetColumn, statusColumn,
                detailColumn));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        table.setPlaceholder(new Label("No missing or external references in this Bundle."));
    }

    private void openRow(Issue issue) {
        String message = opener.apply(issue);
        if (message != null) {
            statusLabel.setText(message);
        }
    }

    private void updateSummary() {
        long missing = issues.stream()
                .filter(issue -> issue.reference().status() == Status.MISSING).count();
        long external = issues.stream()
                .filter(issue -> issue.reference().status() == Status.EXTERNAL).count();
        if (issues.isEmpty()) {
            summaryLabel.setText("All references in this Bundle resolve in the loaded data.");
            statusLabel.setText("No action is needed.");
            return;
        }
        String summary = issues.size()
                + (issues.size() == 1 ? " reference needs" : " references need")
                + " attention: " + missing + " missing, " + external + " another server.";
        summaryLabel.setText(summary);
        statusLabel.setText("Click a row to open its resource and select the reference.");
    }

    TableView<Issue> table() {
        return table;
    }

    Label summaryLabel() {
        return summaryLabel;
    }

    Label statusLabel() {
        return statusLabel;
    }
}
