package com.spiraleyes.fhirviewer.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;

/**
 * The find controls shared by the Pretty, JSON and XML views: a query field, Previous
 * and Next buttons, and a match counter such as {@code 2 of 5}.
 *
 * <p>The bar holds no find logic of its own; it forwards the query and the button presses
 * to a {@link Listener} and shows the count that the view reports back.</p>
 */
final class FindBar extends HBox {

    /** The view's side of the find bar. */
    interface Listener {

        /** The query text changed; an empty query clears the search. */
        void queryChanged(String query);

        /** The user asked for the next match (wraps around at the end). */
        void next();

        /** The user asked for the previous match (wraps around at the start). */
        void previous();
    }

    private final TextField queryField = new TextField();
    private final Button previousButton = new Button("Previous");
    private final Button nextButton = new Button("Next");
    private final Label countLabel = new Label("");

    FindBar(Listener listener) {
        super(6);
        setAlignment(Pos.CENTER_LEFT);
        queryField.setPromptText("Find in view...");
        queryField.setPrefWidth(190);
        queryField.setMaxWidth(220);
        queryField.setTooltip(new Tooltip(
                "Find text in this view (case insensitive). Use Previous and Next to step through matches."));
        previousButton.getStyleClass().addAll("button-flat", "flat");
        previousButton.setTooltip(new Tooltip("Go to the previous match."));
        nextButton.getStyleClass().addAll("button-flat", "flat");
        nextButton.setTooltip(new Tooltip("Go to the next match."));
        countLabel.getStyleClass().add("find-count");
        countLabel.setMinWidth(70);

        queryField.textProperty().addListener((observable, previous, text) ->
                listener.queryChanged(text == null ? "" : text));
        previousButton.setOnAction(event -> listener.previous());
        nextButton.setOnAction(event -> listener.next());

        getChildren().addAll(queryField, previousButton, nextButton, countLabel);
        showCount(0, 0);
    }

    TextField queryField() {
        return queryField;
    }

    Button previousButton() {
        return previousButton;
    }

    Button nextButton() {
        return nextButton;
    }

    Label countLabel() {
        return countLabel;
    }

    /**
     * Shows which match is current and how many there are in total.
     *
     * @param current the 1-based index of the current match, ignored when total is zero
     * @param total   the number of matches; zero shows "No matches" for a non-empty query
     */
    void showCount(int current, int total) {
        if (total <= 0) {
            boolean hasQuery = queryField.getText() != null && !queryField.getText().isEmpty();
            countLabel.setText(hasQuery ? "No matches" : "");
            previousButton.setDisable(true);
            nextButton.setDisable(true);
            return;
        }
        countLabel.setText(current + " of " + total);
        previousButton.setDisable(false);
        nextButton.setDisable(false);
    }

    /** Moves the keyboard focus to the query field and selects its text. */
    void focusQuery() {
        queryField.requestFocus();
        queryField.selectAll();
    }
}
