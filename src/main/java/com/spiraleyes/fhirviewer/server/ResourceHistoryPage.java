package com.spiraleyes.fhirviewer.server;

import java.util.List;

/**
 * One page of a resource's version history.
 *
 * @param versions    history entries, in the order the server returned them
 * @param nextPageUrl the server's own {@code next} link, or {@code null} on the last page
 */
public record ResourceHistoryPage(List<ResourceVersion> versions, String nextPageUrl) {

    public ResourceHistoryPage {
        versions = versions == null ? List.of() : List.copyOf(versions);
        nextPageUrl = nextPageUrl == null || nextPageUrl.isBlank() ? null : nextPageUrl.trim();
    }

    public static ResourceHistoryPage empty() {
        return new ResourceHistoryPage(List.of(), null);
    }

    /** True when another page can be fetched from {@link #nextPageToken()}. */
    public boolean hasNextPage() {
        return nextPageUrl != null;
    }

    /** The server-supplied URL for the next page, or {@code null}. */
    public String nextPageToken() {
        return nextPageUrl;
    }
}
