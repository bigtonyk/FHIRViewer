package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.control.Tooltip;

import com.spiraleyes.fhirviewer.model.ResourceNode;

/**
 * Displays the FHIR resource hierarchy and reports the selected element.
 *
 * <p>The tree is rebuilt from a {@link ResourceNode} tree produced by the FHIR layer;
 * this class contains no FHIR knowledge at all.</p>
 */
public class ResourceTreeView extends TreeView<ResourceNode> {

    /**
     * A short status mark shown on a reference element, for example "Missing". The kind
     * selects the warning or error colour.
     */
    public record ReferenceMark(String label, Kind kind) {

        /** How prominent the mark is. */
        public enum Kind {
            /** The reference looks fine, for example it resolves in the loaded data. */
            OK,
            /** The reference was not checked or points elsewhere, so it may need a look. */
            WARNING,
            /** The reference is broken. */
            ERROR
        }
    }

    /** Trees up to this many nodes are built in one step; larger ones in batches. */
    private static final int EAGER_NODE_LIMIT = 1000;
    /** Tree items added per JavaFX pulse for a large tree. */
    private static final int NODE_BATCH = 200;

    private Consumer<ResourceNode> selectionHandler = node -> { };
    private Consumer<ResourceNode> referenceHandler = node -> { };
    /** The full tree currently loaded, kept so the search filter can rebuild from it. */
    private ResourceNode rootNode;
    /** The filter currently applied to the tree; an empty string shows every element. */
    private String filterQuery = "";
    /** The element path marked as the failing element, or {@code null}. */
    private String highlightedPath;
    /** Reference status marks by element path; empty when no marks are shown. */
    private Map<String, ReferenceMark> referenceMarks = Map.of();
    /** Incremented for each show so a pending batch of an old tree stops. */
    private long renderGeneration;
    /** True while a large tree is still adding items in batches. */
    private boolean rendering;

    public ResourceTreeView() {
        setShowRoot(true);
        setCellFactory(view -> new ResourceNodeCell());
        getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> {
            // A cleared selection is reported as null: rebuilding the tree after an edit
            // clears it, and the details panel should then show its empty state until the
            // edited element has been selected again.
            selectionHandler.accept(selected == null ? null : selected.getValue());
        });
        setOnMouseClicked(event -> {
            if (event.getClickCount() == 2) {
                TreeItem<ResourceNode> selected = getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() != null) {
                    referenceHandler.accept(selected.getValue());
                }
            }
        });
    }

    /** Sets the handler called when a tree element is selected, or with null when none is. */
    public void setOnNodeSelected(Consumer<ResourceNode> handler) {
        this.selectionHandler = handler == null ? node -> { } : handler;
    }

    /**
     * Sets the handler called when an element is activated (double click). Used
     * for navigating FHIR references to their target in the loaded data set.
     */
    public void setOnReferenceActivated(Consumer<ResourceNode> handler) {
        this.referenceHandler = handler == null ? node -> { } : handler;
    }

    /**
     * Replaces the tree with a new root node, without reference status marks.
     *
     * @param root the tree to display, or {@code null} to clear the view
     */
    public void show(ResourceNode root) {
        show(root, Map.of());
    }

    /**
     * Replaces the tree with a new root node and marks the reference elements named in
     * {@code marks}.
     *
     * @param root  the tree to display, or {@code null} to clear the view
     * @param marks status marks by element path; paths not named there get no mark
     */
    public void show(ResourceNode root, Map<String, ReferenceMark> marks) {
        referenceMarks = marks == null ? Map.of() : Map.copyOf(marks);
        rootNode = root;
        highlightedPath = null;
        long generation = ++renderGeneration;
        rendering = false;
        if (root == null) {
            setRoot(null);
            return;
        }
        // The search filter is kept: an edit rebuilds the tree and the user should keep
        // looking at the same subset of the resource.
        if (filterQuery.isEmpty() && countNodes(root) > EAGER_NODE_LIMIT) {
            TreeItem<ResourceNode> rootItem = new TreeItem<>(root);
            setRoot(rootItem);
            rootItem.setExpanded(true);
            Deque<PendingChildren> queue = new ArrayDeque<>();
            queue.add(new PendingChildren(rootItem, root.getChildren(), 0));
            rendering = true;
            fillInParts(queue, generation);
            return;
        }
        TreeItem<ResourceNode> rootItem = toTreeItem(root, filterQuery.isEmpty() ? null : filterQuery);
        setRoot(rootItem);
        rootItem.setExpanded(true);
        if (!filterQuery.isEmpty()) {
            expandMatching(rootItem);
        }
    }

    /** Adds tree items in batches per JavaFX pulse, so a large tree does not freeze the window. */
    private void fillInParts(Deque<PendingChildren> queue, long generation) {
        if (generation != renderGeneration) {
            return;
        }
        int budget = NODE_BATCH;
        while (!queue.isEmpty() && budget > 0) {
            PendingChildren pending = queue.peek();
            if (pending.next >= pending.children.size()) {
                queue.poll();
                continue;
            }
            ResourceNode child = pending.children.get(pending.next++);
            TreeItem<ResourceNode> childItem = new TreeItem<>(child);
            pending.parent.getChildren().add(childItem);
            if (!child.getChildren().isEmpty()) {
                queue.push(new PendingChildren(childItem, child.getChildren(), 0));
            }
            budget--;
        }
        if (!queue.isEmpty()) {
            Platform.runLater(() -> fillInParts(queue, generation));
        } else {
            rendering = false;
        }
    }

    /** True when a large tree has finished adding its items. */
    boolean isRenderingComplete() {
        return !rendering;
    }

    private static int countNodes(ResourceNode node) {
        int count = 1;
        for (ResourceNode child : node.getChildren()) {
            count += countNodes(child);
        }
        return count;
    }

    /** One parent whose children are added batch by batch. */
    private static final class PendingChildren {
        private final TreeItem<ResourceNode> parent;
        private final List<ResourceNode> children;
        private int next;

        PendingChildren(TreeItem<ResourceNode> parent, List<ResourceNode> children, int next) {
            this.parent = parent;
            this.children = children;
            this.next = next;
        }
    }

    /**
     * Filters the tree to the nodes whose text contains the query (case
     * insensitive), keeping the ancestors of every match so the results stay
     * reachable. An empty query restores the full tree.
     */
    public void applyFilter(String query) {
        filterQuery = query == null ? "" : query.trim().toLowerCase();
        if (rootNode == null) {
            return;
        }
        renderGeneration++;
        rendering = false;
        if (filterQuery.isEmpty()) {
            show(rootNode, referenceMarks);
            return;
        }
        TreeItem<ResourceNode> rootItem = toTreeItem(rootNode, filterQuery);
        setRoot(rootItem);
        rootItem.setExpanded(true);
        expandMatching(rootItem);
    }

    /**
     * Selects the node with the given element path and scrolls it into view, expanding
     * its ancestors. Used after an edit so the tree keeps showing the element that was
     * being worked on.
     *
     * @param path an element path produced by the tree builder, for example
     *             {@code Patient.name[0].family}
     * @return {@code true} when a node with that path was found and selected
     */
    public boolean selectPath(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        TreeItem<ResourceNode> item = findByPath(getRoot(), path);
        if (item == null) {
            return false;
        }
        for (TreeItem<ResourceNode> parent = item.getParent(); parent != null; parent = parent.getParent()) {
            parent.setExpanded(true);
        }
        getSelectionModel().select(item);
        int row = getRow(item);
        if (row >= 0) {
            scrollTo(row);
        }
        return true;
    }

    /**
     * Selects, scrolls to and marks the node with the given path as the failing element.
     *
     * @return {@code true} when a node with that path was found
     */
    public boolean highlightPath(String path) {
        if (!selectPath(path)) {
            return false;
        }
        highlightedPath = path;
        refresh();
        return true;
    }

    /** Removes the failing-element mark, if any. */
    public void clearHighlight() {
        if (highlightedPath == null) {
            return;
        }
        highlightedPath = null;
        refresh();
    }

    /** The path currently marked as the failing element, or {@code null}. */
    String highlightedPath() {
        return highlightedPath;
    }

    /** The reference status mark shown on the element with this path, or {@code null}. */
    ReferenceMark referenceMark(String path) {
        return path == null ? null : referenceMarks.get(path);
    }

    /** The cell text for a node, with the status mark added when there is one. */
    static String withReferenceMark(String text, ReferenceMark mark) {
        return mark == null ? text : text + "  [" + mark.label() + "]";
    }

    /** Every element path currently present in the tree. */
    public Set<String> paths() {
        Set<String> paths = new LinkedHashSet<>();
        collectPaths(getRoot(), paths);
        return paths;
    }

    private static void collectPaths(TreeItem<ResourceNode> item, Set<String> paths) {
        if (item == null) {
            return;
        }
        ResourceNode node = item.getValue();
        if (node != null && node.getPath() != null && !node.getPath().isBlank()) {
            paths.add(node.getPath());
        }
        for (TreeItem<ResourceNode> child : item.getChildren()) {
            collectPaths(child, paths);
        }
    }

    /** Depth first search for the first node with the given element path. */
    private static TreeItem<ResourceNode> findByPath(TreeItem<ResourceNode> item, String path) {
        if (item == null) {
            return null;
        }
        ResourceNode node = item.getValue();
        if (node != null && path.equals(node.getPath())) {
            return item;
        }
        for (TreeItem<ResourceNode> child : item.getChildren()) {
            TreeItem<ResourceNode> found = findByPath(child, path);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private void expandMatching(TreeItem<ResourceNode> item) {
        item.setExpanded(true);
        for (TreeItem<ResourceNode> child : item.getChildren()) {
            expandMatching(child);
        }
    }

    private TreeItem<ResourceNode> toTreeItem(ResourceNode node, String filter) {
        TreeItem<ResourceNode> item = new TreeItem<>(node);
        for (ResourceNode child : node.getChildren()) {
            TreeItem<ResourceNode> childItem = toTreeItem(child, filter);
            if (filter == null || matches(childItem, filter)) {
                item.getChildren().add(childItem);
            }
        }
        return item;
    }

    /** True when the item itself or one of its descendants matches the filter. */
    private boolean matches(TreeItem<ResourceNode> item, String filter) {
        ResourceNode node = item.getValue();
        if (node != null && node.getDisplayText().toLowerCase().contains(filter)) {
            return true;
        }
        for (TreeItem<ResourceNode> child : item.getChildren()) {
            if (matches(child, filter)) {
                return true;
            }
        }
        return false;
    }

    /** Expands every node in the tree. */
    public void expandAll() {
        setExpanded(getRoot(), true);
    }

    /** Collapses all but the root node. */
    public void collapseAll() {
        setExpanded(getRoot(), false);
    }

    private TreeItem<ResourceNode> toTreeItem(ResourceNode node) {
        TreeItem<ResourceNode> item = new TreeItem<>(node);
        for (ResourceNode child : node.getChildren()) {
            item.getChildren().add(toTreeItem(child));
        }
        return item;
    }

    private void setExpanded(TreeItem<ResourceNode> item, boolean expanded) {
        if (item == null) {
            return;
        }
        item.setExpanded(expanded);
        for (TreeItem<ResourceNode> child : item.getChildren()) {
            setExpanded(child, expanded);
        }
    }

    /** Tree cell that renders the element text and shows metadata as a tooltip. */
    private final class ResourceNodeCell extends TreeCell<ResourceNode> {

        @Override
        protected void updateItem(ResourceNode item, boolean empty) {
            super.updateItem(item, empty);
            getStyleClass().removeAll("tree-issue-highlight", "reference-error", "reference-warning");
            if (empty || item == null) {
                setText(null);
                setTooltip(null);
                return;
            }
            ReferenceMark mark = referenceMark(item.getPath());
            setText(withReferenceMark(item.getDisplayText(), mark));
            setTooltip(new Tooltip(
                    item.getPath()
                            + "\nType: " + item.getElementInfo().getTypeCode()
                            + "\nCardinality: " + item.getElementInfo().getCardinality()
                            + (mark == null ? "" : "\nReference: " + mark.label())));
            if (highlightedPath != null && highlightedPath.equals(item.getPath())) {
                getStyleClass().add("tree-issue-highlight");
            }
            if (mark != null && mark.kind() == ReferenceMark.Kind.ERROR) {
                getStyleClass().add("reference-error");
            } else if (mark != null && mark.kind() == ReferenceMark.Kind.WARNING) {
                getStyleClass().add("reference-warning");
            }
        }
    }
}