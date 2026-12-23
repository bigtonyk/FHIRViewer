package com.spiraleyes.fhirviewer.ui;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import com.spiraleyes.fhirviewer.server.smart.SmartAuthorizationSession;
import com.spiraleyes.fhirviewer.server.smart.SmartScopeCatalog;
import com.spiraleyes.fhirviewer.server.smart.SmartTokenLifetime;

/**
 * What authorization produced: granted scopes, patient and encounter
 * context, user identity, and the token lifetime dashboard.
 *
 * <p>Replaces the Phase 01 Session placeholder. Rows hide when the server
 * published nothing for them — patient context may legitimately be absent
 * even when authorization succeeds. The raw access token is never shown:
 * the panel reports that a token exists and when it expires.</p>
 *
 * <p>The token lifetime dashboard shows a live countdown and a progress bar
 * for the current access token. A button asks the session to renew the token
 * with its refresh token now, so a short-lived token can be renewed before it
 * expires. The panel itself performs no network call: the dialog supplies the
 * renewal action, and the panel only reports whether the session has what a
 * renewal needs.</p>
 */
final class SmartSessionPane extends VBox {

    private final Label stateValue = valueLabel();
    private final Label requestedValue = valueLabel();
    private final Label scopesValue = valueLabel();
    private final Label missingValue = valueLabel();
    private final Label patientValue = valueLabel();
    private final Label encounterValue = valueLabel();
    private final Label subjectValue = valueLabel();

    private final Label countdownValue = valueLabel();
    private final Label expiryDetailValue = valueLabel();
    private final ProgressBar lifetimeBar = new ProgressBar(0);
    private final Button refreshButton = new Button("Refresh token");

    private final List<Label> displayLabels = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final GridPane grid;

    /** The session being counted down, or {@code null} when none is live. */
    private SmartAuthorizationSession current;

    /** True while a renewal requested with the button is in flight. */
    private boolean refreshing;

    /** Ticks the countdown every second while a live session with an expiry is shown. */
    private final Timeline ticker;

    /** Called when the user presses Refresh token. Never does network work on the FX thread. */
    private Runnable onRefresh = () -> {
    };

    private record Row(Label title, Label value) {
    }

    SmartSessionPane() {
        setPadding(new Insets(0));
        setSpacing(12);
        grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        ColumnConstraints labelColumn = new ColumnConstraints(120);
        labelColumn.setHgrow(Priority.NEVER);
        ColumnConstraints valueColumn = new ColumnConstraints();
        valueColumn.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(labelColumn, valueColumn);

        int row = 0;
        row = addRow(grid, row, "State", stateValue);
        row = addRow(grid, row, "Scopes requested", requestedValue);
        row = addRow(grid, row, "Granted scopes", scopesValue);
        row = addRow(grid, row, "Not granted", missingValue);
        row = addRow(grid, row, "Patient", patientValue);
        row = addRow(grid, row, "Encounter", encounterValue);
        row = addRow(grid, row, "User", subjectValue);

        // The dashboard sits under the identity rows. It stays visible with no session so
        // the workbench always says why there is nothing to count down or renew.
        Label dashboardTitle = new Label("Token lifetime");
        dashboardTitle.getStyleClass().add("pretty-row-label");
        displayLabels.add(dashboardTitle);
        countdownValue.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        displayLabels.add(countdownValue);
        lifetimeBar.setMaxWidth(Double.MAX_VALUE);
        lifetimeBar.setPrefHeight(8);
        expiryDetailValue.getStyleClass().add("app-subtitle");
        displayLabels.add(expiryDetailValue);
        refreshButton.setMaxWidth(Double.MAX_VALUE);
        refreshButton.setOnAction(event -> onRefresh.run());
        refreshButton.setTooltip(new Tooltip(
                "Renew the access token now with the refresh token, before it expires."));
        VBox dashboard = new VBox(6, dashboardTitle, countdownValue, lifetimeBar,
                expiryDetailValue, refreshButton);
        dashboard.setPadding(new Insets(10, 0, 0, 0));

        getChildren().addAll(grid, dashboard);

        ticker = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), event -> tick()));
        ticker.setCycleCount(Animation.INDEFINITE);

        showNothingYet();
    }

    /** Supplies the renewal action behind the Refresh token button. */
    void setOnRefresh(Runnable handler) {
        onRefresh = handler == null ? () -> {
        } : handler;
    }

    /** No session exists yet; every value says what will appear there. */
    void showNothingYet() {
        stopCountdown();
        current = null;
        refreshing = false;
        stateValue.setText("No session exists yet.");
        setRowVisible(stateValue, true);
        hide(requestedValue, scopesValue, missingValue, patientValue, encounterValue, subjectValue);
        updateLifetime();
    }

    /** Fills the panel from a live session; never shows the token itself. */
    void show(SmartAuthorizationSession session) {
        if (session == null || session.isLoggedOut()) {
            stopCountdown();
            current = null;
            refreshing = false;
            stateValue.setText(session == null ? "No session exists yet."
                    : "The session was cleared (logout). Authorize again for a new one.");
            setRowVisible(stateValue, true);
            hide(requestedValue, scopesValue, missingValue, patientValue, encounterValue,
                    subjectValue);
            updateLifetime();
            return;
        }
        current = session;
        stateValue.setText(stateText(session));
        setRowVisible(stateValue, true);
        setRow(requestedValue, requestedText(session));
        setRow(scopesValue, grantedText(session));
        setRow(missingValue, missingText(session));
        // A launch can succeed without patient context — identity-scoped launches carry
        // none — so an absent patient says so rather than hiding. A row that vanishes
        // whenever there is nothing to show reads as a bug in the panel, not as a
        // normal outcome of a launch.
        setRow(patientValue, patientText(session));
        setRow(encounterValue, session.encounter());
        setRow(subjectValue, session.subject().orElse(null));
        updateLifetime();
        startCountdown();
    }

    /** Stops the live countdown. Called when the workbench closes. */
    void stopCountdown() {
        ticker.stop();
    }

    /**
     * Whether the session is usable, and whether it can renew itself.
     *
     * <p>Renewal is stated either way. A token server like Smile CDR's issues tokens that
     * last about a minute, so "no refresh token" is the difference between a session that
     * keeps working and one that needs a new authorization almost straight away.</p>
     */
    static String stateText(SmartAuthorizationSession session) {
        if (session.needsReauthorization()) {
            return "Authorization expired. Authorize again for a new session.";
        }
        String held = "Authorized. The access token is held in memory and never shown here.";
        if (session.canRefresh()) {
            return held + " It is renewed with the refresh token when it expires, or choose"
                    + " Refresh token to renew it now.";
        }
        return held + " No refresh token was issued, so authorize again when it expires"
                + " (request offline_access or online_access to allow renewal).";
    }

    /**
     * What the server granted, which may differ from what the launch requested.
     *
     * <p>Reported from the token response — never from the request — so a server that
     * narrows a scope is shown as narrowing it.</p>
     */
    private static String grantedText(SmartAuthorizationSession session) {
        String granted = session.grantedScope();
        if (granted == null || granted.isBlank()) {
            return null;
        }
        return granted;
    }

    /** The scopes the authorization request asked for, or null when unrecorded. */
    private static String requestedText(SmartAuthorizationSession session) {
        String requested = session.requestedScope();
        if (requested == null || requested.isBlank()) {
            return null;
        }
        return requested;
    }

    /**
     * Requested scopes the server did not grant, with an explicit "none missing" answer
     * when both lists are known. Hidden when the requested scope or the granted scope was
     * not stated, because nothing can be compared then.
     */
    private static String missingText(SmartAuthorizationSession session) {
        String requested = session.requestedScope();
        String granted = session.grantedScope();
        if (requested == null || requested.isBlank() || granted == null || granted.isBlank()) {
            return null;
        }
        List<String> missing = SmartScopeCatalog.missing(requested,
                SmartScopeCatalog.parse(granted));
        if (missing.isEmpty()) {
            return "None — every requested scope was granted (wildcard requests may have been narrowed).";
        }
        return String.join(" ", missing);
    }

    /**
     * The granted patient context, or the reason there is none.
     *
     * <p>A blank patient is rendered as an explanation rather than a hidden row: a
     * successful launch without patient context is a normal outcome, and the panel
     * should say so rather than imply a field failed to load.</p>
     */
    private static String patientText(SmartAuthorizationSession session) {
        String patient = session.patient();
        if (patient != null && !patient.isBlank()) {
            return patient;
        }
        return "None granted — a launch can succeed without patient context.";
    }

    /** One tick of the live countdown: refresh the numbers, state and button. */
    private void tick() {
        if (current == null || current.isLoggedOut()) {
            stopCountdown();
            updateLifetime();
            return;
        }
        stateValue.setText(stateText(current));
        updateLifetime();
    }

    /** Rewrites the dashboard from the session's current expiry and time. */
    private void updateLifetime() {
        SmartAuthorizationSession session = current;
        if (session == null || session.isLoggedOut()) {
            countdownValue.setText("No access token.");
            lifetimeBar.setProgress(0);
            hideProgress();
            expiryDetailValue.setText("");
            expiryDetailValue.setVisible(false);
            expiryDetailValue.setManaged(false);
            updateRefreshState();
            return;
        }
        Optional<Instant> expiresAt = session.expiresAt();
        if (expiresAt.isEmpty()) {
            countdownValue.setText("No lifetime stated by the server.");
            lifetimeBar.setProgress(0);
            hideProgress();
            expiryDetailValue.setText("");
            expiryDetailValue.setVisible(false);
            expiryDetailValue.setManaged(false);
            updateRefreshState();
            return;
        }
        Instant now = Instant.now();
        Instant expiry = expiresAt.get();
        countdownValue.setText(SmartTokenLifetime.countdown(Duration.between(now, expiry)));
        lifetimeBar.setProgress(SmartTokenLifetime.fractionRemaining(
                session.issuedAt().orElse(null), expiry, now));
        lifetimeBar.setVisible(true);
        lifetimeBar.setManaged(true);
        expiryDetailValue.setText("Expires at " + expiry);
        expiryDetailValue.setVisible(true);
        expiryDetailValue.setManaged(true);
        updateRefreshState();
    }

    private void hideProgress() {
        lifetimeBar.setVisible(false);
        lifetimeBar.setManaged(false);
    }

    /** Enables Refresh token only when the session can renew and no renewal is running. */
    private void updateRefreshState() {
        boolean can = current != null && !current.isLoggedOut() && current.canRefresh();
        refreshButton.setDisable(refreshing || !can);
        refreshButton.setText(refreshing ? "Refreshing ..." : "Refresh token");
        refreshButton.setTooltip(new Tooltip(refreshing
                ? "A token renewal is in flight."
                : can
                        ? "Renew the access token now with the refresh token, before it expires."
                        : "No refresh token was issued for this session. Authorize again to"
                                + " get a new token."));
    }

    /** Locks the button while a renewal runs; the dialog calls this around the call. */
    void setRefreshing(boolean busy) {
        refreshing = busy;
        updateRefreshState();
    }

    private void startCountdown() {
        ticker.play();
    }

    /** Everything on display, for a test to assert against. */
    String displayText() {
        StringBuilder all = new StringBuilder();
        for (Label label : displayLabels) {
            if (label.getText() != null && label.isVisible()) {
                all.append(label.getText()).append('\n');
            }
        }
        for (Node node : grid.getChildrenUnmodifiable()) {
            if (node instanceof Label label && label.getText() != null && label.isVisible()) {
                all.append(label.getText()).append('\n');
            }
        }
        return all.toString();
    }

    /** The countdown text as of the last tick, for a test. */
    String countdownText() {
        return countdownValue.getText();
    }

    /** The Refresh token button, for a test. */
    Button refreshButton() {
        return refreshButton;
    }

    private static Label valueLabel() {
        Label label = new Label();
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("app-subtitle");
        return label;
    }

    private int addRow(GridPane grid, int row, String title, Label value) {
        Label label = new Label(title);
        label.getStyleClass().add("pretty-row-label");
        grid.add(label, 0, row);
        grid.add(value, 1, row);
        GridPane.setHgrow(value, Priority.ALWAYS);
        rows.add(new Row(label, value));
        return row + 1;
    }

    private void setRow(Label value, String text) {
        if (text == null || text.isBlank()) {
            value.setText("");
            setRowVisible(value, false);
            return;
        }
        value.setText(text);
        setRowVisible(value, true);
    }

    private void hide(Label... values) {
        for (Label value : values) {
            value.setText("");
            setRowVisible(value, false);
        }
    }

    private void setRowVisible(Label value, boolean visible) {
        value.setVisible(visible);
        value.setManaged(visible);
        for (Row row : rows) {
            if (row.value() == value) {
                row.title().setVisible(visible);
                row.title().setManaged(visible);
            }
        }
    }
}
