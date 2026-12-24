package com.spiraleyes.fhirviewer.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;

/**
 * Reads a FHIR {@code $history} Bundle into the application's own history page.
 *
 * <p>History entries differ from search entries: a deleted version has a request and a
 * response but no resource, and the version id can live on the resource's
 * {@code meta.versionId}, in the request URL, or in the response location. All three
 * places are checked before an entry is skipped.</p>
 */
public final class ServerHistoryBundleReader {

    private ServerHistoryBundleReader() {
    }

    /** Reads a history Bundle, or an empty page when the server sent none. */
    public static ResourceHistoryPage of(Bundle bundle) {
        if (bundle == null) {
            return ResourceHistoryPage.empty();
        }
        List<ResourceVersion> versions = new ArrayList<>();
        for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            if (entry == null) {
                continue;
            }
            IBaseResource resource = entry.getResource();
            String versionId = versionIdOf(entry, resource);
            if (versionId == null) {
                continue;
            }
            String lastUpdated = lastUpdatedOf(entry, resource);
            String method = entry.hasRequest() && entry.getRequest().hasMethod()
                    ? entry.getRequest().getMethod().toCode() : null;
            versions.add(new ResourceVersion(versionId, lastUpdated, method, resource));
        }
        return new ResourceHistoryPage(versions, nextLinkOf(bundle));
    }

    /** Finds the version id on the resource, the request URL, or the response location. */
    private static String versionIdOf(Bundle.BundleEntryComponent entry, IBaseResource resource) {
        if (resource != null && resource.getMeta() != null) {
            String fromMeta = resource.getMeta().getVersionId();
            if (fromMeta != null && !fromMeta.isBlank()) {
                return fromMeta.trim();
            }
        }
        if (entry.hasRequest()) {
            String fromUrl = versionFromHistoryPath(entry.getRequest().getUrl());
            if (fromUrl != null) {
                return fromUrl;
            }
        }
        if (entry.hasResponse() && entry.getResponse().getLocation() != null) {
            return versionFromHistoryPath(entry.getResponse().getLocation());
        }
        return null;
    }

    /** Extracts the token after the last {@code /_history/} in a URL. */
    private static String versionFromHistoryPath(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String path = url.trim();
        int fragment = path.indexOf('#');
        if (fragment >= 0) {
            path = path.substring(0, fragment);
        }
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int marker = path.lastIndexOf("/_history/");
        if (marker < 0) {
            return null;
        }
        String rest = path.substring(marker + "/_history/".length());
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        return rest.isBlank() ? null : rest;
    }

    private static String lastUpdatedOf(Bundle.BundleEntryComponent entry,
            IBaseResource resource) {
        if (resource != null && resource.getMeta() != null
                && resource.getMeta().getLastUpdated() != null) {
            return resource.getMeta().getLastUpdated().toInstant().toString();
        }
        if (entry.hasResponse() && entry.getResponse().getLastModified() != null) {
            return entry.getResponse().getLastModifiedElement().getValueAsString();
        }
        return null;
    }

    private static String nextLinkOf(Bundle bundle) {
        for (Bundle.BundleLinkComponent link : bundle.getLink()) {
            if (link == null || link.getRelation() == null || link.getUrl() == null) {
                continue;
            }
            if ("next".equals(link.getRelation().trim().toLowerCase(Locale.ROOT))) {
                return link.getUrl();
            }
        }
        return null;
    }
}
