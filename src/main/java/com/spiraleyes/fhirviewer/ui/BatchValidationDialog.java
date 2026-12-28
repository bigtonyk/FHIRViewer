package com.spiraleyes.fhirviewer.ui;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.service.ValidationBatchService;
import com.spiraleyes.fhirviewer.service.ValidationGrouping;
import com.spiraleyes.fhirviewer.service.ValidationGrouping.IssueGroup;
import com.spiraleyes.fhirviewer.service.ValidationReportExporter;
import com.spiraleyes.fhirviewer.service.ValidationReportFileWriter;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;

/**
 * The Batch Validation dialog: validates several resources at once and shows one
 * report grouped by resource, with severity and profile inside each resource.
 *
 * <p>Inputs can be local files (multi-select), the resources of the open Bundle,
 * or a server search result page. Server data is only read, never written. The
 * batch runs on a background thread with a progress line and a Cancel button;
 * cancelling keeps the finished reports and marks the batch as partial. Export
 * offers the same HTML, JSON and CSV formats as the single workbench.</p>
 */
final class BatchValidationDialog extends Dialog<Void> {

    /** One entry of the profile picker: automatic, base R4 only, or an explicit profile. */
    record ProfileOption(String label, String canonical) {

        @Override
        public String toString() {
            return label;
        }
    }

    /** Runs a batch; the real implementation is {@link ValidationBatchService#run}. */
    @FunctionalInterface
    interface BatchRunner {
        ValidationBatchReport run(List<ValidationBatchService.Input> inputs,
                String requestedProfile,
                ValidationBatchService.ProgressListener progress,
                BooleanSupplier cancelled);
    }

    /** One table row: either a group heading or an issue. */
    record Row(String groupLabel, ValidationIssue issue) {

        boolean isGroup() {
            return issue == null;
        }

        static Row group(String label) {
            return new Row(label, null);
        }

        static Row issue(ValidationIssue issue) {
            return new Row("", issue);
        }
    }

    private final BatchRunner runner;
    private final Supplier<List<Path>> filePicker;
    private final Supplier<List<ValidationBatchService.Input>> bundleInputs;
    private final Supplier<List<ValidationBatchService.Input>> searchInputs;
    private final Supplier<List<ProfileOption>> profileOptions;
    private final ValidationWorkbenchDialog.ExportChooser exportChooser;
    private final Consumer<String> status;

    private final Label headerLabel = new Label(
            "Choose resources to validate in one batch. Servers are only read.");
    private final ListView<ValidationBatchService.Input> inputList = new ListView<>();
    private final ComboBox<ProfileOption> profileChoice = new ComboBox<>();
    private final Button addFilesButton = new Button("Add Files...");
    private final Button addBundleButton = new Button("Add Open Bundle");
    private final Button addSearchButton = new Button("Add Search Results...");
    private final Button clearButton = new Button("Clear");
    private final Button runButton = new Button("Validate");
    private final Button cancelButton = new Button("Cancel");
    private final Button exportHtmlButton = new Button("Export HTML...");
    private final Button exportJsonButton = new Button("Export JSON...");
    private final Button exportCsvButton = new Button("Export CSV...");
    private final Label progressLabel = new Label(" ");
    private final Label summaryLabel = new Label(" ");
    private final Label statusLabel = new Label(" ");
    private final TreeTableView<Row> table = new TreeTableView<>();

    private ValidationBatchReport batch;
    private final AtomicBoolean cancelRequested = new AtomicBoolean();
    private volatile boolean running;
    private volatile boolean closed;

    BatchValidationDialog(BatchRunner runner,
            Supplier<List<Path>> filePicker,
            Supplier<List<ValidationBatchService.Input>> bundleInputs,
            Supplier<List<ValidationBatchService.Input>> searchInputs,
            Supplier<List<ProfileOption>> profileOptions,
            ValidationWorkbenchDialog.ExportChooser exportChooser,
            Consumer<String> status) {
        this.runner = runner;
        this.filePicker = filePicker;
        this.bundleInputs = bundleInputs;
        this.searchInputs = searchInputs;
        this.profileOptions = profileOptions;
        this.exportChooser = exportChooser;
        this.status = status == null ? message -> { } : status;

        setTitle("Batch Validation");
        setResizable(true);
        setHeaderText("Validate several resources and export one report");

        headerLabel.setWrapText(true);
        progressLabel.setWrapText(true);
        summaryLabel.setWrapText(true);
        statusLabel.setWrapText(true);
        progressLabel.getStyleClass().add("validation-details");
        statusLabel.getStyleClass().add("validation-status");

        inputList.setPrefHeight(110);
        inputList.setPlaceholder(new Label("No resources chosen yet."));
        inputList.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(ValidationBatchService.Input item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.sourceLabel());
            }
        });

        addFilesButton.setOnAction(event -> addFiles());
        addBundleButton.setOnAction(event -> addFromBundle());
        addSearchButton.setOnAction(event -> addFromSearch());
        clearButton.setOnAction(event -> {
            if (!running) {
                inputList.getItems().clear();
                statusLabel.setText("Inputs cleared.");
            }
        });
        runButton.setOnAction(event -> startRun());
        cancelButton.setOnAction(event -> requestCancel());
        cancelButton.setDisable(true);
        exportHtmlButton.setOnAction(event -> export(ValidationWorkbenchDialog.Format.HTML));
        exportJsonButton.setOnAction(event -> export(ValidationWorkbenchDialog.Format.JSON));
        exportCsvButton.setOnAction(event -> export(ValidationWorkbenchDialog.Format.CSV));

        refreshProfileOptions();
        configureTable();
        setControlsDisabled(false);

        HBox inputButtons = new HBox(8, addFilesButton, addBundleButton, addSearchButton, clearButton);
        inputButtons.setAlignment(Pos.CENTER_LEFT);
        HBox runButtons = new HBox(8, new Label("Profile:"), profileChoice, runButton, cancelButton,
                exportHtmlButton, exportJsonButton, exportCsvButton);
        runButtons.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(8, headerLabel, inputButtons, inputList, runButtons,
                progressLabel, summaryLabel, table, statusLabel);
        content.setPadding(new Insets(8));
        VBox.setVgrow(table, Priority.ALWAYS);
        content.setPrefWidth(1000);
        content.setPrefHeight(640);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        setOnHidden(event -> {
            closed = true;
            cancelRequested.set(true);
        });
    }

    private void refreshProfileOptions() {
        List<ProfileOption> options = profileOptions == null ? null : profileOptions.get();
        if (options == null || options.isEmpty()) {
            options = List.of(
                    new ProfileOption("Automatic (meta.profile)", ""),
                    new ProfileOption("FHIR R4 base only",
                            com.spiraleyes.fhirviewer.service.ValidationService.BASE_DEFINITION_ONLY));
        }
        profileChoice.getItems().setAll(options);
        profileChoice.getSelectionModel().select(0);
    }

    private void configureTable() {
        TreeTableColumn<Row, String> titleColumn = new TreeTableColumn<>("Resource / Severity");
        titleColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup()
                    ? row.groupLabel()
                    : row.issue().severity().name());
        });
        titleColumn.setPrefWidth(240);

        TreeTableColumn<Row, String> locationColumn = new TreeTableColumn<>("Location");
        locationColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : row.issue().location());
        });
        locationColumn.setPrefWidth(160);

        TreeTableColumn<Row, String> messageColumn = new TreeTableColumn<>("Message");
        messageColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : row.issue().message());
        });
        messageColumn.setPrefWidth(340);

        TreeTableColumn<Row, String> profileColumn = new TreeTableColumn<>("Profile");
        profileColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : profileText(row.issue()));
        });
        profileColumn.setPrefWidth(170);

        table.getColumns().setAll(List.of(titleColumn, locationColumn, messageColumn, profileColumn));
        table.setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setShowRoot(false);
        table.setPlaceholder(new Label("No batch report yet"));
    }

    private void addFiles() {
        if (running) {
            return;
        }
        List<Path> paths;
        try {
            paths = filePicker != null ? filePicker.get() : chooseFiles();
        } catch (RuntimeException problem) {
            String message = "Could not choose files: " + messageOf(problem);
            statusLabel.setText(message);
            status.accept(message);
            return;
        }
        if (paths == null || paths.isEmpty()) {
            return;
        }
        List<ValidationBatchService.Input> inputs = new ArrayList<>();
        for (Path path : paths) {
            inputs.add(ValidationBatchService.Input.file(path));
        }
        addInputs(inputs);
    }

    private void addFromBundle() {
        if (running) {
            return;
        }
        List<ValidationBatchService.Input> inputs = bundleInputs == null
                ? List.of() : bundleInputs.get();
        if (inputs == null || inputs.isEmpty()) {
            statusLabel.setText("No open Bundle with resources. Open a Bundle first.");
            return;
        }
        addInputs(inputs);
    }

    private void addFromSearch() {
        if (running) {
            return;
        }
        List<ValidationBatchService.Input> inputs = searchInputs == null
                ? List.of() : searchInputs.get();
        if (inputs == null || inputs.isEmpty()) {
            statusLabel.setText("No search result was chosen.");
            return;
        }
        addInputs(inputs);
    }

    /** Adds inputs to the list, skipping ones already present. */
    void addInputs(List<ValidationBatchService.Input> inputs) {
        if (running || inputs == null) {
            return;
        }
        List<ValidationBatchService.Input> current = new ArrayList<>(inputList.getItems());
        Set<String> keys = new HashSet<>();
        for (ValidationBatchService.Input input : current) {
            keys.add(keyOf(input));
        }
        int added = 0;
        for (ValidationBatchService.Input input : inputs) {
            if (input != null && keys.add(keyOf(input))) {
                current.add(input);
                added++;
            }
        }
        inputList.getItems().setAll(current);
        String message = added + (added == 1 ? " resource added." : " resources added.");
        statusLabel.setText(message);
        status.accept(message);
    }

    private static String keyOf(ValidationBatchService.Input input) {
        if (input.path() != null) {
            return "file:" + input.path().toAbsolutePath();
        }
        return "res:" + input.sourceLabel() + ":"
                + System.identityHashCode(input.resource());
    }

    private List<Path> chooseFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Choose FHIR resource files");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("FHIR resources", "*.json", "*.xml"),
                new FileChooser.ExtensionFilter("FHIR JSON", "*.json"),
                new FileChooser.ExtensionFilter("FHIR XML", "*.xml"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        Window window = getDialogPane().getScene() == null
                ? null : getDialogPane().getScene().getWindow();
        List<File> files = chooser.showOpenMultipleDialog(window);
        if (files == null) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (File file : files) {
            paths.add(file.toPath());
        }
        return paths;
    }

    private void startRun() {
        if (runner == null || running) {
            return;
        }
        List<ValidationBatchService.Input> inputs = new ArrayList<>(inputList.getItems());
        if (inputs.isEmpty()) {
            statusLabel.setText("Choose at least one resource to validate.");
            return;
        }
        ProfileOption option = profileChoice.getValue();
        String requestedProfile = option == null ? "" : option.canonical();
        running = true;
        cancelRequested.set(false);
        batch = null;
        refreshTable();
        summaryLabel.setText("");
        progressLabel.setText("Starting validation ...");
        statusLabel.setText("Validating " + inputs.size() + " resource(s) ...");
        setControlsDisabled(true);
        cancelButton.setDisable(false);

        Thread worker = new Thread(() -> {
            ValidationBatchReport result = null;
            RuntimeException failure = null;
            try {
                result = runner.run(inputs, requestedProfile,
                        (completed, total, label) -> Platform.runLater(() -> {
                            if (!closed) {
                                int shownTotal = Math.max(total, completed + 1);
                                progressLabel.setText("Validating " + label + " ("
                                        + (completed + 1) + " of " + shownTotal + ") ...");
                            }
                        }),
                        cancelRequested::get);
            } catch (RuntimeException problem) {
                failure = problem;
            }
            ValidationBatchReport finalResult = result;
            RuntimeException finalFailure = failure;
            Platform.runLater(() -> finishRun(finalResult, finalFailure));
        }, "fhir-batch-validation");
        worker.setDaemon(true);
        worker.start();
    }

    private void requestCancel() {
        if (!running) {
            return;
        }
        cancelRequested.set(true);
        cancelButton.setDisable(true);
        progressLabel.setText("Cancelling - keeping the reports already finished ...");
    }

    private void finishRun(ValidationBatchReport result, RuntimeException failure) {
        running = false;
        if (closed) {
            return;
        }
        setControlsDisabled(false);
        cancelButton.setDisable(true);
        if (failure != null) {
            String message = "Batch validation could not be completed: " + messageOf(failure);
            statusLabel.setText(message);
            status.accept(message);
            progressLabel.setText(" ");
            return;
        }
        batch = result;
        refreshTable();
        setControlsDisabled(false);
        if (result == null) {
            statusLabel.setText("Batch validation returned no report.");
            return;
        }
        summaryLabel.setText(result.getSummary());
        if (!result.notices().isEmpty()) {
            summaryLabel.setText(result.getSummary() + " - " + String.join(" ", result.notices()));
        }
        progressLabel.setText(result.partial()
                ? ValidationReportExporter.PARTIAL_BATCH_NOTE
                : "Validated " + result.resourceCount() + " resource(s).");
        String message = result.partial()
                ? "Batch validation cancelled. Partial report kept: " + result.getSummary() + "."
                : "Batch validation finished: " + result.getSummary() + ".";
        statusLabel.setText(message);
        status.accept(message);
    }

    private void setControlsDisabled(boolean disabled) {
        addFilesButton.setDisable(disabled);
        addBundleButton.setDisable(disabled);
        addSearchButton.setDisable(disabled);
        clearButton.setDisable(disabled);
        runButton.setDisable(disabled || runner == null);
        profileChoice.setDisable(disabled);
        exportHtmlButton.setDisable(disabled || batch == null);
        exportJsonButton.setDisable(disabled || batch == null);
        exportCsvButton.setDisable(disabled || batch == null);
    }

    private void refreshTable() {
        if (batch == null) {
            table.setRoot(null);
            return;
        }
        TreeItem<Row> root = new TreeItem<>(Row.group("All"));
        root.setExpanded(true);
        for (ValidationBatchReport.Entry entry : batch.entries()) {
            String label = entry.resourceName().isBlank() ? "Resource" : entry.resourceName();
            if (entry.failed()) {
                label += " (failed)";
            } else if (entry.isValid()) {
                label += " (valid)";
            } else {
                int issues = entry.report().getIssues().size();
                label += " (" + issues + (issues == 1 ? " issue" : " issues") + ")";
            }
            TreeItem<Row> resourceItem = new TreeItem<>(Row.group(label));
            resourceItem.setExpanded(true);
            ValidationReport report = entry.report();
            for (IssueGroup severityGroup : ValidationGrouping.bySeverity(report)) {
                TreeItem<Row> severityItem = new TreeItem<>(
                        Row.group(severityGroup.label() + " (" + severityGroup.total() + ")"));
                severityItem.setExpanded(true);
                List<ValidationIssue> severityIssues = new ArrayList<>();
                for (int index : severityGroup.issueIndexes()) {
                    severityIssues.add(report.getIssues().get(index));
                }
                ValidationReport slice = new ValidationReport(report.getResourceName(),
                        severityIssues, report.getValidatedProfiles(), report.getContext());
                for (IssueGroup profileGroup : ValidationGrouping.byProfile(slice)) {
                    TreeItem<Row> profileItem = new TreeItem<>(
                            Row.group(profileGroup.label() + " (" + profileGroup.total() + ")"));
                    profileItem.setExpanded(true);
                    for (int sliceIndex : profileGroup.issueIndexes()) {
                        profileItem.getChildren().add(new TreeItem<>(
                                Row.issue(severityIssues.get(sliceIndex))));
                    }
                    severityItem.getChildren().add(profileItem);
                }
                resourceItem.getChildren().add(severityItem);
            }
            root.getChildren().add(resourceItem);
        }
        table.setRoot(root);
    }

    private static String profileText(ValidationIssue issue) {
        ValidationProfile profile = issue.profile();
        if (profile == null || profile.canonical().isEmpty()) {
            return issue.isProfileResolutionFailure() || issue.isTerminologyResolutionFailure()
                    ? ValidationGrouping.NEEDS_PACKAGES_LABEL : "";
        }
        return profile.label().isEmpty() ? profile.canonical() : profile.label();
    }

    /** Exports the batch report in the given format; the dialog stays open. */
    void export(ValidationWorkbenchDialog.Format format) {
        if (closed || format == null) {
            return;
        }
        if (batch == null) {
            statusLabel.setText("No batch report to export. Run Validate first.");
            return;
        }
        Path target;
        try {
            target = exportChooser != null ? exportChooser.choose(format) : chooseFile(format);
        } catch (RuntimeException problem) {
            String message = "Could not choose an export file: " + problem.getMessage();
            statusLabel.setText(message);
            status.accept(message);
            return;
        }
        if (target == null) {
            return;
        }
        String text = switch (format) {
            case HTML -> ValidationReportExporter.toHtml(batch);
            case JSON -> ValidationReportExporter.toJson(batch);
            case CSV -> ValidationReportExporter.toCsv(batch);
        };
        ValidationReportFileWriter.Result result = ValidationReportFileWriter.write(target, text);
        String message = result.success()
                ? "Exported " + format.name() + " batch report to " + target.getFileName() + "."
                : "Could not export the batch report: " + result.error();
        statusLabel.setText(message);
        status.accept(message);
    }

    private Path chooseFile(ValidationWorkbenchDialog.Format format) {
        String extension = switch (format) {
            case HTML -> "html";
            case JSON -> "json";
            case CSV -> "csv";
        };
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export batch validation report");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(format.name() + " batch report", "*." + extension));
        chooser.setInitialFileName("validation-batch." + extension);
        Window window = getDialogPane().getScene() == null
                ? null : getDialogPane().getScene().getWindow();
        File file = chooser.showSaveDialog(window);
        if (file == null) {
            return null;
        }
        Path path = file.toPath();
        if (!path.getFileName().toString().toLowerCase(Locale.ROOT)
                .endsWith("." + extension)) {
            path = path.resolveSibling(path.getFileName() + "." + extension);
        }
        return path;
    }

    private static String messageOf(Throwable problem) {
        if (problem == null) {
            return "Unknown error.";
        }
        return problem.getMessage() == null || problem.getMessage().isBlank()
                ? problem.getClass().getSimpleName() : problem.getMessage();
    }

    ValidationBatchReport batchReport() {
        return batch;
    }

    boolean isRunning() {
        return running;
    }

    ListView<ValidationBatchService.Input> inputList() {
        return inputList;
    }

    ComboBox<ProfileOption> profileChoice() {
        return profileChoice;
    }

    Button addFilesButton() {
        return addFilesButton;
    }

    Button addBundleButton() {
        return addBundleButton;
    }

    Button addSearchButton() {
        return addSearchButton;
    }

    Button clearButton() {
        return clearButton;
    }

    Button runButton() {
        return runButton;
    }

    Button cancelButton() {
        return cancelButton;
    }

    Button exportButton(ValidationWorkbenchDialog.Format format) {
        return switch (format) {
            case HTML -> exportHtmlButton;
            case JSON -> exportJsonButton;
            case CSV -> exportCsvButton;
        };
    }

    Label progressLabel() {
        return progressLabel;
    }

    Label summaryLabel() {
        return summaryLabel;
    }

    Label statusLabel() {
        return statusLabel;
    }

    Label headerLabel() {
        return headerLabel;
    }

    TreeTableView<Row> table() {
        return table;
    }
}
