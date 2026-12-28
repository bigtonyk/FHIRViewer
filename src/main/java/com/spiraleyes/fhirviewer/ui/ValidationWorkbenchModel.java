package com.spiraleyes.fhirviewer.ui;

import java.util.function.Consumer;

import com.spiraleyes.fhirviewer.model.ValidationReport;

/**
 * Holds the last validation report of the window.
 *
 * <p>The window stores each new report here when Validate runs. The Validation
 * Workbench reads it and listens for changes, so a new run replaces the report
 * on screen without the workbench needing to run validation itself. Editing the
 * resource does not touch this model: the report stays a snapshot of its run.</p>
 */
final class ValidationWorkbenchModel {

    private ValidationReport report;
    private Consumer<ValidationReport> listener = value -> { };

    /** The last report, or {@code null} when validation has not run yet. */
    ValidationReport report() {
        return report;
    }

    /** Replaces the last report. A {@code null} report is ignored. */
    void setReport(ValidationReport newReport) {
        if (newReport == null) {
            return;
        }
        report = newReport;
        listener.accept(newReport);
    }

    /** Registers the single listener told about a new report; {@code null} clears it. */
    void setListener(Consumer<ValidationReport> newListener) {
        listener = newListener == null ? value -> { } : newListener;
    }
}
