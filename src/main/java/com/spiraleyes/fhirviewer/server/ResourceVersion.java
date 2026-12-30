package com.spiraleyes.fhirviewer.server;

import org.hl7.fhir.instance.model.api.IBaseResource;

/**
 * One version from a resource's {@code $history} Bundle.
 *
 * @param versionId   the server's version id, for example {@code 3}
 * @param lastUpdated the server's last-updated or last-modified time, or {@code null}
 * @param method      the request method recorded for this version ({@code POST},
 *                    {@code PUT}, {@code DELETE}), or {@code null}
 * @param resource    the version's resource, or {@code null} for a deleted version
 */
public record ResourceVersion(String versionId, String lastUpdated, String method,
        IBaseResource resource) {

    public ResourceVersion {
        if (versionId == null || versionId.isBlank()) {
            throw new IllegalArgumentException("A history version needs a version id.");
        }
        versionId = versionId.trim();
        lastUpdated = lastUpdated == null || lastUpdated.isBlank() ? null : lastUpdated.trim();
        method = method == null || method.isBlank() ? null : method.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /** True when this version has no resource because the resource was deleted then. */
    public boolean deleted() {
        return resource == null || "DELETE".equals(method);
    }

    /** True when the server recorded a create for this version. */
    public boolean created() {
        return "POST".equals(method);
    }

    /** Short label for lists and selectors. */
    @Override
    public String toString() {
        StringBuilder label = new StringBuilder("Version ").append(versionId);
        if (deleted()) {
            label.append(" (deleted)");
        }
        if (lastUpdated != null) {
            label.append(" · ").append(lastUpdated);
        }
        return label.toString();
    }
}
