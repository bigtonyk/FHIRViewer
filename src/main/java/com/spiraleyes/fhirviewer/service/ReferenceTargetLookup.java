package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.fhir.ElementProperty;
import com.spiraleyes.fhirviewer.fhir.FhirModelAdapter;
import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

/**
 * Pure lookup for reference navigation: what a reference row can open and where its
 * target is in the loaded data.
 *
 * <p>No UI, no network. The UI uses this to decide whether a row offers an Open action
 * and to find the Bundle entry or contained resource to show.</p>
 */
public final class ReferenceTargetLookup {

    /** What opening a reference row can do. */
    public enum OpenKind {
        /** Show the matching entry of the loaded Bundle. */
        LOADED_BUNDLE_ENTRY,
        /** Select the contained resource in the resource tree. */
        CONTAINED,
        /** Read the target from the server the resource came from. */
        ON_SERVER,
        /** The row cannot open a target. */
        UNAVAILABLE
    }

    /**
     * What a reference row can open.
     *
     * @param kind        the action a row offers
     * @param reason      why the row cannot open, or {@code null} when it can open
     * @param bundleEntry the Bundle entry to show for {@link OpenKind#LOADED_BUNDLE_ENTRY}
     * @param targetType  resource type to read for {@link OpenKind#ON_SERVER}
     * @param targetId    resource id to read for {@link OpenKind#ON_SERVER}
     * @param containedId contained resource id for {@link OpenKind#CONTAINED}
     */
    public record OpenTarget(OpenKind kind, String reason, BundleEntryInfo bundleEntry,
            String targetType, String targetId, String containedId) {

        /** True when the row has a target that can be opened. */
        public boolean canOpen() {
            return kind != OpenKind.UNAVAILABLE;
        }
    }

    private static final Pattern SEGMENT = Pattern.compile("^([A-Za-z0-9]+)(?:\\[(\\d+)\\])?$");

    private final FhirModelAdapter adapter;

    /** Creates a lookup on the model adapter for the application's FHIR version. */
    public ReferenceTargetLookup(FhirModelAdapter adapter) {
        this.adapter = adapter;
    }

    /**
     * Decides what a reference row can open.
     *
     * @param root  the open resource, or the loaded Bundle
     * @param entry a reference found by {@link ReferenceIntegrityChecker}
     * @return the open target, never {@code null}
     */
    public OpenTarget openTarget(IBaseResource root, Entry entry) {
        return openTarget(root, root, entry);
    }

    /**
     * Decides what a reference row can open when the rows belong to a resource displayed
     * from inside the loaded data, for example one entry of a loaded Bundle. Entry paths
     * are walked from {@code displayed}, and targets are looked up in {@code root}.
     *
     * @param root      the loaded data that holds the targets, for example the Bundle
     * @param displayed the resource whose references were checked
     * @param entry     a reference found by {@link ReferenceIntegrityChecker}
     * @return the open target, never {@code null}
     */
    public OpenTarget openTarget(IBaseResource root, IBaseResource displayed, Entry entry) {
        if (entry == null) {
            return unavailable("No reference is selected.");
        }
        return switch (entry.status()) {
            case CONTAINED -> contained(entry.target());
            case FOUND_ON_SERVER -> onServer(entry);
            case RESOLVED -> resolved(root, displayed, entry);
            case MISSING -> unavailable("The target is not in the loaded data.");
            case EXTERNAL -> unavailable("The target is on another server.");
            case UNCHECKED -> unavailable("The server check failed for this target.");
        };
    }

    /**
     * The resource tree path of the contained resource a reference row points to, for
     * example {@code Patient.contained[0]}. Returns {@code null} when the loaded data has
     * no matching contained resource.
     *
     * @param root  the displayed resource that holds the entry paths
     * @param entry a reference found by {@link ReferenceIntegrityChecker}
     */
    public String containedTreePath(IBaseResource root, Entry entry) {
        if (root == null || entry == null) {
            return null;
        }
        Owner owner = ownerAt(root, entry.path());
        String wantedId = entry.status() == Status.CONTAINED
                ? bareContainedId(entry.target()) : null;
        String path = containedPathIn(owner.resource(), owner.path(), wantedId, entry);
        if (path != null) {
            return path;
        }
        if (owner.resource() != root && owner.resource() != null) {
            return containedPathIn(root, root.fhirType(), wantedId, entry);
        }
        return null;
    }

    /**
     * Finds a Bundle entry by fullUrl or by resource type and id, including entries of a
     * nested Bundle.
     *
     * @return the matching entry, or {@code null} when the Bundle has none
     */
    public BundleEntryInfo findBundleEntry(IBaseResource root, String targetType,
            String targetId, String fullUrl) {
        for (BundleEntryInfo candidate : flattenEntries(root)) {
            if (matchesFullUrl(candidate, fullUrl)) {
                return candidate;
            }
            if (matchesTypeId(candidate, targetType, targetId)) {
                return candidate;
            }
        }
        return null;
    }

    /** All entries of the Bundle, including entries of a nested Bundle. */
    public List<BundleEntryInfo> flattenEntries(IBaseResource root) {
        if (root == null) {
            return List.of();
        }
        return flatten(adapter, adapter.entriesOf(root));
    }

    /**
     * Flattens a list of Bundle entries and their nested entries. A Bundle entry that
     * holds another Bundle is opened so the nested entries are included too.
     */
    public static List<BundleEntryInfo> flatten(FhirModelAdapter adapter,
            List<BundleEntryInfo> entries) {
        List<BundleEntryInfo> all = new ArrayList<>();
        Map<IBaseResource, Boolean> visited = new IdentityHashMap<>();
        collect(adapter, entries, all, visited);
        return all;
    }

    private static void collect(FhirModelAdapter adapter, List<BundleEntryInfo> entries,
            List<BundleEntryInfo> all, Map<IBaseResource, Boolean> visited) {
        if (entries == null) {
            return;
        }
        for (BundleEntryInfo entry : entries) {
            all.add(entry);
            collect(adapter, entry.childEntries(), all, visited);
            IBaseResource resource = entry.resource();
            if (resource != null && "Bundle".equals(resource.fhirType())
                    && visited.put(resource, Boolean.TRUE) == null) {
                collect(adapter, adapter.entriesOf(resource), all, visited);
            }
        }
    }

    // ------------------------------------------------------------------
    // Open target rules
    // ------------------------------------------------------------------

    private OpenTarget contained(String target) {
        String containedId = target == null ? "" : target.trim();
        while (containedId.startsWith("#")) {
            containedId = containedId.substring(1);
        }
        if (containedId.isEmpty()) {
            return unavailable("The reference has no contained resource id.");
        }
        return new OpenTarget(OpenKind.CONTAINED, null, null, null, null, containedId);
    }

    private static OpenTarget onServer(Entry entry) {
        if (isBlank(entry.targetType()) || isBlank(entry.targetId())) {
            return unavailable("The target has no resource type and id to read from the server.");
        }
        return new OpenTarget(OpenKind.ON_SERVER, null, null, entry.targetType(),
                entry.targetId(), null);
    }

    private OpenTarget resolved(IBaseResource root, IBaseResource displayed, Entry entry) {
        IBaseResource owner = ownerOf(displayed, entry.path());
        String type = entry.targetType();
        String id = entry.targetId();
        if (isBlank(type) || isBlank(id)) {
            // Resolved by fullUrl: open the matching Bundle entry.
            BundleEntryInfo byFullUrl = findBundleEntry(root, null, null, entry.target());
            if (byFullUrl == null) {
                return unavailable("The target is not a Bundle entry that can be shown.");
            }
            return bundleTarget(byFullUrl);
        }
        if (isSelf(owner, type, id) || isSelf(displayed, type, id)) {
            return unavailable("The target is the open resource itself.");
        }
        if (containedTarget(owner, type, id) != null
                || (owner != displayed && containedTarget(displayed, type, id) != null)) {
            return new OpenTarget(OpenKind.CONTAINED, null, null, null, null, id);
        }
        BundleEntryInfo candidate = findBundleEntry(root, type, id, entry.target());
        if (candidate == null) {
            return unavailable("The target is not a Bundle entry that can be shown.");
        }
        return bundleTarget(candidate);
    }

    private static OpenTarget bundleTarget(BundleEntryInfo entry) {
        if (!entry.hasResource()) {
            return unavailable("The Bundle entry has no resource to show.");
        }
        return new OpenTarget(OpenKind.LOADED_BUNDLE_ENTRY, null, entry, null, null, null);
    }

    private static OpenTarget unavailable(String reason) {
        return new OpenTarget(OpenKind.UNAVAILABLE, reason, null, null, null, null);
    }

    // ------------------------------------------------------------------
    // Matching helpers
    // ------------------------------------------------------------------

    private static boolean matchesFullUrl(BundleEntryInfo entry, String fullUrl) {
        return !isBlank(fullUrl) && entry.fullUrl() != null
                && entry.fullUrl().trim().equals(fullUrl.trim());
    }

    private static boolean matchesTypeId(BundleEntryInfo entry, String type, String id) {
        if (isBlank(type) || isBlank(id)) {
            return false;
        }
        IBaseResource resource = entry.resource();
        if (resource != null && type.equals(resource.fhirType()) && id.equals(idOf(resource))) {
            return true;
        }
        return (type + "/" + id).equalsIgnoreCase(entry.displayName());
    }

    /** A resource that holds a reference, with its tree path. */
    private record Owner(IBaseResource resource, String path) {
    }

    /** The resource that holds the reference at the given tree path. */
    private IBaseResource ownerOf(IBaseResource root, String path) {
        return ownerAt(root, path).resource();
    }

    /** The resource that holds the reference at the given tree path, with its tree path. */
    private Owner ownerAt(IBaseResource root, String path) {
        if (root == null) {
            return new Owner(null, null);
        }
        String ownerPath = root.fhirType();
        String walkPath = ownerPath;
        IBaseResource owner = root;
        if (isBlank(path)) {
            return new Owner(owner, ownerPath);
        }
        String[] segments = path.split("\\.");
        IBase current = root;
        for (int position = 1; position < segments.length; position++) {
            Matcher matcher = SEGMENT.matcher(segments[position]);
            if (!matcher.matches()) {
                return new Owner(owner, ownerPath);
            }
            String name = matcher.group(1);
            int index = matcher.group(2) == null ? 0 : parseIndex(matcher.group(2));
            ElementProperty property = null;
            for (ElementProperty candidate : adapter.propertiesOf(current)) {
                if (name.equals(candidate.name())) {
                    property = candidate;
                    break;
                }
            }
            if (property == null || index < 0 || index >= property.values().size()) {
                return new Owner(owner, ownerPath);
            }
            IBase value = property.values().get(index);
            if (value == null) {
                return new Owner(owner, ownerPath);
            }
            current = value;
            walkPath = walkPath + "." + segments[position];
            if (value instanceof IBaseResource resource) {
                owner = resource;
                ownerPath = walkPath;
            }
        }
        return new Owner(owner, ownerPath);
    }

    /** The tree path of the contained resource that matches a reference row, or null. */
    private String containedPathIn(IBaseResource resource, String basePath, String wantedId,
            Entry entry) {
        if (resource == null || basePath == null) {
            return null;
        }
        for (ElementProperty property : adapter.propertiesOf(resource)) {
            if (!"contained".equals(property.name())) {
                continue;
            }
            List<IBase> values = property.values();
            for (int index = 0; index < values.size(); index++) {
                if (!(values.get(index) instanceof IBaseResource contained)) {
                    continue;
                }
                boolean matches = wantedId != null
                        ? wantedId.equals(idOf(contained))
                        : entry.targetType() != null && entry.targetId() != null
                                && entry.targetType().equals(contained.fhirType())
                                && entry.targetId().equals(idOf(contained));
                if (matches) {
                    return basePath + ".contained[" + index + "]";
                }
            }
        }
        return null;
    }

    private static String bareContainedId(String target) {
        if (target == null) {
            return null;
        }
        String id = target.trim();
        while (id.startsWith("#")) {
            id = id.substring(1);
        }
        return id.isEmpty() ? null : id;
    }

    private static int parseIndex(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private IBaseResource containedTarget(IBaseResource owner, String type, String id) {
        if (owner == null) {
            return null;
        }
        for (ElementProperty property : adapter.propertiesOf(owner)) {
            if (!"contained".equals(property.name())) {
                continue;
            }
            for (IBase value : property.values()) {
                if (value instanceof IBaseResource resource
                        && type.equals(resource.fhirType()) && id.equals(idOf(resource))) {
                    return resource;
                }
            }
        }
        return null;
    }

    private static boolean isSelf(IBaseResource resource, String type, String id) {
        return resource != null && type.equals(resource.fhirType())
                && id.equals(idOf(resource));
    }

    private static String idOf(IBaseResource resource) {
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

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
