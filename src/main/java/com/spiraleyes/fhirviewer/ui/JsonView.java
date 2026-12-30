package com.spiraleyes.fhirviewer.ui;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import com.spiraleyes.fhirviewer.model.ResourceNode;

/**
 * Editable view that shows the resource rendered as FHIR JSON.
 *
 * <p>The application renders text itself with HAPI FHIR rather than using a web view,
 * so the displayed JSON is exactly what a FHIR parser produces. The text can be edited
 * directly; nothing is parsed while typing. The window installs an apply handler which
 * parses, validates and replaces the current resource, after which every view is
 * refreshed from the new resource.</p>
 */
public class JsonView extends VBox implements ElementNavigationTarget {

    private final TextArea area = new TextArea();
    private final Button copyButton = new Button("Copy");
    private final Button formatButton = new Button("Format");
    private final Button applyButton = new Button("Apply Changes");
    private final Label editMark = new Label("Unapplied edits");
    private final ScrollPane scrollPane = new ScrollPane();
    private final BooleanProperty edited = new SimpleBooleanProperty(false);
    private final FindBar findBar = new FindBar(new FindBar.Listener() {
        @Override
        public void queryChanged(String query) {
            find(query);
        }

        @Override
        public void next() {
            nextMatch();
        }

        @Override
        public void previous() {
            previousMatch();
        }
    });
    private final TextMatcher matcher = new TextMatcher();
    /** Called with candidate tree paths for the current match. */
    private Consumer<List<String>> onSelectPath = paths -> { };

    /** The text last shown from the resource; the editor differs from it while editing. */
    private String shownText = "";

    /** Called with the edited text when the user applies the changes. */
    private Consumer<String> applyHandler = text -> { };

    public JsonView() {
        getStyleClass().addAll("card", "code-view");
        setSpacing(0);
        setFillWidth(true);  // Fill the available width in the tab
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);  // Allow the VBox to grow

        // Editable source: parse only on explicit apply, never while typing.
        area.setEditable(true);
        area.setWrapText(false);
        area.getStyleClass().addAll("mono-text", "code-area");
        
        // The editor fills the whole pane; its own scroll bars handle text that does
        // not fit (fitToWidth/fitToHeight keep the wrapper from shrinking the editor).
        scrollPane.setContent(area);
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(true);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.getStyleClass().add("code-scroll-pane");
        VBox.setVgrow(scrollPane, Priority.ALWAYS);
        scrollPane.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);  // Allow ScrollPane to grow

        copyButton.getStyleClass().addAll("button-flat", "flat");
        copyButton.setOnAction(event -> copyToClipboard());

        formatButton.getStyleClass().addAll("button-flat", "flat");
        formatButton.setOnAction(event -> format());

        editMark.getStyleClass().add("edit-mark");
        editMark.setTooltip(new Tooltip(
                "The text differs from the resource. Apply Changes to keep it, or discard it."));
        showEditMark(false);
        area.textProperty().addListener((observable, previous, text) -> {
            updateEditedState();
            refreshFind();
        });

        applyButton.getStyleClass().add("button-primary");
        applyButton.setTooltip(new Tooltip(
                "Parse and validate the edited JSON, then replace the current resource with it."));
        applyButton.setOnAction(event -> applyHandler.accept(area.getText()));
        // Ctrl+Enter (Cmd+Enter on macOS) applies as well; the filter runs before the
        // editor handles the key, so no newline is inserted.
        area.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.isShortcutDown() && event.getCode() == KeyCode.ENTER) {
                applyHandler.accept(area.getText());
                event.consume();
            } else if (event.isShortcutDown() && event.getCode() == KeyCode.F) {
                findBar.focusQuery();
                event.consume();
            }
        });

        HBox toolbar = new HBox(copyButton, formatButton, editMark, applyButton, findBar);
        toolbar.getStyleClass().add("code-toolbar");
        HBox.setHgrow(toolbar, Priority.ALWAYS);  // Allow toolbar to grow horizontally

        getChildren().addAll(toolbar, scrollPane);
        showNothing();
    }

    /** Displays the supplied JSON text as the new unedited baseline. */
    public void show(String json) {
        setText(json == null ? "" : json);
        area.positionCaret(0);
    }

    /** The text currently in the editor, including any unapplied edits. */
    public String getText() {
        return area.getText();
    }

    /** Whether the editor text differs from the resource text last shown. */
    public boolean hasUnappliedEdits() {
        return edited.get();
    }

    /** True while the editor text differs from the resource; the tab title can bind to it. */
    public ReadOnlyBooleanProperty editedProperty() {
        return edited;
    }

    /** Whether the "Unapplied edits" mark is shown in the toolbar. */
    boolean isEditMarkShown() {
        return editMark.isVisible() && editMark.isManaged();
    }

    /** Puts the resource text back into the editor, dropping unapplied edits. */
    public void discardEdits() {
        setText(shownText);
        area.positionCaret(0);
    }

    /** Replaces the editor text as typing would; used by tests. */
    void setEditorText(String text) {
        area.setText(text);
    }

    /** Installs the handler that applies the edited text to the current resource. */
    public void setOnApplyRequested(Consumer<String> handler) {
        this.applyHandler = handler == null ? text -> { } : handler;
    }

    /** Installs the handler that selects the tree node for the current find match. */
    public void setOnSelectPath(Consumer<List<String>> handler) {
        this.onSelectPath = handler == null ? paths -> { } : handler;
    }

    /** The find controls of this view. */
    FindBar findBar() {
        return findBar;
    }

    /** Runs a find over the editor text and shows the first match. */
    void find(String query) {
        int count = matcher.update(area.getText(), query);
        if (count == 0) {
            findBar.showCount(0, 0);
            return;
        }
        showCurrentMatch();
    }

    /** Moves to the next match, wrapping around at the end. */
    void nextMatch() {
        if (matcher.next()) {
            showCurrentMatch();
        }
    }

    /** Moves to the previous match, wrapping around at the start. */
    void previousMatch() {
        if (matcher.previous()) {
            showCurrentMatch();
        }
    }

    /** Re-runs the current query after the editor text changed. */
    private void refreshFind() {
        String query = findBar.queryField().getText();
        if (query != null && !query.isEmpty()) {
            find(query);
        }
    }

    /** Selects the current match in the text and selects its tree node. */
    private void showCurrentMatch() {
        findBar.showCount(matcher.current(), matcher.count());
        String text = area.getText();
        int start = matcher.currentOffset();
        int end = Math.min(start + matcher.query().length(), text.length());
        area.selectRange(start, end);
        Platform.runLater(() -> {
            area.setScrollTop(area.getScrollTop() + 1);
            area.setScrollTop(area.getScrollTop() - 1);
        });
        onSelectPath.accept(TextPathIndex.jsonCandidatesAt(text, start));
    }

    /** Start of the current text selection; used by tests. */
    int selectionStart() {
        return area.getSelection().getStart();
    }

    /** End of the current text selection; used by tests. */
    int selectionEnd() {
        return area.getSelection().getEnd();
    }

    /** Clears the view. */
    public void showNothing() {
        setText("");
    }

    private void setText(String text) {
        shownText = text;
        area.setText(text);
        updateEditedState();
    }

    private void updateEditedState() {
        boolean differs = !area.getText().equals(shownText);
        edited.set(differs);
        showEditMark(differs);
    }

    private void showEditMark(boolean visible) {
        editMark.setVisible(visible);
        editMark.setManaged(visible);
    }

    @Override
    public void scrollToElement(ResourceNode node) {
        if (node == null || node.getElementInfo().getName() == null) {
            return;
        }
        String name = node.getElementInfo().getName();
        String text = area.getText();
        if (text.isBlank()) {
            return;
        }
        
        // Find the line containing the element name
        int line = findLineContaining(text, name);
        if (line < 0) {
            return;
        }
        
        Platform.runLater(() -> {
            int offset = lineStartOffset(text, line);
            area.selectRange(offset, offset + Math.min(name.length(), text.length() - offset));
            // Scroll to make the selection visible
            area.setScrollTop(area.getScrollTop() + 1);
            area.setScrollTop(area.getScrollTop() - 1);
        });
    }

    private int findLineContaining(String text, String search) {
        // Match FHIR element names even when attribute values contain the name
        // (e.g. xml "<status value=\"active\"/>" should not match "value" by accident).
        // Search for the element name at the start of a line or right after whitespace
        // and require a non-word character or whitespace separator.
        String lowerText = text.toLowerCase();
        String lowerSearch = search.toLowerCase();
        int lineStart = 0;
        int lineNum = 0;
        int pos = 0;
        int searchLen = search.length();
        while (pos < text.length()) {
            if (pos == lineStart || (pos > 0 && text.charAt(pos - 1) == '\n')) {
                int lineEnd = text.indexOf('\n', pos);
                if (lineEnd < 0) {
                    lineEnd = text.length();
                }
                int match = indexOfWord(lowerText, pos, lineEnd, lowerSearch);
                if (match >= 0) {
                    return lineNum;
                }
                lineNum++;
                pos = lineEnd + 1;
                lineStart = pos;
            } else {
                pos++;
            }
        }
        return -1;
    }

    private int indexOfWord(String text, int from, int to, String search) {
        int pos = from;
        while (pos <= to - search.length()) {
            int idx = text.indexOf(search, pos);
            if (idx < 0 || idx > to) {
                return -1;
            }
            boolean startOk = (idx == from) || !Character.isLetterOrDigit(text.charAt(idx - 1));
            boolean endOk = (idx + search.length() >= to)
                    || !Character.isLetterOrDigit(text.charAt(idx + search.length()));
            if (startOk && endOk) {
                return idx;
            }
            pos = idx + 1;
        }
        return -1;
    }

    private int lineStartOffset(String text, int lineNum) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (count == lineNum) {
                    return i + 1;
                }
                count++;
            }
        }
        return 0;
    }

    private void copyToClipboard() {
        javafx.scene.input.Clipboard clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
        javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
        content.putString(area.getText());
        clipboard.setContent(content);
    }

    /**
     * Reformats the JSON: the text HAPI FHIR produces is already pretty printed,
     * so this collapses the text first and pretty prints it again with the
     * standard indentation of two spaces.
     */
    private void format() {
        String text = area.getText();
        if (text.isBlank()) {
            return;
        }
        try {
            area.setText(new com.fasterxml.jackson.databind.ObjectMapper()
                    .writerWithDefaultPrettyPrinter()
                    .writeValueAsString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(text)));
            area.positionCaret(0);
        } catch (IOException e) {
            // Not valid JSON: leave the text as it is.
        }
    }
}
