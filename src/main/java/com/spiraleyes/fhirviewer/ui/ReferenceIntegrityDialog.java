package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenKind;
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
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Shows the references found in the open resource and whether each target exists.
 *
 * <p>The list marks missing references clearly and can hide everything else. When the
 * resource came from a configured server, unresolved references are checked on that server
 * when the dialog opens and again through the button. Selecting a row asks the window to
 * select the matching element in the resource tree. Double-clicking a row, pressing Enter
 * on it, or pressing Open asks the window to open the row's target. Below that list,
 * the same screen lists the references in the loaded data that point to the open
 * resource; clicking one opens the resource that holds it and selects the reference.</p>
 */
final class ReferenceIntegrityDialog extends Dialog<Void> {

    /** Wide enough for both reference tables without cutting their columns. */
    static final double DIALOG_WIDTH = 1040;

    /**
     * The whole-Bundle view of the dialog, shown when one Bundle entry is open. The scope
     * toggle is visible only when this is given.
     */
    record BundleScope(ReferenceIntegrityChecker.Report report, Consumer<String> locate,
            Function<Entry, OpenTarget> openTargets, ReferenceOpenActions openActions) {
    }

    private final FhirServerService serverService;
    private final FhirServerConfiguration server;
    /** The configured servers, so an external reference can open on its own server. */
    private final List<FhirServerConfiguration> servers = new ArrayList<>();
    private final Consumer<String> resourceLocate;
    private final Function<Entry, OpenTarget> resourceOpenTargets;
    private final ReferenceOpenActions resourceOpenActions;
    private final BundleScope bundleScope;

    /** The callbacks of the active scope: the displayed resource or the whole Bundle. */
    private Consumer<String> locate;
    private Function<Entry, OpenTarget> openTargets;
    private ReferenceOpenActions openActions;

    private final List<Entry> resourceEntries = new ArrayList<>();
    private final List<Entry> bundleEntries = new ArrayList<>();
    /** The entries of the active scope; server check results stay in each scope's list. */
    private List<Entry> entries;
    private final List<Inbound> inboundEntries = new ArrayList<>();
    private final TableView<Entry> table = new TableView<>();
    private final TableView<Inbound> inboundTable = new TableView<>();
    private final Label inboundNote = new Label();
    private final Label fromLabel = new Label("References from this resource");
    private final Label tablePlaceholder = new Label("No references found in the open resource.");
    private TableColumn<Entry, String> openColumn;
    private final Label summaryLabel = new Label();
    private final Label statusLabel = new Label(" ");
    private final CheckBox problemsOnly = new CheckBox("Show only missing or external references");
    private final CheckBox scopeToggle = new CheckBox("Check the whole Bundle");
    private final Button checkServerButton = new Button("Check on server");
    private final Button openButton = new Button("Open");

    private BackgroundTasks.Running checkTask;
    private BackgroundTasks.Running openTask;
    private boolean closed;

    ReferenceIntegrityDialog(FhirServerService serverService, FhirServerConfiguration server,
            ReferenceIntegrityChecker.Report report, Consumer<String> locate,
            Function<Entry, OpenTarget> openTargets, ReferenceOpenActions openActions,
            List<Inbound> inbound) {
        this(serverService, server, report, locate, openTargets, openActions, inbound, null);
    }

    ReferenceIntegrityDialog(FhirServerService serverService, FhirServerConfiguration server,
            ReferenceIntegrityChecker.Report report, Consumer<String> locate,
            Function<Entry, OpenTarget> openTargets, ReferenceOpenActions openActions,
            List<Inbound> inbound, BundleScope bundleScope) {
        this(serverService, server, report, locate, openTargets, openActions, inbound,
                bundleScope, List.of());
    }

    ReferenceIntegrityDialog(FhirServerService serverService, FhirServerConfiguration server,
            ReferenceIntegrityChecker.Report report, Consumer<String> locate,
            Function<Entry, OpenTarget> openTargets, ReferenceOpenActions openActions,
            List<Inbound> inbound, BundleScope bundleScope,
            List<FhirServerConfiguration> configuredServers) {
        this.serverService = serverService;
        this.server = server;
        if (configuredServers != null) {
            this.servers.addAll(configuredServers);
        }
        this.resourceLocate = locate == null ? path -> { } : locate;
        this.resourceOpenTargets = openTargets == null ? entry -> null : openTargets;
        this.resourceOpenActions = openActions;
        this.bundleScope = bundleScope;
        this.locate = resourceLocate;
        this.openTargets = resourceOpenTargets;
        this.openActions = resourceOpenActions;
        this.resourceEntries.addAll(report.entries());
        if (bundleScope != null && bundleScope.report() != null) {
            this.bundleEntries.addAll(bundleScope.report().entries());
        }
        this.entries = resourceEntries;
        if (inbound != null) {
            inboundEntries.addAll(inbound);
        }

        setTitle("Reference Integrity");
        setHeaderText("References in the open resource");

        configureTable();
        configureInboundTable();
        problemsOnly.setOnAction(event -> refreshTable());
        checkServerButton.setOnAction(event -> checkOnServer());
        openButton.setOnAction(event -> requestOpen());
        openButton.setDisable(true);
        scopeToggle.setOnAction(event -> switchScope(scopeToggle.isSelected()));
        if (bundleScope == null) {
            scopeToggle.setVisible(false);
            scopeToggle.setManaged(false);
        }
        HBox controls = new HBox(12, problemsOnly, checkServerButton, openButton);
        controls.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        if (server != null) {
            inboundNote.setText("References to this resource from the server were not checked.");
        } else {
            inboundNote.setText("");
            inboundNote.setVisible(false);
            inboundNote.setManaged(false);
        }

        Label toLabel = new Label("References to this resource");
        fromLabel.setStyle("-fx-font-weight: bold;");
        toLabel.setStyle("-fx-font-weight: bold;");
        HBox fromRow = new HBox(16, fromLabel, scopeToggle);
        fromRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox content = new VBox(8, summaryLabel, controls, fromRow, table, toLabel, inboundNote,
                inboundTable, statusLabel);
        content.setPadding(new Insets(8));
        VBox.setVgrow(table, Priority.ALWAYS);
        content.setPrefWidth(980);
        content.setPrefHeight(640);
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
            if (openTask != null) {
                openTask.cancel();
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
        statusColumn.setPrefWidth(175);

        TableColumn<Entry, String> pathColumn = new TableColumn<>("Element");
        pathColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().path()));
        pathColumn.setPrefWidth(230);

        TableColumn<Entry, String> targetColumn = new TableColumn<>("Reference");
        targetColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().target()));
        targetColumn.setPrefWidth(215);

        openColumn = new TableColumn<>("Open");
        openColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                openHint(cell.getValue(), openTargets.apply(cell.getValue()))));
        openColumn.setPrefWidth(145);

        TableColumn<Entry, String> detailColumn = new TableColumn<>("Detail");
        detailColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().detail()));
        detailColumn.setPrefWidth(205);

        table.getColumns().setAll(List.of(statusColumn, pathColumn, targetColumn, openColumn,
                detailColumn));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        table.setPlaceholder(tablePlaceholder);
        table.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, selected) -> {
                    if (selected != null) {
                        locate.accept(selected.path());
                    }
                    updateOpenAction();
                });
        // Opening is a separate action: a single click only locates the element.
        table.setRowFactory(view -> {
            TableRow<Entry> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2
                        && !row.isEmpty()) {
                    requestOpen();
                }
            });
            return row;
        });
        table.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER
                    && table.getSelectionModel().getSelectedItem() != null) {
                requestOpen();
                event.consume();
            }
        });
    }

    /** Builds the table of references in the loaded data that point to this resource. */
    private void configureInboundTable() {
        TableColumn<Inbound, String> sourceColumn = new TableColumn<>("Resource");
        sourceColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().sourceName()));
        sourceColumn.setPrefWidth(320);

        TableColumn<Inbound, String> pathColumn = new TableColumn<>("Element");
        pathColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().path()));
        pathColumn.setPrefWidth(200);

        TableColumn<Inbound, String> targetColumn = new TableColumn<>("Reference");
        targetColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().target()));
        targetColumn.setPrefWidth(240);

        inboundTable.getColumns().setAll(List.of(sourceColumn, pathColumn, targetColumn));
        inboundTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        inboundTable.setPlaceholder(new Label(
                "No other resource in the loaded data points to this resource."));
        inboundTable.setPrefHeight(150);
        inboundTable.getItems().setAll(inboundEntries);
        // Clicking an inbound row opens the resource that holds the reference.
        inboundTable.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, selected) -> {
                    if (selected != null) {
                        requestOpenInbound(selected);
                    }
                });
    }

    /** Opens the resource that holds an inbound reference and selects the reference. */
    private void requestOpenInbound(Inbound inbound) {
        if (openTask != null && openTask.isRunning()) {
            return;
        }
        if (openActions == null) {
            statusLabel.setText("Opening a target is not available here.");
            return;
        }
        ReferenceOpenActions.Result result = openActions.openInbound(inbound);
        if (result.kind() == ReferenceOpenActions.Kind.OPENED) {
            close();
        } else if (result.message() != null) {
            statusLabel.setText(result.message());
        }
    }

    private void refreshTable() {
        boolean onlyProblems = problemsOnly.isSelected();
        List<Entry> shown = entries.stream()
                .filter(entry -> !onlyProblems || entry.isProblem())
                .toList();
        table.getItems().setAll(shown);
        checkServerButton.setDisable(server == null || !hasServerCheckable());
        updateOpenAction();
    }

    /** Enables Open only for a row that can open, and keeps it off while a read runs. */
    private void updateOpenAction() {
        Entry selected = table.getSelectionModel().getSelectedItem();
        OpenTarget target = selected == null ? null : openTargets.apply(selected);
        boolean running = openTask != null && openTask.isRunning();
        openButton.setDisable(running || target == null || !target.canOpen());
        scopeToggle.setDisable(running);
    }

    /** Switches the list between the displayed resource and the whole Bundle. */
    private void switchScope(boolean wholeBundle) {
        if (bundleScope == null) {
            return;
        }
        if (wholeBundle) {
            entries = bundleEntries;
            locate = bundleScope.locate() == null ? path -> { } : bundleScope.locate();
            openTargets = bundleScope.openTargets() == null ? entry -> null
                    : bundleScope.openTargets();
            openActions = bundleScope.openActions();
            setHeaderText("References in the whole Bundle");
            fromLabel.setText("References from the whole Bundle");
            tablePlaceholder.setText("No references found in the whole Bundle.");
        } else {
            entries = resourceEntries;
            locate = resourceLocate;
            openTargets = resourceOpenTargets;
            openActions = resourceOpenActions;
            setHeaderText("References in the open resource");
            fromLabel.setText("References from this resource");
            tablePlaceholder.setText("No references found in the open resource.");
        }
        table.getSelectionModel().clearSelection();
        refreshTable();
        updateSummary();
        statusLabel.setText(scopeStatus());
    }

    /** Opens the target of the selected row: double-click, Enter or the Open button. */
    private void requestOpen() {
        if (openTask != null && openTask.isRunning()) {
            return;
        }
        Entry selected = table.getSelectionModel().getSelectedItem();
        if (selected == null) {
            statusLabel.setText("Select a reference row to open its target.");
            return;
        }
        OpenTarget target = openTargets.apply(selected);
        if (target == null || !target.canOpen()) {
            statusLabel.setText("Cannot open " + selected.target() + ": "
                    + (target == null || target.reason() == null
                            ? "this target cannot be opened." : target.reason()));
            return;
        }
        if (openActions == null) {
            statusLabel.setText("Opening a target is not available here.");
            return;
        }
        if (target.kind() == OpenKind.ON_SERVER) {
            openOnServer(selected, target);
            return;
        }
        ReferenceOpenActions.Result result = openActions.open(selected, target);
        if (result.kind() == ReferenceOpenActions.Kind.OPENED) {
            close();
        } else if (result.message() != null) {
            statusLabel.setText(result.message());
        }
    }

    /** Reads a server target off the JavaFX thread, then shows it or explains the failure. */
    private void openOnServer(Entry entry, OpenTarget target) {
        String rowKey = target.targetType() + "/" + target.targetId();
        FhirServerConfiguration targetServer = serverFor(target);
        if (targetServer == null || serverService == null) {
            statusLabel.setText("Cannot open " + rowKey
                    + ": no configured server matches this target.");
            return;
        }
        // Asked before the read starts: a cancelled prompt must not contact the server.
        if (!openActions.allowServerOpen(target, targetServer)) {
            return;
        }
        int index = entries.indexOf(entry);
        openButton.setDisable(true);
        checkServerButton.setDisable(true);
        statusLabel.setText("Opening " + rowKey + " from " + targetServer.name() + "...");
        openTask = BackgroundTasks.run("reference-open",
                () -> openActions.readServerTarget(targetServer, target), attempt -> {
                    openTask = null;
                    if (closed) {
                        return;
                    }
                    checkServerButton.setDisable(server == null || !hasServerCheckable());
                    updateOpenAction();
                    if (attempt.cancelled()) {
                        statusLabel.setText("Opening " + rowKey + " was cancelled.");
                        return;
                    }
                    if (!attempt.succeeded()) {
                        statusLabel.setText("Could not open " + rowKey + " from "
                                + targetServer.name() + ": " + attempt.failure());
                        return;
                    }
                    ReferenceOpenActions.ServerRead read = attempt.value();
                    if (read.notFound()) {
                        String detail = "Neither the loaded data nor the server has "
                                + rowKey + ".";
                        if (index >= 0 && index < entries.size()) {
                            entries.set(index, entries.get(index)
                                    .withStatus(Status.MISSING, detail));
                            refreshTable();
                            updateSummary();
                        }
                        statusLabel.setText("Cannot open " + rowKey
                                + ": the server does not have it. The row is now marked missing.");
                        return;
                    }
                    if (read.failure() != null || read.resource() == null) {
                        String reason = read.failure() != null ? read.failure()
                                : "the server returned no resource.";
                        statusLabel.setText("Could not open " + rowKey + " from "
                                + targetServer.name() + ": " + reason);
                        return;
                    }
                    ReferenceOpenActions.Result result = openActions.showServerTarget(
                            target, targetServer, read.resource());
                    if (result.kind() == ReferenceOpenActions.Kind.OPENED) {
                        close();
                    }
                });
    }

    /**
     * Finds the server a server target belongs to. An external target names its matching
     * configured server; any other server target belongs to the open resource's server.
     */
    private FhirServerConfiguration serverFor(OpenTarget target) {
        if (target.serverBaseUrl() == null) {
            return server;
        }
        for (FhirServerConfiguration candidate : servers) {
            if (sameBase(candidate.baseUrl(), target.serverBaseUrl())) {
                return candidate;
            }
        }
        if (server != null && sameBase(server.baseUrl(), target.serverBaseUrl())) {
            return server;
        }
        return null;
    }

    private static boolean sameBase(String first, String second) {
        return baseKey(first).equals(baseKey(second));
    }

    private static String baseKey(String value) {
        if (value == null) {
            return "";
        }
        String result = value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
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
        if (server != null && hasServerCheckable()) {
            return "Checking references on " + server.name() + "...";
        }
        return scopeStatus();
    }

    /** The status for the active scope without starting a server check. */
    private String scopeStatus() {
        long missing = entries.stream().filter(entry -> entry.status() == Status.MISSING).count();
        long external = entries.stream().filter(entry -> entry.status() == Status.EXTERNAL).count();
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

    CheckBox scopeToggle() {
        return scopeToggle;
    }

    Label fromLabel() {
        return fromLabel;
    }

    Button checkServerButton() {
        return checkServerButton;
    }

    TableColumn<Entry, String> openColumn() {
        return openColumn;
    }

    Button openButton() {
        return openButton;
    }

    TableView<Inbound> inboundTable() {
        return inboundTable;
    }

    Label inboundNote() {
        return inboundNote;
    }
}
