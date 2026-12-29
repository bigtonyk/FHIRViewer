package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerService;
import com.spiraleyes.fhirviewer.server.ReferenceSearchPlan;
import com.spiraleyes.fhirviewer.server.SearchCriterion;
import com.spiraleyes.fhirviewer.server.SearchRequest;
import com.spiraleyes.fhirviewer.server.SearchResultPage;
import com.spiraleyes.fhirviewer.server.ServerCapabilities;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;

/**
 * Finds the resources on one server that refer to a resource, through ordinary filtered
 * searches such as {@code Observation?patient=Patient/p1}.
 *
 * <p>Runs only when the user asks for it, on a background thread, and touches no UI. It
 * reads what the server advertises (through the shared cache when it can), plans a search
 * for every usable reference parameter of each resource type, and keeps only references
 * that really point at the target. One call runs at most {@link #MAX_SEARCHES_PER_RUN}
 * searches; the next call continues with the planned searches that are left, and the
 * message says how many are left. When the server cannot do the search, the message says
 * why in plain words.</p>
 */
final class ServerInboundSearch implements ReferenceIntegrityDialog.InboundSearch {

    /** How many results one search asks for. Larger results are reported, not fetched. */
    static final int PAGE_SIZE = 50;

    /** The most searches one call runs, so one click cannot send unbounded requests. */
    static final int MAX_SEARCHES_PER_RUN = 25;

    private final FhirService fhirService;
    private final FhirServerService serverService;
    private final FhirServerConfiguration server;
    private final IBaseResource target;
    private final ServerCapabilitiesCache capabilitiesCache;

    /** The plan of the search in progress, or {@code null} before a search starts. */
    private ReferenceSearchPlan.Plan plan;
    /** The index of the next planned search to run. */
    private int nextQuery;
    private String targetKey;
    private final List<Inbound> rows = new ArrayList<>();
    private final Set<String> seen = new LinkedHashSet<>();
    private final List<String> failures = new ArrayList<>();
    private final Set<String> morePages = new LinkedHashSet<>();
    private final Set<String> searchedTypes = new LinkedHashSet<>();
    private int searched;

    ServerInboundSearch(FhirService fhirService, FhirServerService serverService,
            FhirServerConfiguration server, IBaseResource target,
            ServerCapabilitiesCache capabilitiesCache) {
        this.fhirService = fhirService;
        this.serverService = serverService;
        this.server = server;
        this.target = target;
        this.capabilitiesCache = capabilitiesCache;
    }

    /** Drops the progress of an earlier search, so the next call plans and starts fresh. */
    @Override
    public void reset() {
        plan = null;
        nextQuery = 0;
        targetKey = null;
        rows.clear();
        seen.clear();
        failures.clear();
        morePages.clear();
        searchedTypes.clear();
        searched = 0;
    }

    @Override
    public ReferenceIntegrityDialog.InboundResult search() {
        if (plan == null && !startPlan()) {
            return lastStartFailure;
        }
        String key = targetKey;
        String type = target.fhirType();
        int end = Math.min(nextQuery + MAX_SEARCHES_PER_RUN, plan.queries().size());
        for (; nextQuery < end; nextQuery++) {
            ReferenceSearchPlan.Query query = plan.queries().get(nextQuery);
            // A raw criterion so the reference value is sent as written: HAPI's parameter
            // builder adds an :exact modifier, which is not defined for reference parameters.
            SearchRequest request = new SearchRequest(query.resourceType(),
                    List.of(SearchCriterion.raw(query.parameter() + "=" + key
                            + "&_count=" + PAGE_SIZE)), PAGE_SIZE);
            try {
                SearchResultPage page = serverService.search(server, request);
                searched++;
                searchedTypes.add(query.resourceType());
                for (IBaseResource source : page.resources()) {
                    if (source == null || isTarget(source, type, idOf(target))) {
                        continue;
                    }
                    for (Inbound inbound : fhirService.inboundReferencesIn(source, target,
                            server.baseUrl())) {
                        if (seen.add(inbound.sourceName() + "|" + inbound.path())) {
                            rows.add(inbound);
                        }
                    }
                }
                if (page.links() != null && page.links().hasNext()) {
                    morePages.add(query.resourceType());
                }
            } catch (ServerOperationException failure) {
                failures.add(failureOf(query, failure));
            } catch (RuntimeException failure) {
                failures.add(failureOf(query, failure));
            }
        }
        int remaining = plan.queries().size() - nextQuery;
        return new ReferenceIntegrityDialog.InboundResult(List.copyOf(rows),
                message(key, searched, searchedTypes.size(), rows.size(), failures, morePages,
                        remaining),
                remaining);
    }

    /** The result to return when the search could not even be planned. */
    private ReferenceIntegrityDialog.InboundResult lastStartFailure;

    /**
     * Checks the target and plans the searches. Returns false and sets the failure result
     * when the server cannot be searched.
     */
    private boolean startPlan() {
        lastStartFailure = null;
        if (target == null || target.fhirType() == null || target.fhirType().isBlank()) {
            lastStartFailure = new ReferenceIntegrityDialog.InboundResult(List.of(),
                    "This resource has no type, so " + server.name()
                            + " cannot be searched for references to it.", 0);
            return false;
        }
        String type = target.fhirType();
        String key = type + "/" + idOf(target);
        if (key.endsWith("/")) {
            lastStartFailure = new ReferenceIntegrityDialog.InboundResult(List.of(),
                    "This " + type + " has no id, so " + server.name()
                            + " cannot be searched for references to it.", 0);
            return false;
        }
        ServerCapabilities capabilities = capabilitiesCache == null
                ? null : capabilitiesCache.get(server.baseUrl());
        if (capabilities == null) {
            try {
                capabilities = serverService.capabilities(server);
                if (capabilitiesCache != null) {
                    capabilitiesCache.put(server.baseUrl(), capabilities);
                }
            } catch (ServerOperationException failure) {
                lastStartFailure = new ReferenceIntegrityDialog.InboundResult(List.of(),
                        "Could not read what " + server.name() + " supports, so references to "
                                + key + " were not searched: " + ServerErrors.describe(failure),
                        0);
                return false;
            } catch (RuntimeException failure) {
                lastStartFailure = new ReferenceIntegrityDialog.InboundResult(List.of(),
                        "Could not read what " + server.name() + " supports, so references to "
                                + key + " were not searched: " + ServerErrors.describe(failure),
                        0);
                return false;
            }
        }
        ReferenceSearchPlan.Plan planned = ReferenceSearchPlan.plan(
                FhirContextFactory.r4(), type, capabilities);
        if (!planned.canSearch()) {
            lastStartFailure = new ReferenceIntegrityDialog.InboundResult(List.of(),
                    server.name() + " cannot search for references to " + key + ": "
                            + whyNot(planned.reason(), type) + ".", 0);
            return false;
        }
        targetKey = key;
        plan = planned;
        nextQuery = 0;
        return true;
    }

    private static String failureOf(ReferenceSearchPlan.Query query, Exception failure) {
        return query.resourceType() + " by " + query.parameter() + ": "
                + ServerErrors.describe(failure);
    }

    private String message(String key, int searched, int searchedTypes, int found,
            List<String> failures, Set<String> morePages, int remaining) {
        StringBuilder text = new StringBuilder();
        if (searched == 0 && !failures.isEmpty()) {
            text.append("Could not search ").append(server.name()).append(" for references to ")
                    .append(key).append(": ").append(String.join("; ", failures)).append('.');
            if (remaining > 0) {
                text.append(leftToRun(remaining));
            }
            return text.toString();
        }
        if (found == 0) {
            text.append("No references to ").append(key).append(" were found on ")
                    .append(server.name());
        } else {
            text.append("Found ").append(found)
                    .append(found == 1 ? " reference" : " references")
                    .append(" to ").append(key).append(" on ").append(server.name());
        }
        text.append(" (").append(searched)
                .append(searched == 1 ? " search on " : " searches on ")
                .append(searchedTypes)
                .append(searchedTypes == 1 ? " resource type" : " resource types").append(").");
        if (!failures.isEmpty()) {
            text.append(" Could not search ").append(String.join("; ", failures)).append('.');
        }
        if (remaining > 0) {
            text.append(leftToRun(remaining));
        }
        if (!morePages.isEmpty()) {
            text.append(" The server reported more results for ")
                    .append(String.join(", ", morePages)).append(" than the first page.");
        }
        return text.toString();
    }

    private static String leftToRun(int remaining) {
        return " " + remaining + (remaining == 1
                ? " planned search is left to run."
                : " planned searches are left to run.");
    }

    private static String whyNot(ReferenceSearchPlan.Reason reason, String type) {
        if (reason == null) {
            return "it has no search it can run for this resource";
        }
        return switch (reason) {
            case NO_TARGET_TYPE -> "the resource has no type";
            case NO_RESOURCE_TYPES -> "it did not list the resource types it supports";
            case NO_REFERENCE_SEARCH -> "it does not advertise search with a reference parameter to "
                    + type;
            case NONE -> "it has no search it can run for this resource";
        };
    }

    private static boolean isTarget(IBaseResource resource, String type, String id) {
        return type.equals(resource.fhirType()) && id != null && id.equals(idOf(resource));
    }

    private static String idOf(IBaseResource resource) {
        if (resource == null) {
            return "";
        }
        IIdType id = resource.getIdElement();
        if (id == null || !id.hasIdPart() || id.getIdPart() == null) {
            return "";
        }
        return id.getIdPart().trim();
    }
}
