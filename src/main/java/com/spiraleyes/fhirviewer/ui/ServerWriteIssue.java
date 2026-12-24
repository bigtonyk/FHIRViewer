package com.spiraleyes.fhirviewer.ui;

import com.spiraleyes.fhirviewer.server.rest.RestOperationOutcome;

/**
 * One server refusal issue, paired with the tree path it matched.
 *
 * @param issue       the server's issue
 * @param matchedPath the tree path to highlight, or {@code null} when nothing matched
 */
record ServerWriteIssue(RestOperationOutcome issue, String matchedPath) {

    boolean hasMatch() {
        return matchedPath != null && !matchedPath.isBlank();
    }

    /** One line for the "Write refused by server" list. */
    String getDisplayText() {
        StringBuilder text = new StringBuilder();
        if (issue.severity() != null && !issue.severity().isBlank()) {
            text.append('[').append(issue.severity()).append("] ");
        }
        if (issue.code() != null && !issue.code().isBlank()) {
            text.append('[').append(issue.code()).append("] ");
        }
        if (issue.diagnostics() != null && !issue.diagnostics().isBlank()) {
            text.append(issue.diagnostics().trim());
        } else {
            text.append("The server refused the write but gave no detail.");
        }
        if (hasMatch()) {
            text.append(" - ").append(matchedPath);
        } else if (issue.expression() != null && !issue.expression().isBlank()) {
            text.append(" - ").append(issue.expression().trim())
                    .append(" (no matching element in the tree)");
        } else if (!issue.location().isEmpty()) {
            text.append(" - ").append(String.join(", ", issue.location()))
                    .append(" (no matching element in the tree)");
        } else {
            text.append(" (no element path in the issue)");
        }
        return text.toString();
    }

    @Override
    public String toString() {
        return getDisplayText();
    }
}
