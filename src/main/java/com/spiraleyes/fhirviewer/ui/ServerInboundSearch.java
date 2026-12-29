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
 * reads what the server advertises (through the shared cache when it can), plans one
 * search per resource type, and keeps only references that really point at the target.
 * When the server cannot do the search, the message says why in plain words. When a type
 * has more than one reference parameter, the message says that only one was searched.</p>
 */
final class ServerInboundSearch implements ReferenceIntegrityDialog.InboundSearch {

    /** How many results one search asks for. Larger results are reported, not fetched. */
    static final int PAGE_SIZE = 50;

    private final FhirService fhirService;
    private final FhirServerService serverService;
    private final FhirServerConfiguration server;
    private final IBaseResource target;
    private final ServerCapabilitiesCache capabilitiesCache;

    ServerInboundSearch(FhirService fhirService, FhirServerService serverService,
            FhirServerConfiguration server, IBaseResource target,
            ServerCapabilitiesCache capabilitiesCache) {
        this.fhirService = fhirService;
        this.serverService = serverService;
        this.server = server;
        this.target = target;
        this.capabilitiesCache = capabilitiesCache;
    }

    @Override
    public ReferenceIntegrityDialog.InboundResult search() {
        if (target == null || target.fhirType() == null || target.fhirType().isBlank()) {
            return new ReferenceIntegrityDialog.InboundResult(List.of(),
                    "This resource has no type, so " + server.name()
                            + " cannot be searched for references to it.");
        }
        String type = target.fhirType();
        String key = type + "/" + idOf(target);
        if (key.endsWith("/")) {
            return new ReferenceIntegrityDialog.InboundResult(List.of(),
                    "This " + type + " has no id, so " + server.name()
                            + " cannot be searched for references to it.");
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
                return new ReferenceIntegrityDialog.InboundResult(List.of(),
                        "Could not read what " + server.name() + " supports, so references to "
                                + key + " were not searched: " + ServerErrors.describe(failure));
            } catch (RuntimeException failure) {
                return new ReferenceIntegrityDialog.InboundResult(List.of(),
                        "Could not read what " + server.name() + " supports, so references to "
                                + key + " were not searched: " + ServerErrors.describe(failure));
            }
        }
        ReferenceSearchPlan.Plan plan = ReferenceSearchPlan.plan(
                FhirContextFactory.r4(), type, capabilities);
        if (!plan.canSearch()) {
            return new ReferenceIntegrityDialog.InboundResult(List.of(),
                    server.name() + " cannot search for references to " + key + ": "
                            + whyNot(plan.reason(), type) + ".");
        }
        List<Inbound> rows = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<String> failures = new ArrayList<>();
        List<String> morePages = new ArrayList<>();
        int searched = 0;
        for (ReferenceSearchPlan.Query query : plan.queries()) {
            // A raw criterion so the reference value is sent as written: HAPI's parameter
            // builder adds an :exact modifier, which is not defined for reference parameters.
            SearchRequest request = new SearchRequest(query.resourceType(),
                    List.of(SearchCriterion.raw(query.parameter() + "=" + key
                            + "&_count=" + PAGE_SIZE)), PAGE_SIZE);
            try {
                SearchResultPage page = serverService.search(server, request);
                searched++;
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
                failures.add(query.resourceType() + ": " + ServerErrors.describe(failure));
            } catch (RuntimeException failure) {
                failures.add(query.resourceType() + ": " + ServerErrors.describe(failure));
            }
        }
        return new ReferenceIntegrityDialog.InboundResult(rows,
                message(key, searched, rows.size(), failures, morePages, plan.skippedTypes(),
                        plan.partialTypes().size()));
    }

    private String message(String key, int searched, int found, List<String> failures,
            List<String> morePages, int skippedTypes, int partialTypes) {
        StringBuilder text = new StringBuilder();
        if (searched == 0 && !failures.isEmpty()) {
            text.append("Could not search ").append(server.name()).append(" for references to ")
                    .append(key).append(": ").append(String.join("; ", failures)).append('.');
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
        text.append(" (searched ").append(searched)
                .append(searched == 1 ? " resource type" : " resource types").append(").");
        if (!failures.isEmpty()) {
            text.append(" Could not search ").append(String.join("; ", failures)).append('.');
        }
        if (partialTypes > 0) {
            text.append(" Only one reference parameter was searched for ")
                    .append(partialTypes)
                    .append(partialTypes == 1 ? " resource type" : " resource types")
                    .append("; references through other reference parameters of ")
                    .append(partialTypes == 1 ? "that type were" : "those types were")
                    .append(" not searched.");
        }
        if (skippedTypes > 0) {
            text.append(' ').append(skippedTypes)
                    .append(skippedTypes == 1 ? " more resource type was"
                            : " more resource types were")
                    .append(" not searched.");
        }
        if (!morePages.isEmpty()) {
            text.append(" The server reported more results for ")
                    .append(String.join(", ", morePages)).append(" than the first page.");
        }
        return text.toString();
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
