package com.spiraleyes.fhirviewer.ui;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.ActivePackage;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;
import com.spiraleyes.fhirviewer.service.IgPackageManager;
import com.spiraleyes.fhirviewer.service.ValidationGrouping;
import com.spiraleyes.fhirviewer.service.ValidationGrouping.IssueGroup;
import com.spiraleyes.fhirviewer.service.ValidationReportExporter;
import com.spiraleyes.fhirviewer.service.ValidationReportFileWriter;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;

/**
 * The Validation Workbench: shows the last validation report of the window
 * grouped by severity, profile or resource, with the profiles, active packages,
 * unmet dependencies and unresolved profiles of the run, a Validate button, a
 * Re-run button, and HTML/JSON/CSV export.
 *
 * <p>The report is owned by {@link ValidationWorkbenchModel}. Editing the
 * resource does not change the shown report; only a new validation run replaces
 * it. Validate uses the window's profile picker; Re-run repeats the mode and
 * profile of the last run. Selecting an issue locates the element in the
 * resource tree with the same logic as the status bar.</p>
 */
final class ValidationWorkbenchDialog extends Dialog<Void> {

    /** Text shown when the active package set changed since the shown report. */
    static final String PACKAGES_CHANGED_BANNER =
            "The active IG packages changed since this run. Re-run to validate with the"
                    + " current packages.";

    /** How the issues are grouped in the table. */
    enum Grouping {
        BY_SEVERITY("By severity"),
        BY_PROFILE("By profile"),
        BY_RESOURCE("By resource");

        private final String label;

        Grouping(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** Export formats offered by the buttons. */
    enum Format {
        HTML("HTML", "html", "HTML report"),
        JSON("JSON", "json", "JSON report"),
        CSV("CSV", "csv", "CSV report");

        private final String title;
        private final String extension;
        private final String filterDescription;

        Format(String title, String extension, String filterDescription) {
            this.title = title;
            this.extension = extension;
            this.filterDescription = filterDescription;
        }
    }

    /** Picks the target file for an export; returns {@code null} when cancelled. */
    interface ExportChooser {
        Path choose(Format format);
    }

    /**
     * Runs validation and returns the new report, or {@code null} when nothing
     * is displayed. A {@code null} mode uses the window's profile picker;
     * otherwise the given mode and requested profile are used, so Re-run can
     * repeat the last run.
     */
    interface ValidationAction {
        ValidationReport validate(Mode mode, String requestedProfile);
    }

    /** The active package state of the window right now, for the change banner. */
    record PackageState(List<ActivePackage> activePackages, List<String> unmetDependencies,
            long revision) {

        PackageState {
            activePackages = activePackages == null ? List.of() : List.copyOf(activePackages);
            unmetDependencies = unmetDependencies == null ? List.of() : List.copyOf(unmetDependencies);
        }

        /** Reads the current state from the package manager. */
        static PackageState of(IgPackageManager manager) {
            if (manager == null) {
                return new PackageState(List.of(), List.of(), -1L);
            }
            List<ActivePackage> active = manager.getActivePackages().stream()
                    .map(pkg -> new ActivePackage(pkg.name(), pkg.version(), pkg.fhirVersion()))
                    .toList();
            return new PackageState(active, manager.getUnmetDependencies(),
                    manager.getRevision());
        }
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

    static final String ALL_SEVERITIES = "All severities";
    static final String NEEDS_PACKAGES_LABEL = ValidationGrouping.NEEDS_PACKAGES_LABEL;

    private final ValidationWorkbenchModel model;
    private final ValidationAction validateAction;
    private final Predicate<String> selectPath;
    private final Consumer<String> status;
    private final ExportChooser exportChooser;
    private final String initialFileName;
    private final Supplier<PackageState> packageState;

    private final Label headerLabel = new Label();
    private final Label bannerLabel = new Label(PACKAGES_CHANGED_BANNER);
    private final Label profilesLabel = new Label();
    private final Label dependenciesLabel = new Label();
    private final Label detailsLabel = new Label("Select an issue to see its position and flags.");
    private final Label statusLabel = new Label(" ");
    private final ComboBox<Grouping> groupingChoice = new ComboBox<>();
    private final ComboBox<String> severityFilter = new ComboBox<>();
    private final Button validateButton = new Button("Validate");
    private final Button rerunButton = new Button("Re-run");
    private final Button exportHtmlButton = new Button("Export HTML...");
    private final Button exportJsonButton = new Button("Export JSON...");
    private final Button exportCsvButton = new Button("Export CSV...");
    private final TreeTableView<Row> table = new TreeTableView<>();

    private boolean closed;

    /** A workbench without a package-state supplier: the change banner stays hidden. */
    ValidationWorkbenchDialog(ValidationWorkbenchModel model,
            ValidationAction validateAction,
            Predicate<String> selectPath,
            Consumer<String> status,
            ExportChooser exportChooser, String initialFileName) {
        this(model, validateAction, selectPath, status, exportChooser, initialFileName, null);
    }

    ValidationWorkbenchDialog(ValidationWorkbenchModel model,
            ValidationAction validateAction,
            Predicate<String> selectPath,
            Consumer<String> status,
            ExportChooser exportChooser, String initialFileName,
            Supplier<PackageState> packageState) {
        this.model = model == null ? new ValidationWorkbenchModel() : model;
        this.validateAction = validateAction;
        this.selectPath = selectPath == null ? path -> false : selectPath;
        this.status = status == null ? message -> { } : status;
        this.exportChooser = exportChooser;
        this.initialFileName = initialFileName;
        this.packageState = packageState;

        setTitle("Validation Workbench");
        setHeaderText("Validation results for the open resource");

        headerLabel.setWrapText(true);
        bannerLabel.setWrapText(true);
        profilesLabel.setWrapText(true);
        dependenciesLabel.setWrapText(true);
        detailsLabel.setWrapText(true);
        statusLabel.setWrapText(true);
        bannerLabel.getStyleClass().add("validation-banner");
        detailsLabel.getStyleClass().add("validation-details");
        statusLabel.getStyleClass().add("validation-status");
        bannerLabel.setVisible(false);
        bannerLabel.setManaged(false);

        groupingChoice.getItems().setAll(Grouping.values());
        groupingChoice.setValue(Grouping.BY_SEVERITY);
        groupingChoice.setOnAction(event -> refreshTable());

        severityFilter.getItems().setAll(ALL_SEVERITIES,
                ValidationIssue.Severity.FATAL.name(),
                ValidationIssue.Severity.ERROR.name(),
                ValidationIssue.Severity.WARNING.name(),
                ValidationIssue.Severity.INFORMATION.name());
        severityFilter.setValue(ALL_SEVERITIES);
        severityFilter.setOnAction(event -> refreshTable());

        validateButton.setOnAction(event -> validateNow());
        validateButton.setDisable(validateAction == null);
        rerunButton.setOnAction(event -> rerun());
        rerunButton.setDisable(validateAction == null);
        exportHtmlButton.setOnAction(event -> export(Format.HTML));
        exportJsonButton.setOnAction(event -> export(Format.JSON));
        exportCsvButton.setOnAction(event -> export(Format.CSV));

        configureTable();
        HBox controls = new HBox(8,
                new Label("Group by:"), groupingChoice,
                new Label("Severity:"), severityFilter,
                validateButton, rerunButton, exportHtmlButton, exportJsonButton, exportCsvButton);
        controls.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(8, headerLabel, bannerLabel, profilesLabel, dependenciesLabel,
                controls, table, detailsLabel, statusLabel);
        content.setPadding(new Insets(8));
        VBox.setVgrow(table, Priority.ALWAYS);
        content.setPrefWidth(1000);
        content.setPrefHeight(640);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        model.setListener(this::showReport);
        showReport(model.report());
        setOnHidden(event -> {
            closed = true;
            model.setListener(null);
        });
    }

    private void configureTable() {
        TreeTableColumn<Row, String> severityColumn = new TreeTableColumn<>("Severity");
        severityColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup()
                    ? row.groupLabel()
                    : row.issue().severity().name());
        });
        severityColumn.setPrefWidth(220);

        TreeTableColumn<Row, String> locationColumn = new TreeTableColumn<>("Location");
        locationColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : row.issue().location());
        });
        locationColumn.setPrefWidth(170);

        TreeTableColumn<Row, String> messageColumn = new TreeTableColumn<>("Message");
        messageColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : row.issue().message());
        });
        messageColumn.setPrefWidth(320);

        TreeTableColumn<Row, String> levelColumn = new TreeTableColumn<>("Level");
        levelColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : row.issue().level().getDisplayName());
        });
        levelColumn.setPrefWidth(100);

        TreeTableColumn<Row, String> profileColumn = new TreeTableColumn<>("Profile");
        profileColumn.setCellValueFactory(cell -> {
            Row row = cell.getValue().getValue();
            return new ReadOnlyStringWrapper(row.isGroup() ? "" : profileText(row.issue()));
        });
        profileColumn.setPrefWidth(150);

        table.getColumns().setAll(List.of(severityColumn, locationColumn, messageColumn,
                levelColumn, profileColumn));
        table.setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setShowRoot(false);
        table.setPlaceholder(new Label("No issues found"));
        table.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, selected) -> onRowSelected(selected));
    }

    /** Shows a report in the header, dependency block, banner and table. */
    private void showReport(ValidationReport report) {
        if (closed) {
            return;
        }
        updateHeader(report);
        updateDependencies(report);
        refreshPackageBanner();
        rerunButton.setDisable(validateAction == null || report == null
                || !report.getContext().hasRun());
        refreshTable();
    }

    private void updateHeader(ValidationReport report) {
        if (report == null) {
            headerLabel.setText("No validation report yet. Use Validate to validate the current resource.");
            profilesLabel.setText("");
            return;
        }
        ValidationRunContext context = report.getContext();
        String resource = !context.resourceLabel().isEmpty()
                ? context.resourceLabel()
                : (report.getResourceName().isBlank() ? "Resource" : report.getResourceName());
        StringBuilder sb = new StringBuilder();
        sb.append("Resource: ").append(resource).append('\n');
        sb.append("Source: ").append(context.sourceLabel().isEmpty()
                ? "Not recorded" : context.sourceLabel()).append('\n');
        sb.append("Validated: ").append(context.validatedAt() == null
                ? "Not recorded" : context.validatedAt().toString()).append('\n');
        sb.append("Mode: ").append(context.mode() == null
                ? "Not recorded" : context.mode().label()).append('\n');
        if (!context.requestedProfile().isEmpty()) {
            sb.append("Requested profile: ").append(context.requestedProfile()).append('\n');
        }
        sb.append("Result: ").append(report.isValid() ? "Valid" : "Not valid")
                .append(" - ").append(report.getSummary());
        headerLabel.setText(sb.toString());

        if (report.getValidatedProfiles().isEmpty()) {
            profilesLabel.setText("Profiles: FHIR R4 base only");
            return;
        }
        StringBuilder profiles = new StringBuilder("Profiles:");
        for (ValidationProfile profile : report.getValidatedProfiles()) {
            profiles.append('\n').append(profile.title().isEmpty()
                    ? profile.canonical() : profile.title());
            if (!profile.canonical().isEmpty()) {
                profiles.append(" - ").append(profile.canonical());
            }
            if (!profile.packageLabel().isEmpty()) {
                profiles.append(" (").append(profile.packageLabel()).append(')');
            }
        }
        profilesLabel.setText(profiles.toString());
    }

    /** Shows the active packages, unmet dependencies and unresolved-profile hints. */
    private void updateDependencies(ValidationReport report) {
        if (report == null) {
            dependenciesLabel.setText("");
            return;
        }
        dependenciesLabel.setText("Dependencies\n"
                + String.join("\n", ValidationReportExporter.dependencyLines(report)));
    }

    /** Shows the package-change banner when the current package state differs from the run. */
    void refreshPackageBanner() {
        ValidationReport report = model.report();
        boolean changed = false;
        if (report != null && packageState != null) {
            PackageState current = packageState.get();
            if (current != null) {
                changed = report.getContext().packageStateDiffers(current.revision(),
                        current.activePackages(), current.unmetDependencies());
            }
        }
        bannerLabel.setText(changed ? PACKAGES_CHANGED_BANNER : "");
        bannerLabel.setVisible(changed);
        bannerLabel.setManaged(changed);
    }

    private ValidationReport filteredReport(ValidationReport report) {
        String wanted = severityFilter.getValue();
        if (wanted == null || ALL_SEVERITIES.equals(wanted)) {
            return report;
        }
        List<ValidationIssue> kept = report.getIssues().stream()
                .filter(issue -> issue.severity().name().equals(wanted))
                .toList();
        return new ValidationReport(report.getResourceName(), kept,
                report.getValidatedProfiles(), report.getContext());
    }

    private void refreshTable() {
        ValidationReport report = model.report();
        if (report == null) {
            table.setRoot(null);
            return;
        }
        ValidationReport shown = filteredReport(report);
        Grouping grouping = groupingChoice.getValue() == null
                ? Grouping.BY_SEVERITY : groupingChoice.getValue();
        List<IssueGroup> groups = switch (grouping) {
            case BY_SEVERITY -> ValidationGrouping.bySeverity(shown);
            case BY_PROFILE -> ValidationGrouping.byProfile(shown);
            case BY_RESOURCE -> ValidationGrouping.byResource(shown);
        };

        TreeItem<Row> root = new TreeItem<>(Row.group("All"));
        root.setExpanded(true);
        for (IssueGroup group : groups) {
            TreeItem<Row> groupItem = new TreeItem<>(
                    Row.group(group.label() + " (" + group.total() + ")"));
            groupItem.setExpanded(true);
            for (int index : group.issueIndexes()) {
                groupItem.getChildren().add(
                        new TreeItem<>(Row.issue(shown.getIssues().get(index))));
            }
            root.getChildren().add(groupItem);
        }
        table.setRoot(root);
        table.getSelectionModel().clearSelection();
        detailsLabel.setText("Select an issue to see its position and flags.");
    }

    private void onRowSelected(TreeItem<Row> selected) {
        if (selected == null || selected.getValue() == null) {
            detailsLabel.setText("Select an issue to see its position and flags.");
            return;
        }
        Row row = selected.getValue();
        if (row.isGroup()) {
            detailsLabel.setText(row.groupLabel());
            return;
        }
        ValidationIssue issue = row.issue();
        detailsLabel.setText(describeIssue(issue));
        String located = IssueLocator.locate(issue, selectPath);
        if (located != null) {
            status.accept("Selected " + located + " in the resource tree.");
        }
    }

    private static String describeIssue(ValidationIssue issue) {
        StringBuilder sb = new StringBuilder();
        if (issue.line() == null) {
            sb.append("Position: line not recorded");
        } else {
            sb.append("Position: line ").append(issue.line());
            if (issue.column() != null) {
                sb.append(", column ").append(issue.column());
            }
        }
        List<String> flags = new ArrayList<>();
        if (issue.isProfileResolutionFailure()) {
            flags.add("profile resolution failure");
        }
        if (issue.isTerminologyResolutionFailure()) {
            flags.add("terminology resolution failure");
        }
        sb.append(" | Flags: ").append(flags.isEmpty() ? "none" : String.join(", ", flags));
        return sb.toString();
    }

    private static String profileText(ValidationIssue issue) {
        ValidationProfile profile = issue.profile();
        if (profile == null || profile.canonical().isEmpty()) {
            return issue.isProfileResolutionFailure() || issue.isTerminologyResolutionFailure()
                    ? NEEDS_PACKAGES_LABEL : "";
        }
        return profile.label().isEmpty() ? profile.canonical() : profile.label();
    }

    /** Runs validation through the window profile picker and shows the returned report. */
    private void validateNow() {
        validate(null, "");
    }

    /** Repeats the mode and profile of the last run on the current resource. */
    private void rerun() {
        ValidationReport last = model.report();
        if (last == null || !last.getContext().hasRun()) {
            statusLabel.setText("No previous run to repeat. Use Validate first.");
            validateNow();
            return;
        }
        ValidationRunContext context = last.getContext();
        validate(context.mode(), context.requestedProfile());
    }

    private void validate(Mode mode, String requestedProfile) {
        if (validateAction == null || closed) {
            return;
        }
        ValidationReport report = validateAction.validate(mode, requestedProfile);
        if (report == null) {
            statusLabel.setText("Nothing to validate. Open a FHIR resource first.");
            return;
        }
        if (model.report() != report) {
            model.setReport(report);
        } else {
            refreshPackageBanner();
        }
    }

    /** Exports the report in the given format; the dialog stays open and keeps the report. */
    void export(Format format) {
        if (closed || format == null) {
            return;
        }
        ValidationReport report = model.report();
        if (report == null) {
            statusLabel.setText("No report to export. Run Validate first.");
            return;
        }
        Path target;
        try {
            target = exportChooser != null ? exportChooser.choose(format) : chooseFile(format);
        } catch (RuntimeException failure) {
            String message = "Could not choose an export file: " + failure.getMessage();
            statusLabel.setText(message);
            status.accept(message);
            return;
        }
        if (target == null) {
            return;
        }
        String text = switch (format) {
            case HTML -> ValidationReportExporter.toHtml(report);
            case JSON -> ValidationReportExporter.toJson(report);
            case CSV -> ValidationReportExporter.toCsv(report);
        };
        ValidationReportFileWriter.Result result = ValidationReportFileWriter.write(target, text);
        String message = result.success()
                ? "Exported " + format.title + " report to " + target.getFileName() + "."
                : "Could not export the report: " + result.error();
        statusLabel.setText(message);
        status.accept(message);
    }

    private Path chooseFile(Format format) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export validation report");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(format.filterDescription, "*." + format.extension));
        if (initialFileName != null && !initialFileName.isBlank()) {
            String base = initialFileName.replace(' ', '-').toLowerCase(java.util.Locale.ROOT);
            chooser.setInitialFileName(base + "-validation." + format.extension);
        }
        Window window = getDialogPane().getScene() == null
                ? null : getDialogPane().getScene().getWindow();
        File file = chooser.showSaveDialog(window);
        if (file == null) {
            return null;
        }
        Path path = file.toPath();
        if (!path.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                .endsWith("." + format.extension)) {
            path = path.resolveSibling(path.getFileName() + "." + format.extension);
        }
        return path;
    }

    TreeTableView<Row> table() {
        return table;
    }

    Label headerLabel() {
        return headerLabel;
    }

    Label bannerLabel() {
        return bannerLabel;
    }

    Label profilesLabel() {
        return profilesLabel;
    }

    Label dependenciesLabel() {
        return dependenciesLabel;
    }

    Label detailsLabel() {
        return detailsLabel;
    }

    Label statusLabel() {
        return statusLabel;
    }

    ComboBox<Grouping> groupingChoice() {
        return groupingChoice;
    }

    ComboBox<String> severityFilter() {
        return severityFilter;
    }

    Button validateButton() {
        return validateButton;
    }

    Button rerunButton() {
        return rerunButton;
    }

    Button exportButton(Format format) {
        return switch (format) {
            case HTML -> exportHtmlButton;
            case JSON -> exportJsonButton;
            case CSV -> exportCsvButton;
        };
    }
}
