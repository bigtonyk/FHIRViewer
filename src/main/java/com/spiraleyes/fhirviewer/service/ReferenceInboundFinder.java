package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.fhir.FhirModelAdapter;
import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;

/**
 * Finds references in the loaded data that point to one resource.
 *
 * <p>Pure: no UI, no network. For a Bundle, every other entry is a candidate. Each
 * candidate is checked with {@link ReferenceIntegrityChecker}, and the references whose
 * target is the resource are returned, with the entry that holds them.</p>
 */
public final class ReferenceInboundFinder {

    /**
     * One reference in the loaded data that points to the target resource.
     *
     * @param source      the resource that holds the reference
     * @param sourceEntry the Bundle entry that holds it, or {@code null} when there is none
     * @param sourceName  a readable name such as {@code Patient/p1}
     * @param path        tree path of the reference inside the source resource
     * @param target      the reference value as written
     */
    public record Inbound(IBaseResource source, BundleEntryInfo sourceEntry,
            String sourceName, String path, String target) {
    }

    private record Candidate(IBaseResource resource, BundleEntryInfo entry, String name) {
    }

    private final FhirModelAdapter adapter;
    private final ReferenceIntegrityChecker checker;

    /** Creates a finder on the model adapter for the application's FHIR version. */
    public ReferenceInboundFinder(FhirModelAdapter adapter) {
        this.adapter = adapter;
        this.checker = new ReferenceIntegrityChecker(adapter);
    }

    /**
     * Lists the references in the loaded data that point to {@code target}.
     *
     * <p>Only entries of a loaded Bundle are searched; a single loaded resource has no
     * other known resources to search. A missing or external reference is matched by its
     * type and id, or by the target entry's fullUrl when the reference uses one, because a
     * candidate checked on its own cannot resolve its Bundle neighbours.</p>
     *
     * @param root          the loaded resource, or the loaded Bundle
     * @param target        the resource to find references to
     * @param serverBaseUrl the base URL of the server the resource came from, or {@code null}
     * @return the inbound references, never {@code null}; possibly empty
     */
    public List<Inbound> find(IBaseResource root, IBaseResource target, String serverBaseUrl) {
        if (root == null || target == null || !"Bundle".equals(root.fhirType())) {
            return List.of();
        }
        String targetType = target.fhirType();
        String targetId = idOf(target);
        String targetFullUrl = fullUrlOf(root, target);
        List<Inbound> found = new ArrayList<>();
        for (Candidate candidate : candidates(root)) {
            if (candidate.resource() == target
                    || (targetType.equals(candidate.resource().fhirType())
                            && targetId != null && targetId.equals(idOf(candidate.resource())))) {
                continue;
            }
            for (Entry entry : checker.check(candidate.resource(), serverBaseUrl).entries()) {
                if (pointsTo(entry, targetType, targetId, targetFullUrl)) {
                    found.add(new Inbound(candidate.resource(), candidate.entry(),
                            candidate.name(), entry.path(), entry.target()));
                }
            }
        }
        return found;
    }

    /**
     * Lists the references inside one resource, for example a search result read from a
     * server, that point to {@code target} by type and id.
     *
     * <p>The returned rows have no Bundle entry, so opening them reads the source from
     * the server instead of showing a loaded entry.</p>
     *
     * @param source        the resource to check
     * @param target        the resource the references should point to
     * @param serverBaseUrl the base URL of the server the resource came from, or {@code null}
     * @return the inbound references, never {@code null}; possibly empty
     */
    public List<Inbound> findIn(IBaseResource source, IBaseResource target,
            String serverBaseUrl) {
        if (source == null || target == null) {
            return List.of();
        }
        String targetType = target.fhirType();
        String targetId = idOf(target);
        if (targetType == null || targetType.isBlank() || targetId == null) {
            return List.of();
        }
        if (source == target
                || (targetType.equals(source.fhirType()) && targetId.equals(idOf(source)))) {
            return List.of();
        }
        String name = source.fhirType() + "/" + idOf(source);
        List<Inbound> found = new ArrayList<>();
        for (Entry entry : checker.check(source, serverBaseUrl).entries()) {
            if (pointsTo(entry, targetType, targetId, null)) {
                found.add(new Inbound(source, null, name, entry.path(), entry.target()));
            }
        }
        return found;
    }

    private List<Candidate> candidates(IBaseResource root) {
        List<Candidate> candidates = new ArrayList<>();
        for (BundleEntryInfo entry
                : ReferenceTargetLookup.flatten(adapter, adapter.entriesOf(root))) {
            if (entry.hasResource()) {
                candidates.add(new Candidate(entry.resource(), entry, entry.displayName()));
            }
        }
        return candidates;
    }

    private String fullUrlOf(IBaseResource root, IBaseResource target) {
        for (BundleEntryInfo entry
                : ReferenceTargetLookup.flatten(adapter, adapter.entriesOf(root))) {
            if (entry.resource() == target) {
                return entry.fullUrl();
            }
        }
        return null;
    }

    private static boolean pointsTo(Entry entry, String targetType, String targetId,
            String targetFullUrl) {
        if (entry.targetType() != null && !entry.targetType().isBlank()
                && entry.targetId() != null && !entry.targetId().isBlank()) {
            return entry.targetType().equals(targetType) && entry.targetId().equals(targetId);
        }
        if (targetFullUrl != null && !targetFullUrl.isBlank() && entry.target() != null) {
            return targetFullUrl.trim().equals(entry.target().trim());
        }
        return false;
    }

    private static String idOf(IBaseResource resource) {
        if (resource == null) {
            return null;
        }
        IIdType id = resource.getIdElement();
        if (id == null || !id.hasIdPart()) {
            return null;
        }
        String part = id.getIdPart();
        if (part == null) {
            return null;
        }
        part = part.trim();
        while (part.startsWith("#")) {
            part = part.substring(1);
        }
        return part.isEmpty() ? null : part;
    }
}
