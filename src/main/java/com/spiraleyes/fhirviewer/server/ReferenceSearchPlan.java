package com.spiraleyes.fhirviewer.server;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.RuntimeResourceDefinition;
import ca.uhn.fhir.context.RuntimeSearchParam;
import ca.uhn.fhir.rest.api.RestSearchParameterTypeEnum;

/**
 * Plans the server searches that find resources referring to one resource.
 *
 * <p>Pure: no UI, no network. The plan is built from two inputs: the reference search
 * parameters the FHIR specification defines for the target's type (read from the HAPI
 * metadata), and what the server's CapabilityStatement advertises. A resource type is
 * searched only when the server advertises search for it and has a reference parameter
 * whose target includes the open resource's type.</p>
 *
 * <p>One query is planned per resource type, using the most specific reference parameter
 * (one that points only at the target's type, such as {@code patient} for a Patient, is
 * preferred over a broad one such as {@code subject}). A type with more than one usable
 * reference parameter is listed in {@link Plan#partialTypes()}, so the caller can say that
 * references through the other parameters were not searched. The number of queries is
 * capped so one click cannot send an unbounded set of requests, and the plan reports how
 * many resource types were left out for that reason.</p>
 */
public final class ReferenceSearchPlan {

    /** The most resource types one server lookup searches. */
    public static final int MAX_QUERIES = 25;

    /** Why a plan has no queries: the server cannot do this search. */
    public enum Reason {
        /** At least one query can run. */
        NONE,
        /** The open resource has no resource type. */
        NO_TARGET_TYPE,
        /** The server listed no resource types it supports. */
        NO_RESOURCE_TYPES,
        /** No advertised resource type has search and a reference parameter to the target. */
        NO_REFERENCE_SEARCH
    }

    /** One search to run: a resource type and the reference parameter to query. */
    public record Query(String resourceType, String parameter) {
    }

    /**
     * What can be searched.
     *
     * @param queries      the searches to run, in server order; never {@code null}
     * @param reason       why the plan is empty, or {@link Reason#NONE} when it has queries
     * @param skippedTypes how many more resource types had a usable query but were left
     *                     out because of {@link #MAX_QUERIES}
     * @param partialTypes the searched resource types that have another usable reference
     *                     parameter which this plan does not query; never {@code null}
     */
    public record Plan(List<Query> queries, Reason reason, int skippedTypes,
            List<String> partialTypes) {

        /** True when at least one search can run. */
        public boolean canSearch() {
            return reason == Reason.NONE && !queries.isEmpty();
        }
    }

    private ReferenceSearchPlan() {
    }

    /** Plans the searches for references to {@code targetType} on a server. */
    public static Plan plan(FhirContext context, String targetType,
            ServerCapabilities capabilities) {
        String target = targetType == null ? "" : targetType.trim();
        if (target.isEmpty()) {
            return new Plan(List.of(), Reason.NO_TARGET_TYPE, 0, List.of());
        }
        if (capabilities == null || capabilities.resourceTypes().isEmpty()) {
            return new Plan(List.of(), Reason.NO_RESOURCE_TYPES, 0, List.of());
        }
        if (context == null) {
            return new Plan(List.of(), Reason.NO_REFERENCE_SEARCH, 0, List.of());
        }
        List<Query> candidates = new ArrayList<>();
        List<String> partialTypes = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        for (String listed : capabilities.resourceTypes()) {
            String resourceType = listed == null ? "" : listed.trim();
            if (resourceType.isEmpty() || !visited.add(resourceType)
                    || !capabilities.supports(resourceType, ServerInteraction.SEARCH)) {
                continue;
            }
            RuntimeResourceDefinition definition;
            try {
                definition = context.getResourceDefinition(resourceType);
            } catch (RuntimeException unknownType) {
                // A type this FHIR version does not define cannot have its parameters read.
                continue;
            }
            List<String> advertised = capabilities.resource(resourceType)
                    .map(ServerResourceCapabilities::searchParameters)
                    .orElse(List.of());
            RuntimeSearchParam best = null;
            int usable = 0;
            for (RuntimeSearchParam parameter : definition.getSearchParams()) {
                if (parameter.getParamType() != RestSearchParameterTypeEnum.REFERENCE) {
                    continue;
                }
                String name = parameter.getName();
                if (name == null || name.isBlank() || name.startsWith("_")) {
                    continue;
                }
                if (!referencesTarget(parameter.getTargets(), target)) {
                    continue;
                }
                if (!advertised.isEmpty() && !listed(advertised, name)) {
                    continue;
                }
                usable++;
                if (best == null || better(parameter, best, target)) {
                    best = parameter;
                }
            }
            if (best != null) {
                candidates.add(new Query(resourceType, best.getName()));
                if (usable > 1) {
                    partialTypes.add(resourceType);
                }
            }
        }
        if (candidates.isEmpty()) {
            return new Plan(List.of(), Reason.NO_REFERENCE_SEARCH, 0, List.of());
        }
        int kept = Math.min(candidates.size(), MAX_QUERIES);
        List<String> keptPartial = partialTypes.stream()
                .filter(type -> candidates.subList(0, kept).stream()
                        .anyMatch(query -> query.resourceType().equals(type)))
                .toList();
        return new Plan(List.copyOf(candidates.subList(0, kept)), Reason.NONE,
                candidates.size() - kept, keptPartial);
    }

    /** True when the parameter's targets can hold the target type. */
    private static boolean referencesTarget(Set<String> targets, String targetType) {
        if (targets == null || targets.isEmpty()) {
            return false;
        }
        return targets.contains(targetType) || targets.contains("Resource")
                || targets.contains("DomainResource") || targets.contains("Any");
    }

    /** True when the server listed this parameter, ignoring any modifier suffix. */
    private static boolean listed(List<String> advertised, String name) {
        String wanted = name.trim().toLowerCase(Locale.ROOT);
        for (String parameter : advertised) {
            if (parameter == null || parameter.isBlank()) {
                continue;
            }
            String trimmed = parameter.trim();
            int colon = trimmed.indexOf(':');
            String head = (colon < 0 ? trimmed : trimmed.substring(0, colon)).toLowerCase(Locale.ROOT);
            if (head.equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code candidate} is a better single parameter than {@code current}. */
    private static boolean better(RuntimeSearchParam candidate, RuntimeSearchParam current,
            String targetType) {
        boolean candidateExact = candidate.getTargets().contains(targetType);
        boolean currentExact = current.getTargets().contains(targetType);
        if (candidateExact != currentExact) {
            return candidateExact;
        }
        int candidateCount = candidate.getTargets().size();
        int currentCount = current.getTargets().size();
        if (candidateCount != currentCount) {
            return candidateCount < currentCount;
        }
        return candidate.getName().compareToIgnoreCase(current.getName()) < 0;
    }
}
