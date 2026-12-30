package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import org.hl7.fhir.instance.model.api.IBaseResource;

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
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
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

    /**
     * Searches the server for resources that refer to the open resource. Runs off the FX
     * thread. Each call continues where the last one stopped, so a capped search can run
     * its remaining searches later; {@link #reset()} starts again from the beginning.
     */
    @FunctionalInterface
    interface InboundSearch {
        InboundResult search();

        /** Forgets the progress of an earlier search. Does nothing by default. */
        default void reset() {
        }
    }

    /**
     * The rows a server inbound search found, the one-line outcome to show, and how many
     * planned searches are left to run.
     */
    record InboundResult(List<Inbound> rows, String message, int remaining) {

        InboundResult(List<Inbound> rows, String message) {
            this(rows, message, 0);
        }

        /** True when more planned searches are left to run. */
        boolean hasMore() {
            return remaining > 0;
        }
    }

    /** One entry of the server picker; a null server means automatic URL matching. */
    record ServerChoice(String label, FhirServerConfiguration server) {

        @Override
        public String toString() {
            return label;
        }
    }

    private final FhirServerService serverService;
    private final FhirServerConfiguration server;
    /** The configured servers, so an external reference can open on its own server. */
    private final List<FhirServerConfiguration> servers = new ArrayList<>();
    private final Consumer<String> resourceLocate;
    private final Function<Entry, OpenTarget> resourceOpenTargets;
    private final ReferenceOpenActions resourceOpenActions;
    private final BundleScope bundleScope;
    /** Runs the server search for inbound references, or {@code null} when it is not offered. */
    private final InboundSearch inboundSearch;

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
    private final Button findInboundButton = new Button("Find on server");
    private final Button moreInboundButton = new Button("Run more searches");
    private final Label serverLabel = new Label("Server:");
    private final ComboBox<ServerChoice> serverChoice = new ComboBox<>();
    /**
     * Servers that rows were checked on or found on, by element path, so opening a row
     * that now sits on a server reads from that same server.
     */
    private final Map<String, FhirServerConfiguration> checkedOn = new HashMap<>();
    /**
     * The configured server an external row matched by its URL, by element path, so the
     * row is checked on that server again after its status changes.
     */
    private final Map<String, FhirServerConfiguration> matchedServers = new HashMap<>();

    private BackgroundTasks.Running checkTask;
    private BackgroundTasks.Running openTask;
    private BackgroundTasks.Running inboundTask;
    private boolean closed;

    ReferenceIntegrityDialog(FhirServerService serverService, FhirServerConfiguration server,
            ReferenceIntegrityChecker.Report report, Consumer<String> locate,
            Function<Entry, OpenTarget> openTargets, ReferenceOpenActions openActions,
            List<Inbound> inbound, BundleScope bundleScope,
            List<FhirServerConfiguration> configuredServers, InboundSearch inboundSearch) {
        this.serverService = serverService;
        this.server = server;
        this.inboundSearch = inboundSearch;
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
        serverChoice.getItems().add(new ServerChoice("Automatic (match the target URL)", null));
        for (FhirServerConfiguration candidate : servers) {
            serverChoice.getItems().add(new ServerChoice(
                    candidate.name() + " (" + candidate.baseUrl() + ")", candidate));
        }
        serverChoice.getSelectionModel().selectFirst();
        serverChoice.valueProperty().addListener(
                (observable, previous, selected) -> serverChoiceChanged());
        if (servers.isEmpty()) {
            serverLabel.setVisible(false);
            serverLabel.setManaged(false);
            serverChoice.setVisible(false);
            serverChoice.setManaged(false);
        }
        HBox controls = new HBox(12, problemsOnly, checkServerButton, openButton,
                serverLabel, serverChoice);
        controls.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        if (server != null) {
            inboundNote.setText("References to this resource from the server were not checked.");
        } else {
            inboundNote.setText("");
            inboundNote.setVisible(false);
            inboundNote.setManaged(false);
        }
        findInboundButton.setOnAction(event -> findInboundOnServer(true));
        findInboundButton.setTooltip(new Tooltip(
                "Search the server for resources that refer to this resource."
                        + " The search runs only when you click this button."));
        moreInboundButton.setOnAction(event -> findInboundOnServer(false));
        moreInboundButton.setTooltip(new Tooltip(
                "Run the searches that the limit of " + ServerInboundSearch.MAX_SEARCHES_PER_RUN
                        + " searches per run left out."));
        hideMoreInboundButton();
        if (server == null || inboundSearch == null) {
            findInboundButton.setVisible(false);
            findInboundButton.setManaged(false);
        }

        Label toLabel = new Label("References to this resource");
        fromLabel.setStyle("-fx-font-weight: bold;");
        toLabel.setStyle("-fx-font-weight: bold;");
        HBox fromRow = new HBox(16, fromLabel, scopeToggle);
        fromRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        HBox toRow = new HBox(16, toLabel, findInboundButton);
        toRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        HBox inboundNoteRow = new HBox(8, inboundNote, moreInboundButton);
        inboundNoteRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox content = new VBox(8, summaryLabel, controls, fromRow, table, toRow,
                inboundNoteRow, inboundTable, statusLabel);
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
            if (hasServerCheckable()) {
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
            if (inboundTask != null) {
                inboundTask.cancel();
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
                openHint(cell.getValue(), effectiveTarget(cell.getValue()))));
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
        if (inbound.sourceEntry() == null) {
            openServerInbound(inbound);
            return;
        }
        ReferenceOpenActions.Result result = openActions.openInbound(inbound);
        if (result.kind() == ReferenceOpenActions.Kind.OPENED) {
            close();
        } else if (result.message() != null) {
            statusLabel.setText(result.message());
        }
    }

    /**
     * Runs the server search for references to the open resource, only when asked. A
     * fresh run starts from the beginning; a continued run picks up the searches left.
     */
    private void findInboundOnServer(boolean fresh) {
        if (inboundSearch == null || server == null) {
            return;
        }
        if (inboundTask != null && inboundTask.isRunning()) {
            return;
        }
        if (fresh) {
            inboundSearch.reset();
            // Rows found on the server by an earlier search no longer apply; rows from
            // the loaded data stay.
            inboundEntries.removeIf(row -> row.sourceEntry() == null);
            inboundTable.getItems().setAll(inboundEntries);
            if (inboundEntries.isEmpty()) {
                inboundTable.setPlaceholder(new Label(
                        "No other resource in the loaded data points to this resource."));
            }
        }
        findInboundButton.setDisable(true);
        moreInboundButton.setDisable(true);
        if (fresh) {
            hideMoreInboundButton();
        }
        inboundNote.setText(fresh
                ? "Searching " + server.name() + " for references to this resource..."
                : "Running the searches left for references to this resource...");
        inboundTask = BackgroundTasks.run("reference-inbound-search",
                () -> inboundSearch.search(), attempt -> {
                    if (closed) {
                        return;
                    }
                    findInboundButton.setDisable(false);
                    if (!attempt.succeeded()) {
                        hideMoreInboundButton();
                        inboundNote.setText("Could not search " + server.name()
                                + " for references: " + (attempt.cancelled()
                                        ? "the search was cancelled." : attempt.failure()));
                        return;
                    }
                    InboundResult result = attempt.value();
                    addInboundRows(result == null || result.rows() == null
                            ? List.of() : result.rows());
                    inboundNote.setText(result == null || result.message() == null
                            ? " " : result.message());
                    if (result != null && result.hasMore()) {
                        moreInboundButton.setText(result.remaining() == 1
                                ? "Run 1 more search"
                                : "Run " + result.remaining() + " more searches");
                        moreInboundButton.setVisible(true);
                        moreInboundButton.setManaged(true);
                        moreInboundButton.setDisable(false);
                    } else {
                        hideMoreInboundButton();
                    }
                    if (inboundEntries.isEmpty()) {
                        inboundTable.setPlaceholder(new Label(
                                "No references to this resource were found in the loaded data"
                                        + " or on the server."));
                    }
                });
    }

    /** Hides and disables the button that runs the searches left after the limit. */
    private void hideMoreInboundButton() {
        moreInboundButton.setVisible(false);
        moreInboundButton.setManaged(false);
        moreInboundButton.setDisable(true);
    }

    /** Sets the inbound buttons back after another task that disabled them has ended. */
    private void restoreInboundActions() {
        boolean running = inboundTask != null && inboundTask.isRunning();
        findInboundButton.setDisable(running);
        moreInboundButton.setDisable(running || !moreInboundButton.isVisible());
    }

    /** Adds server-found rows the loaded data does not already list. */
    private void addInboundRows(List<Inbound> rows) {
        boolean added = false;
        for (Inbound inbound : rows) {
            if (inbound == null) {
                continue;
            }
            boolean present = inboundEntries.stream().anyMatch(existing ->
                    String.valueOf(existing.sourceName()).equals(String.valueOf(inbound.sourceName()))
                            && String.valueOf(existing.path()).equals(String.valueOf(inbound.path())));
            if (!present) {
                inboundEntries.add(inbound);
                added = true;
            }
        }
        if (added) {
            inboundTable.getItems().setAll(inboundEntries);
        }
    }

    /** Opens a server-found inbound row: reads that resource from the open resource's server. */
    private void openServerInbound(Inbound inbound) {
        IBaseResource source = inbound.source();
        String type = source == null ? null : source.fhirType();
        String id = source == null || source.getIdElement() == null
                ? null : source.getIdElement().getIdPart();
        if (type == null || type.isBlank() || id == null || id.isBlank()) {
            statusLabel.setText("Cannot open " + inbound.sourceName()
                    + ": it has no resource type and id.");
            return;
        }
        if (server == null) {
            statusLabel.setText("Cannot open " + inbound.sourceName()
                    + ": no server is known for this row.");
            return;
        }
        String rowKey = type + "/" + id;
        OpenTarget target = new OpenTarget(OpenKind.ON_SERVER, null, null, type, id, null);
        openTask = openActions.openServerTarget(target, server, servers,
                new ReferenceOpenActions.ServerOpenListener() {
                    @Override
                    public void started(FhirServerConfiguration targetServer) {
                        openButton.setDisable(true);
                        checkServerButton.setDisable(true);
                        findInboundButton.setDisable(true);
                        moreInboundButton.setDisable(true);
                        statusLabel.setText("Opening " + rowKey + " from "
                                + targetServer.name() + "...");
                    }

                    @Override
                    public void stopped(String message) {
                        openTask = null;
                        if (closed) {
                            return;
                        }
                        updateCheckAction();
                        updateOpenAction();
                        restoreInboundActions();
                        if (message != null) {
                            statusLabel.setText(message);
                        }
                    }

                    @Override
                    public void notFound(String missingKey) {
                        openTask = null;
                        if (closed) {
                            return;
                        }
                        statusLabel.setText("Cannot open " + missingKey
                                + ": the server does not have it.");
                        restoreInboundActions();
                    }

                    @Override
                    public void openedOnServer(ReferenceOpenActions.Result result) {
                        openTask = null;
                        if (!closed) {
                            close();
                        }
                    }
                });
    }

    private void refreshTable() {
        boolean onlyProblems = problemsOnly.isSelected();
        List<Entry> shown = entries.stream()
                .filter(entry -> !onlyProblems || entry.isProblem())
                .toList();
        Entry selected = table.getSelectionModel().getSelectedItem();
        table.getItems().setAll(shown);
        if (selected != null) {
            // Replacing the items clears the selection; keep the user's row selected when
            // it is still shown, for example after a check changes its status.
            shown.stream()
                    .filter(entry -> entry.path().equals(selected.path()))
                    .findFirst()
                    .ifPresent(table.getSelectionModel()::select);
        }
        updateCheckAction();
        updateOpenAction();
    }

    /** Keeps “Check on server” off when there is no server or nothing to check on it. */
    private void updateCheckAction() {
        checkServerButton.setDisable(serverService == null || !hasServerCheckable());
    }

    /** Enables Open only for a row that can open, and keeps it off while a read runs. */
    private void updateOpenAction() {
        Entry selected = table.getSelectionModel().getSelectedItem();
        OpenTarget target = selected == null ? null : effectiveTarget(selected);
        boolean running = openTask != null && openTask.isRunning();
        openButton.setDisable(running || target == null || !target.canOpen());
        scopeToggle.setDisable(running);
        serverChoice.setDisable(running);
    }

    /** The server picked in the drop-down, or null when automatic matching is chosen. */
    private FhirServerConfiguration pickedServer() {
        ServerChoice choice = serverChoice.getSelectionModel().getSelectedItem();
        return choice == null ? null : choice.server();
    }

    /** The server that “Check on server” reads from. */
    private FhirServerConfiguration checkServer() {
        FhirServerConfiguration picked = pickedServer();
        return picked != null ? picked : server;
    }

    private void serverChoiceChanged() {
        // Only the hints, the check button and the summary change with the server; the
        // rows stay as they are, so the selected row is kept.
        table.refresh();
        updateCheckAction();
        updateOpenAction();
        updateSummary();
    }

    /**
     * The target a row opens. A row with a target in the loaded data or a matching
     * configured server keeps it. An external row that matches no configured server uses
     * the server picked in the drop-down, when one is picked.
     */
    private OpenTarget effectiveTarget(Entry entry) {
        if (entry == null) {
            return null;
        }
        OpenTarget target = openTargets.apply(entry);
        if (target != null && target.canOpen()) {
            return target;
        }
        FhirServerConfiguration picked = pickedServer();
        if (picked != null && entry.status() == Status.EXTERNAL) {
            OpenTarget chosen = targetOnServer(entry, picked);
            if (chosen != null && chosen.canOpen()) {
                return chosen;
            }
        }
        return target;
    }

    private OpenTarget targetOnServer(Entry entry, FhirServerConfiguration chosen) {
        if (entry == null || chosen == null || openActions == null) {
            return null;
        }
        return openActions.targetOnServer(entry, chosen);
    }

    /** The server an opened row falls back to when the target names none of its own. */
    private FhirServerConfiguration openFallback(Entry entry) {
        if (entry != null) {
            FhirServerConfiguration checked = checkedOn.get(entry.path());
            if (checked != null) {
                return checked;
            }
        }
        FhirServerConfiguration picked = pickedServer();
        return picked != null ? picked : server;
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
        OpenTarget target = effectiveTarget(selected);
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
        final List<Entry> targetEntries = entries;
        int index = targetEntries.indexOf(entry);
        openTask = openActions.openServerTarget(target, openFallback(entry), servers,
                new ReferenceOpenActions.ServerOpenListener() {
                    @Override
                    public void started(FhirServerConfiguration targetServer) {
                        openButton.setDisable(true);
                        checkServerButton.setDisable(true);
                        statusLabel.setText("Opening " + rowKey + " from "
                                + targetServer.name() + "...");
                    }

                    @Override
                    public void stopped(String message) {
                        openTask = null;
                        if (closed) {
                            return;
                        }
                        updateCheckAction();
                        updateOpenAction();
                        if (message != null) {
                            statusLabel.setText(message);
                        }
                    }

                    @Override
                    public void notFound(String missingKey) {
                        openTask = null;
                        if (closed) {
                            return;
                        }
                        String detail = "Neither the loaded data nor the server has "
                                + missingKey + ".";
                        if (index >= 0 && index < targetEntries.size()) {
                            targetEntries.set(index, targetEntries.get(index)
                                    .withStatus(Status.MISSING, detail));
                            if (entries == targetEntries) {
                                refreshTable();
                                updateSummary();
                            }
                        }
                        statusLabel.setText("Cannot open " + missingKey
                                + ": the server does not have it. The row is now marked missing.");
                    }

                    @Override
                    public void openedOnServer(ReferenceOpenActions.Result result) {
                        openTask = null;
                        if (!closed) {
                            close();
                        }
                    }
                });
    }

    private boolean hasServerCheckable() {
        return entries.stream().anyMatch(entry -> checkServerFor(entry) != null);
    }

    /**
     * The server a row is checked on, or {@code null} when the row cannot be checked.
     * An external row that matches a configured server is checked on that server, even
     * when the dialog's check server is another one. An external row that matches none
     * uses the picked server. A missing or unchecked row uses the check server: the
     * picked server, or the server the open resource came from.
     */
    private FhirServerConfiguration checkServerFor(Entry entry) {
        if (entry == null) {
            return null;
        }
        if (entry.status() == Status.EXTERNAL) {
            OpenTarget own = openTargets == null ? null : openTargets.apply(entry);
            if (own != null && own.kind() == OpenKind.ON_SERVER && own.canOpen()) {
                FhirServerConfiguration matched =
                        ReferenceOpenActions.serverFor(own, null, servers);
                if (matched != null) {
                    matchedServers.put(entry.path(), matched);
                    return matched;
                }
            }
            FhirServerConfiguration picked = pickedServer();
            if (picked != null) {
                OpenTarget chosen = targetOnServer(entry, picked);
                if (chosen != null && chosen.kind() == OpenKind.ON_SERVER) {
                    return picked;
                }
            }
            return null;
        }
        if (!entry.canCheckOnServer()) {
            return null;
        }
        FhirServerConfiguration matched = matchedServers.get(entry.path());
        return matched != null ? matched : checkServer();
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
                    OpenTarget target = effectiveTarget(entry);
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
        List<String> names = new ArrayList<>();
        for (Entry entry : entries) {
            FhirServerConfiguration check = checkServerFor(entry);
            if (check != null && !names.contains(check.name())) {
                names.add(check.name());
            }
        }
        if (names.isEmpty()) {
            return scopeStatus();
        }
        return "Checking references on " + String.join(", ", names) + "...";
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

    /** One row ready for a server check, with the server that row is checked on. */
    private record RowCheck(int index, Entry entry, FhirServerConfiguration server) {
    }

    /** Checks the unresolved references, each on the server that row belongs to. */
    private void checkOnServer() {
        if (serverService == null) {
            return;
        }
        // The scope can be switched while the check runs, so keep the list this check
        // belongs to instead of reading the active scope when the results come back.
        final List<Entry> targetEntries = entries;
        List<RowCheck> checks = new ArrayList<>();
        List<String> serverNames = new ArrayList<>();
        for (int index = 0; index < targetEntries.size(); index++) {
            Entry entry = targetEntries.get(index);
            FhirServerConfiguration rowServer = checkServerFor(entry);
            if (rowServer == null) {
                continue;
            }
            checks.add(new RowCheck(index, entry, rowServer));
            if (!serverNames.contains(rowServer.name())) {
                serverNames.add(rowServer.name());
            }
        }
        if (checks.isEmpty()) {
            FhirServerConfiguration targetServer = checkServer();
            statusLabel.setText(targetServer == null ? "There is nothing to check."
                    : "There is nothing to check on " + targetServer.name() + ".");
            checkServerButton.setDisable(true);
            return;
        }
        checkServerButton.setDisable(true);
        statusLabel.setText("Checking " + checks.size()
                + (checks.size() == 1 ? " reference" : " references") + " on "
                + String.join(", ", serverNames) + "...");
        checkTask = BackgroundTasks.run("reference-integrity-check", () -> {
            List<ServerOutcome> outcomes = new ArrayList<>();
            for (RowCheck check : checks) {
                outcomes.add(checkOne(check.index(), check.entry(), check.server()));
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
            List<String> usedNames = new ArrayList<>();
            for (ServerOutcome outcome : attempt.value()) {
                if (outcome.server() != null && !usedNames.contains(outcome.server().name())) {
                    usedNames.add(outcome.server().name());
                }
                if (outcome.index() >= 0 && outcome.index() < targetEntries.size()) {
                    Entry current = targetEntries.get(outcome.index());
                    // An external row has no type or id until its URL is read, so keep the
                    // ones the check used: the row can then open from that server.
                    Entry updated = new Entry(current.path(), current.target(),
                            outcome.status(), outcome.detail(),
                            outcome.type() != null ? outcome.type() : current.targetType(),
                            outcome.id() != null ? outcome.id() : current.targetId());
                    targetEntries.set(outcome.index(), updated);
                    checkedOn.put(updated.path(), outcome.server());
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
                    + " on " + String.join(", ", usedNames) + ": " + found + " found, "
                    + missing + " missing");
            if (unchecked > 0) {
                status.append(", ").append(unchecked).append(" could not be checked");
            }
            status.append('.');
            statusLabel.setText(status.toString());
        });
    }

    private ServerOutcome checkOne(int index, Entry entry,
            FhirServerConfiguration targetServer) {
        String type = entry.targetType();
        String id = entry.targetId();
        if (type == null || type.isBlank() || id == null || id.isBlank()) {
            OpenTarget parsed = targetOnServer(entry, targetServer);
            if (parsed == null || parsed.kind() != OpenKind.ON_SERVER) {
                return new ServerOutcome(index, Status.UNCHECKED,
                        "The reference does not name a resource that can be checked on the server.",
                        null, null, targetServer);
            }
            type = parsed.targetType();
            id = parsed.targetId();
        }
        try {
            serverService.read(targetServer, type, id);
            return new ServerOutcome(index, Status.FOUND_ON_SERVER,
                    "The server has " + type + "/" + id + ".", type, id, targetServer);
        } catch (ServerOperationException failure) {
            if (failure.kind() == ServerOperationException.Kind.NOT_FOUND) {
                return new ServerOutcome(index, Status.MISSING,
                        "Neither the loaded data nor the server has "
                                + type + "/" + id + ".", type, id, targetServer);
            }
            return new ServerOutcome(index, Status.UNCHECKED,
                    "Could not check on the server: " + ServerErrors.describe(failure),
                    type, id, targetServer);
        } catch (RuntimeException failure) {
            return new ServerOutcome(index, Status.UNCHECKED,
                    "Could not check on the server: " + ServerErrors.describe(failure),
                    type, id, targetServer);
        }
    }

    private record ServerOutcome(int index, Status status, String detail, String type, String id,
            FhirServerConfiguration server) {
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

    ComboBox<ServerChoice> serverChoice() {
        return serverChoice;
    }

    TableView<Inbound> inboundTable() {
        return inboundTable;
    }

    Label inboundNote() {
        return inboundNote;
    }

    Button findInboundButton() {
        return findInboundButton;
    }

    Button moreInboundButton() {
        return moreInboundButton;
    }
}
