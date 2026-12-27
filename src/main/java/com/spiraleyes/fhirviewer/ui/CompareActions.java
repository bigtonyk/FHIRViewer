package com.spiraleyes.fhirviewer.ui;

import java.util.function.Consumer;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerManager;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirService;

import javafx.stage.Stage;

/**
 * Opens the compare dialog for the resource in the window: against another local file or
 * against that resource's copy on a configured FHIR server.
 *
 * <p>Read-only: nothing here writes to a file, a server or the document, so unsaved edits
 * in the window are part of the comparison and are left untouched.</p>
 */
final class CompareActions {

    private final Stage owner;
    private final FhirService fhirService;
    private final FhirServerService serverService;
    private final FhirServerManager serverManager;
    private final ServerResourceActions serverResourceActions;
    private final ThemeManager themeManager;
    private final DocumentPort document;
    private final Consumer<String> status;

    CompareActions(Stage owner, FhirService fhirService, FhirServerService serverService,
            FhirServerManager serverManager, ServerResourceActions serverResourceActions,
            ThemeManager themeManager, DocumentPort document, Consumer<String> status) {
        this.owner = owner;
        this.fhirService = fhirService;
        this.serverService = serverService;
        this.serverManager = serverManager;
        this.serverResourceActions = serverResourceActions;
        this.themeManager = themeManager;
        this.document = document;
        this.status = status;
    }

    /** Opens the compare dialog for the displayed resource, or says why it cannot. */
    void compare() {
        IBaseResource current = document.resource();
        if (current == null) {
            status.accept("Nothing to compare. Open a FHIR resource first.");
            return;
        }
        ServerOrigin origin = document.origin();
        FhirServerConfiguration preselect = serverResourceActions.serverFor(origin);
        CompareDialog dialog = new CompareDialog(fhirService, serverService,
                serverManager.servers(), preselect, current, document.label(), origin);
        dialog.initOwner(owner);
        DialogTheme.apply(dialog.getDialogPane(), themeManager);
        dialog.getDialogPane().setPrefWidth(1000);
        dialog.getDialogPane().setPrefHeight(680);
        dialog.showAndWait();
    }
}
