package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ResourceFormat;
import com.spiraleyes.fhirviewer.server.FhirServerManager;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.SearchCriterion;
import com.spiraleyes.fhirviewer.server.SearchPageLinks;
import com.spiraleyes.fhirviewer.server.SearchRequest;
import com.spiraleyes.fhirviewer.server.SearchResultPage;
import com.spiraleyes.fhirviewer.server.ServerCapabilities;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.ValidationBatchService;

/**
 * The FHIR server search dialog, following the plan's workflow: select a server, load
 * its capabilities, pick a resource type, enter a search parameter, search, pick a
 * result, and hand the resource to the existing viewer.
 *
 * <p>Everything that touches the network runs on a background thread; the dialog reports
 * progress and results on the JavaFX thread. One search parameter is supported for now
 * (name/value), which keeps the UI simple while staying generic for every resource type
 * the server's CapabilityStatement advertises.</p>
 *
 * <p>The dialog returns a {@link Picked}, so the caller can display the resource in the
 * existing Pretty/JSON/tree views without a second rendering path and still knows which
 * server produced it.</p>
 */
public class ServerSearchDialog extends Dialog<ServerSearchDialog.Picked> {

    /**
     * What "Open in viewer" produced: the resource and where it came from.
     *
     * <p>The origin is what lets a later Save to FHIR Server update the resource instead of
     * creating a copy of it. A {@code null} origin means the result carried no id, so it
     * cannot be written back at all - see {@link #pickedFor}.</p>
     */
    public record Picked(LoadedResource resource, ServerOrigin origin) {
        public Picked {
            Objects.requireNonNull(resource, "resource");
        }
    }

    /** One background attempt, bridged from the shared helper's own attempt type. */
    private record Attempt<T>(T value, String failure) {

        boolean succeeded() {
            return failure == null;
        }

        /** Adapts this dialog's attempt to the one {@link BackgroundTasks} speaks. */
        BackgroundTasks.Attempt<T> toShared() {
            return succeeded() ? BackgroundTasks.Attempt.succeeded(value)
                    : BackgroundTasks.Attempt.failed(failure);
        }

        /** Rebuilds this dialog's attempt from the shared one, keeping the message. */
        static <T> Attempt<T> from(BackgroundTasks.Attempt<T> shared) {
            return new Attempt<>(shared.succeeded() ? shared.value() : null,
                    shared.succeeded() ? null
                            : shared.cancelled() ? "The search was cancelled." : shared.failure());
        }
    }

    private static final int PAGE_SIZE = 20;

    private final FhirServerService serverService;
    private final FhirServerManager serverManager;
    private final com.spiraleyes.fhirviewer.service.FhirService fhirService;

    private final ComboBox<com.spiraleyes.fhirviewer.server.FhirServerConfiguration> serverBox = new ComboBox<>();
    private final ComboBox<String> typeBox = new ComboBox<>();
    private final SearchCriteriaEditor criteriaEditor = new SearchCriteriaEditor();

    /** What was searched for last, so this screen comes back as it was left. */
    private final SearchMemory memory;
    /**
     * What each server advertises, shared across dialogs.
     *
     * <p>Outlives this dialog on purpose: a fresh screen has an empty type box every time,
     * so a check inside the dialog could never tell a first read from a repeat one. The
     * session-scoped instance handed to the constructor without one is private to this
     * dialog, which is fine for a single screen and useless for two.</p>
     */
    private final ServerCapabilitiesCache capabilitiesCache;
    private final Button connectButton = new Button("Load capabilities");
    private final Button searchButton = new Button("Search");
    private final Button nextButton = new Button("Next page");
    // The plan asks for pagination, and a Bundle advertises five relations. Only "next"
    // existed; the other three are the same call with a different server-minted URL, so
    // they are buttons rather than new code.
    private final Button firstButton = new Button("First");
    private final Button previousButton = new Button("Previous");
    private final Button lastButton = new Button("Last");
    private final ListView<IBaseResource> results = new ListView<>();
    private final Label statusLabel = new Label(" ");
    private final Label pageInfo = new Label(" ");
    private Button openButton;

    private SearchRequest lastRequest;
    private String lastPageToken;
    /** The links of the Bundle currently shown, which decide which page buttons are live. */
    private SearchPageLinks lastLinks = SearchPageLinks.none();
    /**
     * The server that produced the results and paging links currently shown.
     *
     * <p>Kept separately from the server selector: switching servers clears the results, and
     * opening or paging must never attach them to a different server than the one that sent
     * them.</p>
     */
    private com.spiraleyes.fhirviewer.server.FhirServerConfiguration resultsServer;
    /** True when the user closed the dialog with "Validate all results". */
    private boolean validateAllRequested;

    /** The call in flight, and whether the dialog has already closed. */
    private BackgroundTasks.Running running;
    private boolean closed;
    /** Increases for every new request, so a late answer cannot touch the dialog. */
    private long operationId;

    public ServerSearchDialog(
            FhirServerService serverService,
            FhirServerManager serverManager,
            com.spiraleyes.fhirviewer.service.FhirService fhirService,
            ThemeManager themeManager,
            SearchMemory memory) {
        this(serverService, serverManager, fhirService, themeManager, memory,
                new ServerCapabilitiesCache(), false);
    }

    /**
     * Creates the dialog with a cache of what servers advertise.
     *
     * <p>The cache is shared by {@code MainWindow} so that reopening this screen does not
     * re-read a CapabilityStatement it has already read.</p>
     */
    public ServerSearchDialog(
            FhirServerService serverService,
            FhirServerManager serverManager,
            com.spiraleyes.fhirviewer.service.FhirService fhirService,
            ThemeManager themeManager,
            SearchMemory memory,
            ServerCapabilitiesCache capabilitiesCache) {
        this(serverService, serverManager, fhirService, themeManager, memory,
                capabilitiesCache, false);
    }

    /**
     * Creates the dialog, optionally offering a "Validate all results" button
     * that hands the current result page to batch validation.
     */
    public ServerSearchDialog(
            FhirServerService serverService,
            FhirServerManager serverManager,
            com.spiraleyes.fhirviewer.service.FhirService fhirService,
            ThemeManager themeManager,
            SearchMemory memory,
            ServerCapabilitiesCache capabilitiesCache,
            boolean offerValidateAll) {
        this.memory = Objects.requireNonNull(memory, "memory");
        this.capabilitiesCache = Objects.requireNonNull(capabilitiesCache, "capabilitiesCache");
        this.serverService = serverService;
        this.serverManager = serverManager;
        this.fhirService = fhirService;

        setTitle("Search a FHIR server");
        setHeaderText("Find resources on a connected FHIR server");
        setResizable(true);

        serverBox.getItems().setAll(serverManager.servers());
        serverBox.getSelectionModel().selectFirst();
        renderServerNames();
        typeBox.setEditable(true);
        typeBox.setDisable(true);
        typeBox.setPromptText("Load capabilities first");

        connectButton.getStyleClass().add("button-ghost");
        connectButton.setTooltip(new Tooltip("Read the server's CapabilityStatement to list its resource types."));
        connectButton.setOnAction(event -> loadCapabilities(true, null));

        searchButton.getStyleClass().add("button-primary");
        searchButton.setDisable(true);
        searchButton.setOnAction(event -> search(null));

        nextButton.getStyleClass().add("button-ghost");
        nextButton.setDisable(true);
        nextButton.setTooltip(new Tooltip("Fetch the page after this one."));
        nextButton.setOnAction(event -> search(lastPageToken));

        firstButton.getStyleClass().add("button-ghost");
        firstButton.setDisable(true);
        firstButton.setTooltip(new Tooltip("Go back to the first page of this search."));
        firstButton.setOnAction(event -> search(lastLinks.first()));

        previousButton.getStyleClass().add("button-ghost");
        previousButton.setDisable(true);
        previousButton.setTooltip(new Tooltip("Fetch the page before this one."));
        previousButton.setOnAction(event -> search(lastLinks.previous()));

        lastButton.getStyleClass().add("button-ghost");
        lastButton.setDisable(true);
        lastButton.setTooltip(new Tooltip("Go to the last page of this search."));
        lastButton.setOnAction(event -> search(lastLinks.last()));

        results.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(IBaseResource item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                String id = item.getIdElement() == null || !item.getIdElement().hasIdPart()
                        ? null
                        : item.getIdElement().getIdPart();
                String label = item.fhirType() + (id == null ? "" : "/" + id);
                String summary = fhirService.summaryText(item);
                setText(summary.isBlank() ? label : label + " — " + summary);
            }
        });
        results.setPrefHeight(260);
        results.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> {
            if (openButton != null) {
                openButton.setDisable(selected == null);
            }
        });
        results.setOnMouseClicked(event -> {
            if (event.getClickCount() == 2 && openButton != null && !openButton.isDisabled()) {
                openButton.fire();
            }
        });
        VBox.setVgrow(results, Priority.ALWAYS);

        statusLabel.getStyleClass().add("app-subtitle");
        statusLabel.setWrapText(true);
        pageInfo.getStyleClass().add("app-subtitle");

        ButtonType openType = new ButtonType("Open in viewer", ButtonBar.ButtonData.OK_DONE);
        ButtonType validateAllType = offerValidateAll
                ? new ButtonType("Validate all results", ButtonBar.ButtonData.OTHER) : null;
        VBox content = new VBox(10, criteriaGrid(), statusLabel, pageInfo, results);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().addAll(openType, ButtonType.CANCEL);
        if (validateAllType != null) {
            getDialogPane().getButtonTypes().add(1, validateAllType);
        }
        // Wide enough for the criteria editor's buttons. "Parameters" / "Search string" and
        // "Add parameter" / "Remove last" were clipped at the old width, which is a worse
        // failure than a wide dialog: a button reading "Add param" is a guess.
        getDialogPane().setPrefWidth(840);
        getDialogPane().setMinWidth(760);
        getDialogPane().setPrefHeight(640);
        getDialogPane().getStylesheets().addAll(themeManager.stylesheets());
        openButton = (Button) getDialogPane().lookupButton(openType);
        if (openButton != null) {
            openButton.getStyleClass().add("button-primary");
            openButton.setDisable(true);
            openButton.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
                if (selectedResource() == null) {
                    event.consume();
                }
            });
        }
        Button cancel = (Button) getDialogPane().lookupButton(ButtonType.CANCEL);
        if (cancel != null) {
            cancel.getStyleClass().add("button-ghost");
        }

        serverBox.valueProperty().addListener((observable, previous, current) -> {
            if (previous != current) {
                cancelRunning();
                setBusy(false, null);
                clearResultsForServerChange();
            }
        });

        setResultConverter(button -> {
            if (validateAllType != null && validateAllType.equals(button)) {
                validateAllRequested = true;
                return null;
            }
            // openType, not ButtonType.OK: those are different objects, and the pane was
            // never given the predefined OK type. Comparing against OK made this answer
            // null for every press of "Open in viewer", so a picked resource was
            // discarded and the window never received anything to show.
            IBaseResource resource = openType.equals(button) ? selectedResource() : null;
            com.spiraleyes.fhirviewer.server.FhirServerConfiguration sourceServer =
                    resultsServer != null ? resultsServer : serverBox.getValue();
            return resource == null ? null : pickedFor(resource, sourceServer);
        });

        setOnHidden(event -> {
            closed = true;
            cancelRunning();
        });

        restoreLastSearch();
    }

    /**
     * Puts the last search back into the form, so coming back to this screen after opening
     * a result shows what was searched for rather than an empty one.
     *
     * <p>Only the form is restored. The results are not re-fetched: doing that would spend a
     * network request and could pull a page the user did not ask for again. Pressing Search
     * runs it again.</p>
     *
     * <p>A remembered server that is no longer configured is skipped rather than forced —
     * a renamed or deleted server should leave the rest of the form usable.</p>
     */
    /** Drops results and paging state that belonged to the server just left behind. */
    private void clearResultsForServerChange() {
        results.getItems().clear();
        results.getSelectionModel().clearSelection();
        lastRequest = null;
        lastPageToken = null;
        lastLinks = SearchPageLinks.none();
        resultsServer = null;
        pageInfo.setText(" ");
        statusLabel.getStyleClass().remove("status-error");
        statusLabel.setText(" ");
        updatePageButtons(false);
        if (openButton != null) {
            openButton.setDisable(true);
        }
    }

    private void restoreLastSearch() {
        SearchMemory.Search last = memory.last();
        if (last == null) {
            return;
        }
        if (last.serverName() != null) {
            for (com.spiraleyes.fhirviewer.server.FhirServerConfiguration server
                    : serverBox.getItems()) {
                if (server.name().equals(last.serverName())) {
                    serverBox.getSelectionModel().select(server);
                    break;
                }
            }
        }
        if (last.resourceType() != null && !last.resourceType().isBlank()) {
            // Verified: this works on a non-editable box too, so do not read it as the
            // reason a type went missing. What actually threw the restored value away was
            // selectFirst() in loadCapabilities() - see simulateCapabilitiesArriving.
            typeBox.setValue(last.resourceType());
        }
        // Not "return" when there are no criteria. Browsing a whole resource type is a
        // search with no parameters, and returning here skipped the re-read below - so
        // exactly the most ordinary search came back with no capabilities and no results,
        // which is what "the search UI clears" was.
        List<SearchCriterion> criteria = last.criteria();
        if (!criteria.isEmpty()) {
            if (criteria.stream().allMatch(SearchCriterion::isRaw)) {
                criteriaEditor.setRaw(criteria.get(0).value());
            } else {
                criteriaEditor.setParameters(criteria);
            }
        }
        // Re-run it, rather than leaving the screen looking empty. This was originally a
        // deliberate no: re-fetching spends a network request for a page the user did not
        // ask for. But the server box is repopulated by the constructor's selectFirst()
        // regardless, so a form-only restore looks broken - the one field that survives is
        // the one that did not come from memory, and everything the user typed reads as
        // cleared. Refetching is also what makes the capabilities list come back, since
        // that is only populated by reading the server.
        rerunRememberedSearch();
    }

    /**
     * Loads the chosen server's capabilities and runs the remembered search again.
     *
     * <p>Both are network calls, so both report rather than fail silently, and neither runs
     * when the dialog is opened with nothing to restore. The form has already been put back
     * before this is called, so a server that has gone away costs the results but leaves the
     * search the user had ready to edit and press again.</p>
     */
    private void rerunRememberedSearch() {
        if (serverBox.getValue() == null || typeBox.getValue() == null) {
            return;
        }
        statusLabel.getStyleClass().remove("status-error");
        statusLabel.setText("Restoring your last search on " + serverBox.getValue().name() + " ...");
        // Only read the CapabilityStatement when the type list is empty. Reopening the
        // screen is not a request to re-read it: the advertised types have not changed,
        // and every reopen was spending a round trip to fetch a list already in hand.
        // Load capabilities still re-reads on demand, so a server that has gained a
        // resource type can still be picked up.
        if (typeBox.getItems().isEmpty()) {
            loadCapabilities(false, () -> {
                // Runs after the types land, so the type is not replaced by the first in
                // the list - see simulateCapabilitiesArriving.
                search(null);
            });
        } else {
            search(null);
        }
    }

    private GridPane criteriaGrid() {
        HBox actions = new HBox(8, connectButton, searchButton,
                firstButton, previousButton, nextButton, lastButton);
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        int row = 0;
        addRow(grid, row++, "Server", serverBox);
        addRow(grid, row++, "Resource type", typeBox);
        // Replaces the single name/value pair. The editor holds both the parameter rows and
        // the raw search-string mode, so the two screens cannot drift into disagreeing
        // about what a valid search is.
        Region editor = criteriaEditor.build();
        grid.add(editor, 0, row++);
        GridPane.setColumnSpan(editor, 2);
        grid.add(actions, 1, row);
        return grid;
    }

    private void addRow(GridPane grid, int row, String label, javafx.scene.layout.Region control) {
        Label labelNode = new Label(label);
        labelNode.getStyleClass().add("pretty-row-label");
        grid.add(labelNode, 0, row);
        grid.add(control, 1, row);
        GridPane.setHgrow(control, Priority.ALWAYS);
        control.setMaxWidth(Double.MAX_VALUE);
    }

    private void renderServerNames() {
        serverBox.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(com.spiraleyes.fhirviewer.server.FhirServerConfiguration item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.name() + " — " + item.baseUrl());
            }
        });
        serverBox.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(com.spiraleyes.fhirviewer.server.FhirServerConfiguration item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.name());
            }
        });
    }

    /** The resource the user picked in the result list, or {@code null}. */
    public IBaseResource selectedResource() {
        return results.getSelectionModel().getSelectedItem();
    }

    /** True when the dialog was closed with "Validate all results". */
    boolean validateAllRequested() {
        return validateAllRequested;
    }

    /**
     * The result page shown when the user asked to validate all results, as batch
     * inputs labelled with the server they came from. Empty unless that button was used.
     */
    List<ValidationBatchService.Input> resultsForBatch() {
        if (!validateAllRequested || resultsServer == null) {
            return List.of();
        }
        List<ValidationBatchService.Input> inputs = new ArrayList<>();
        for (IBaseResource resource : results.getItems()) {
            Picked picked = pickedFor(resource, resultsServer);
            inputs.add(ValidationBatchService.Input.resource(resource,
                    picked.resource().getSourceName()));
        }
        return List.copyOf(inputs);
    }

    /**
     * Wraps the picked resource for the existing viewer, with the server that produced it.
     *
     * <p>A search result is an ordinary server resource, so the origin carries the type, id
     * and version a later write needs. A result without an id is shown without an origin on
     * purpose: an origin with no id means "create", and opening a search hit must never turn
     * a later Save into a new resource by accident.</p>
     */
    static Picked pickedFor(IBaseResource resource,
            com.spiraleyes.fhirviewer.server.FhirServerConfiguration server) {
        String id = resource.getIdElement() == null || !resource.getIdElement().hasIdPart()
                ? null
                : resource.getIdElement().getIdPart();
        String label = resource.fhirType() + (id == null ? "" : "/" + id);
        String source = server == null ? label : label + " (from " + server.name() + ")";
        LoadedResource loaded = new LoadedResource(resource, ResourceFormat.JSON, source, null);
        ServerOrigin origin = server == null || id == null
                ? null
                : ServerOrigin.of(server.pluginId(), server.baseUrl(), resource.fhirType(), id,
                        ServerResourceActions.versionOf(resource));
        return new Picked(loaded, origin);
    }

    /**
     * Reads the capabilities, then runs {@code afterwards} if it succeeded.
     *
     * <p>The callback exists so restoring the last search can wait for the type list before
     * searching. Doing it the other way round - searching, then loading types - would let
     * the type selectFirst() replace what was being searched for.</p>
     *
     * <p>When {@code refresh} is true the cache is skipped: the Load capabilities button
     * asks for a fresh read, so a server that has been upgraded can be seen.</p>
     */
    private void loadCapabilities(boolean refresh, Runnable afterwards) {
        com.spiraleyes.fhirviewer.server.FhirServerConfiguration server = serverBox.getValue();
        if (server == null) {
            return;
        }
        com.spiraleyes.fhirviewer.server.ServerCapabilities cached = refresh ? null
                : capabilitiesCache.get(server.baseUrl());
        if (cached != null) {
            // Known already: a capability statement describes the software, not the data,
            // so it does not change while the viewer is running. Apply it and go straight
            // to the search rather than spending a round trip to fetch what is in hand.
            applyCapabilities(cached);
            if (afterwards != null) {
                afterwards.run();
            }
            return;
        }
        setBusy(true, "Reading capabilities of " + server.baseUrl() + " ...");
        run(() -> new Attempt<>(serverService.capabilities(server), null), attempt -> {
            setBusy(false, null);
            if (serverBox.getValue() != server) {
                return;
            }
            if (!attempt.succeeded()) {
                reportFailure(attempt.failure());
                return;
            }
            capabilitiesCache.put(server.baseUrl(), attempt.value());
            applyCapabilities(attempt.value());
            if (afterwards != null) {
                afterwards.run();
            }
        });
    }

    /**
     * Fills the type box from what the server advertised.
     *
     * <p>Does not overwrite a type that is already chosen: the list arriving is the reason
     * the default would be wrong, not a reason to replace what the user asked for.</p>
     */
    private void applyCapabilities(ServerCapabilities capabilities) {
        simulateCapabilitiesArriving(capabilities.resourceTypes());
        statusLabel.getStyleClass().remove("status-error");
        statusLabel.setText("FHIR " + capabilities.fhirVersion() + ", "
                + capabilities.resourceTypes().size() + " resource types"
                + (capabilities.pagingSupported() ? ", paging supported." : "."));
    }

    /**
     * Runs a search. With a {@code null} page token this starts (or repeats) a search;
     * otherwise it fetches the page the token names.
     */
    private void search(String pageToken) {
        com.spiraleyes.fhirviewer.server.FhirServerConfiguration server = pageToken == null
                ? serverBox.getValue() : resultsServer;
        if (server == null) {
            if (pageToken != null) {
                reportFailure("Search for something first.");
            }
            return;
        }
        String resourceType = typeBox.getValue();
        if (resourceType == null || resourceType.isBlank()) {
            reportFailure("Choose a resource type first.");
            return;
        }
        if (pageToken == null) {
            List<SearchCriterion> criteria = criteria();
            if (criteria == null) {
                return;
            }
            lastRequest = new SearchRequest(resourceType, criteria, PAGE_SIZE);
            lastPageToken = null;
            // So reopening this screen after opening a result shows the same search again.
            memory.remember(new SearchMemory.Search(server.name(), resourceType, criteria,
                    PAGE_SIZE));
        }
        if (lastRequest == null) {
            reportFailure("Search for something first.");
            return;
        }
        String busy = pageToken == null
                ? "Searching " + resourceType + " on " + server.baseUrl() + " ..."
                : "Fetching another page ...";
        setBusy(true, busy);
        boolean fetchingPage = pageToken != null;
        com.spiraleyes.fhirviewer.server.FhirServerConfiguration requestServer = server;
        run(() -> fetchingPage
                ? new Attempt<>(serverService.pageAt(server, pageToken), null)
                : new Attempt<>(serverService.search(server, lastRequest), null), attempt -> {
            setBusy(false, null);
            if (serverBox.getValue() != requestServer) {
                // The selector moved while this request was in flight: the answer belongs to
                // the server the dialog no longer shows.
                return;
            }
            if (!attempt.succeeded()) {
                reportFailure(attempt.failure());
                return;
            }
            SearchResultPage page = attempt.value();
            resultsServer = requestServer;
            results.getItems().setAll(page.resources());
            results.getSelectionModel().clearSelection();
            // Every relation the server sent is kept. Each button follows the URL the
            // server minted rather than rebuilding one, which is the only way to page
            // correctly on a server that counts differently from this application.
            lastLinks = page.links();
            lastPageToken = page.nextPageToken();
            pageInfo.setText(describePage(page));
            updatePageButtons(false);
            statusLabel.getStyleClass().remove("status-error");
            statusLabel.setText(page.resources().isEmpty()
                    ? "No resources matched the search."
                    : page.toString() + ".");
        });
    }

    /**
     * The criteria the user described; empty when a parameter search is left blank.
     *
     * <p>Delegates to the shared editor so this screen and {@code OpenFromServerDialog}
     * cannot disagree about what a valid search is.</p>
     */
    private List<SearchCriterion> criteria() {
        try {
            return criteriaEditor.criteria();
        } catch (IllegalArgumentException e) {
            reportFailure(e.getMessage());
            return null;
        }
    }

    /**
     * Runs work on a background thread and delivers the attempt on the JavaFX thread.
     *
     * <p>Delegates to {@link BackgroundTasks}, which is the single implementation of this
     * pattern. It used to be re-declared here, in {@link OpenFromServerDialog} and in
     * {@code MainWindow}; keeping one copy is what makes the cancellation handle available
     * to every screen rather than only the new ones.</p>
     */
    private <T> void run(Callable<Attempt<T>> work, java.util.function.Consumer<Attempt<T>> done) {
        // One shared implementation; see BackgroundTasks for why this is not written out
        // per dialog any more. The local Attempt is bridged to the shared one in both
        // directions so this dialog's own call sites are unchanged by the refactor.
        long token = ++operationId;
        running = BackgroundTasks.runAttempt("fhir-server-search",
                () -> work.call().toShared(),
                shared -> {
                    if (closed || token != operationId) {
                        return;
                    }
                    running = null;
                    done.accept(Attempt.from(shared));
                });
    }

    /** Stops the call in flight so its late answer cannot change the dialog. */
    private void cancelRunning() {
        operationId++;
        if (running != null) {
            running.cancel();
            running = null;
        }
    }

    /**
     * Enables exactly the page buttons the server's own links justify.
     *
     * <p>A button is live only when the Bundle carried that relation. Showing "Previous" on
     * a first page would invite a click that either does nothing or, worse, restarts the
     * search and silently discards the criteria the user typed.</p>
     *
     * @param busy true while a request is in flight, which disables all of them
     */
    private void updatePageButtons(boolean busy) {
        firstButton.setDisable(busy || !lastLinks.hasFirst());
        previousButton.setDisable(busy || !lastLinks.hasPrevious());
        nextButton.setDisable(busy || !lastLinks.hasNext());
        lastButton.setDisable(busy || !lastLinks.hasLast());
    }

    /** The line describing the page on screen: what the server said, never a rebuilt URL. */
    private String describePage(SearchResultPage page) {
        StringBuilder text = new StringBuilder();
        if (page.total() != null) {
            text.append("Server reported ").append(page.total()).append(" matching resource(s). ");
        }
        text.append("This page: ").append(page.resources().size()).append('.');
        if (page.links().isEmpty()) {
            text.append(" The server sent no paging links.");
        }
        return text.toString();
    }

    private void setBusy(boolean busy, String message) {
        connectButton.setDisable(busy);
        searchButton.setDisable(busy || typeBox.getValue() == null);
        // The page buttons follow the server's links rather than the last token, so a
        // server that offers no next page leaves Next disabled and Previous live.
        updatePageButtons(busy);
        if (openButton != null) {
            openButton.setDisable(busy || selectedResource() == null);
        }
        if (message != null) {
            statusLabel.getStyleClass().remove("status-error");
            statusLabel.setText(message);
        }
    }

    private void reportFailure(String message) {
        statusLabel.getStyleClass().remove("status-error");
        statusLabel.getStyleClass().add("status-error");
        statusLabel.setText(message);
    }

    /** The Load capabilities button, for tests. */
    Button connectButton() {
        return connectButton;
    }

    /** The Search button, for tests. */
    Button searchButton() {
        return searchButton;
    }

    /** The parameters editor, for tests. */
    SearchCriteriaEditor criteriaEditor() {
        return criteriaEditor;
    }

    /** The status line, for tests. */
    String statusText() {
        return statusLabel.getText();
    }

    /** The results list, for tests. */
    ListView<IBaseResource> resultsForTest() {
        return results;
    }

    /** The Next page button, for tests. */
    Button nextButton() {
        return nextButton;
    }

    /** The server selector, for tests. */
    ComboBox<com.spiraleyes.fhirviewer.server.FhirServerConfiguration> serverBox() {
        return serverBox;
    }

    /** The chosen server's name, for tests. */
    String serverName() {
        return serverBox.getValue() == null ? null : serverBox.getValue().name();
    }

    /** The resource type currently in the form, for tests. */
    String typeBoxValue() {
        return typeBox.getValue();
    }

    /**
     * Seeds the type box as if it had been restored, for tests that need the restore path
     * to find a type already in place.
     */
    void setRememberedTypeForTest(String type) {
        typeBox.setValue(type);
    }

    /**
     * Runs the part of loadCapabilities that runs once the types are known, so a
     * test can check what happens to the form when they arrive.
     *
     * <p>Package-private and on purpose: the ordering here is the bug - the type list is
     * filled from the server shortly after the form is built, and anything the user did in
     * between has to survive it. Testing that requires driving the callback, and a test
     * that reaches for the ComboBox directly would not exercise the ordering at all.</p>
     */
    void simulateCapabilitiesArriving(List<String> resourceTypes) {
        typeBox.getItems().setAll(resourceTypes);
        if (typeBox.getItems().isEmpty()) {
            typeBox.setDisable(true);
            searchButton.setDisable(true);
            return;
        }
        boolean kept = memory.last() != null && memory.last().resourceType() != null
                && !memory.last().resourceType().isBlank()
                && typeBox.getValue() != null;
        if (!kept) {
            typeBox.getSelectionModel().selectFirst();
        }
        typeBox.setDisable(false);
        searchButton.setDisable(false);
    }
}
