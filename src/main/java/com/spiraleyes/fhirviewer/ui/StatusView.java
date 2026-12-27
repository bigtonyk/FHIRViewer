package com.spiraleyes.fhirviewer.ui;

import java.util.List;
import java.util.function.Consumer;

import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationReport;

/**
 * Status bar with the current message plus the list of validation messages.
 */
public class StatusView extends VBox {

    private static final String READY_MESSAGE = "Ready. Use File > Open to load a FHIR JSON or XML resource.";

    private final Label statusLabel = new Label(READY_MESSAGE);
    private final ListView<ValidationIssue> issueList = new ListView<>();
    private final TitledPane issuesPane = new TitledPane("Validation messages", issueList);
    /**
     * The server-refusal panel is hidden until a write is refused. It is created on first
     * use so its ListView and title pane are not skinned and styled during startup.
     */
    private ListView<ServerWriteIssue> writeIssueList;
    private TitledPane refusalPane;
    private Consumer<ServerWriteIssue> writeIssueHandler = issue -> { };

    public StatusView() {
        getStyleClass().add("status-bar");
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setPadding(new Insets(6, 8, 6, 8));

        issueList.setCellFactory(view -> new IssueCell());
        issueList.setPrefHeight(120);
        VBox.setVgrow(issueList, Priority.ALWAYS);

        issuesPane.setExpanded(false);
        issuesPane.setCollapsible(true);

        getChildren().addAll(statusLabel, issuesPane);
    }

    /** Creates the hidden refusal panel the first time both a write issue and the view need it. */
    private void ensureRefusalPane() {
        if (refusalPane != null) {
            return;
        }
        writeIssueList = new ListView<>();
        writeIssueList.setCellFactory(view -> new WriteIssueCell());
        writeIssueList.setPrefHeight(120);
        VBox.setVgrow(writeIssueList, Priority.ALWAYS);
        writeIssueList.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, issue) -> {
                    if (issue != null) {
                        writeIssueHandler.accept(issue);
                    }
                });
        refusalPane = new TitledPane("Write refused by server", writeIssueList);
        refusalPane.setExpanded(true);
        refusalPane.setCollapsible(true);
        refusalPane.setVisible(false);
        refusalPane.setManaged(false);
        getChildren().add(refusalPane);
    }

    /** Sets the status message shown in the status bar. */
    public void setStatus(String message) {
        statusLabel.setText(message == null || message.isBlank() ? READY_MESSAGE : message);
    }

    /** Displays the messages of a validation report. */
    public void showValidation(ValidationReport report) {
        issueList.getItems().setAll(report.getIssues());
        issuesPane.setText("Validation messages (" + report.getIssues().size() + ")");
        issuesPane.setExpanded(report.hasIssues());
        setStatus(report.getSummary());
    }

    /**
     * Registers the handler invoked when the user selects a validation
     * message, so the matching element can be highlighted in the resource tree
     * (Update 13).
     */
    public void setOnIssueSelected(Consumer<ValidationIssue> handler) {
        issueList.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, issue) -> {
                    if (issue != null && handler != null) {
                        handler.accept(issue);
                    }
                });
    }

    /** Removes the currently displayed validation messages. */
    public void clearValidation() {
        issueList.getItems().clear();
        issuesPane.setText("Validation messages");
        issuesPane.setExpanded(false);
    }

    /**
     * Shows the server's refusal issues in the "Write refused by server" panel.
     */
    public void showWriteIssues(List<ServerWriteIssue> issues) {
        if (issues == null || issues.isEmpty()) {
            clearWriteIssues();
            return;
        }
        ensureRefusalPane();
        writeIssueList.getItems().setAll(issues);
        refusalPane.setText("Write refused by server (" + issues.size() + ")");
        refusalPane.setVisible(true);
        refusalPane.setManaged(true);
        refusalPane.setExpanded(true);
    }

    /** Hides the refusal panel and clears its issues. */
    public void clearWriteIssues() {
        if (writeIssueList == null) {
            return;
        }
        writeIssueList.getItems().clear();
        refusalPane.setText("Write refused by server");
        refusalPane.setVisible(false);
        refusalPane.setManaged(false);
    }

    /** Registers the handler called when the user picks a refusal issue. */
    public void setOnWriteIssueSelected(Consumer<ServerWriteIssue> handler) {
        writeIssueHandler = handler == null ? issue -> { } : handler;
    }

    ListView<ServerWriteIssue> writeIssueList() {
        ensureRefusalPane();
        return writeIssueList;
    }

    TitledPane refusalPane() {
        ensureRefusalPane();
        return refusalPane;
    }

    /** List cell for one server refusal issue, with severity colouring. */
    private static final class WriteIssueCell extends ListCell<ServerWriteIssue> {

        @Override
        protected void updateItem(ServerWriteIssue item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setText(null);
                return;
            }
            setText(item.getDisplayText());
            setWrapText(true);
            getStyleClass().removeAll("status-error", "status-warning");
            if (item.issue().isError()) {
                getStyleClass().add("status-error");
            } else {
                getStyleClass().add("status-warning");
            }
        }
    }

    /** List cell that renders a validation message, including its severity. */
    private static final class IssueCell extends ListCell<ValidationIssue> {

        @Override
        protected void updateItem(ValidationIssue item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            setText(item.getDisplayText());
            setWrapText(true);
            getStyleClass().removeAll("status-error", "status-warning");
            switch (item.severity()) {
                case FATAL, ERROR -> getStyleClass().add("status-error");
                case WARNING -> getStyleClass().add("status-warning");
                case INFORMATION -> { }
            }
        }
    }
}