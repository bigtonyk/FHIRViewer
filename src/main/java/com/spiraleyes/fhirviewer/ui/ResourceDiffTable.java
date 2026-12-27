package com.spiraleyes.fhirviewer.ui;

import java.util.List;

import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

/**
 * Builds the field-diff table shared by version history and resource comparison.
 *
 * <p>One table definition means the two screens show changes in exactly the same way:
 * what kind of change, which field, the old value and the new value.</p>
 */
final class ResourceDiffTable {

    private ResourceDiffTable() {
    }

    /**
     * Sets the columns and the empty message on the table.
     *
     * @param table       the table to fill with {@link FieldChange} rows
     * @param placeholder the message shown while the table has no rows
     */
    static void configure(TableView<FieldChange> table, String placeholder) {
        TableColumn<FieldChange, String> kindColumn = new TableColumn<>("Change");
        kindColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().kind().name()));
        kindColumn.setPrefWidth(95);

        TableColumn<FieldChange, String> pathColumn = new TableColumn<>("Field");
        pathColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().path()));
        pathColumn.setPrefWidth(300);

        TableColumn<FieldChange, String> oldColumn = new TableColumn<>("Old value");
        oldColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().oldValue()));
        oldColumn.setPrefWidth(220);

        TableColumn<FieldChange, String> newColumn = new TableColumn<>("New value");
        newColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().newValue()));
        newColumn.setPrefWidth(220);

        table.getColumns().setAll(List.of(kindColumn, pathColumn, oldColumn, newColumn));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label(placeholder));
    }
}
