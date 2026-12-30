package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.fhir.ElementProperty;
import com.spiraleyes.fhirviewer.fhir.FhirModelAdapter;
import com.spiraleyes.fhirviewer.model.BundleEntryInfo;

/**
 * Checks every {@code Reference} in a resource or Bundle against the loaded data and the
 * server the resource came from.
 *
 * <p>Pure: no UI, no network. The checker walks the resource model with the same paths the
 * resource tree uses, so a result can be selected in the tree. It reports each reference
 * as resolved in the loaded data, contained in the same resource, pointing to another
 * server, or missing. A missing reference can be checked on the server by the caller; the
 * result of that check is applied with {@link Entry#withStatus}.</p>
 *
 * <p>Rules:</p>
 * <ul>
 *   <li>{@code #id} resolves when a contained resource with that id is in scope.</li>
 *   <li>{@code urn:...} resolves when a Bundle entry has that {@code fullUrl}.</li>
 *   <li>An absolute URL on the same server base resolves against the loaded data like a
 *       relative {@code Type/id}; one on another server is reported as external.</li>
 *   <li>{@code Type/id} resolves when a resource with that type and id is in the loaded
 *       data, including inside a Bundle.</li>
 * </ul>
 */
public final class ReferenceIntegrityChecker {

    private static final Pattern TYPE_ID = Pattern.compile(
            "^([A-Za-z][A-Za-z0-9]*)/([A-Za-z0-9\\-.]{1,64})(?:/_history/[^/?#]+)?$");

    /** What a reference points to, relative to the loaded data and the current server. */
    public enum Status {
        /** The target resource is in the loaded data. */
        RESOLVED("In loaded data"),
        /** The target is a contained resource in the same resource. */
        CONTAINED("Contained"),
        /** The target is not loaded but the server returned it. */
        FOUND_ON_SERVER("On server"),
        /** The target is not in the loaded data, and the server does not have it either. */
        MISSING("Missing"),
        /** The target points to a server other than the current one, so it was not checked. */
        EXTERNAL("Another server"),
        /** The server check failed for a reason other than a missing resource. */
        UNCHECKED("Not checked");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        /** Short text shown in the status column. */
        public String label() {
            return label;
        }
    }

    /**
     * One reference found in the resource.
     *
     * @param path       tree path of the Reference element
     * @param target     the reference value, for example {@code Patient/123}
     * @param status     where the target was found, or that it is missing
     * @param detail     one readable line explaining the status
     * @param targetType resource type to read on the server, or {@code null} when not checkable
     * @param targetId   resource id to read on the server, or {@code null} when not checkable
     */
    public record Entry(String path, String target, Status status, String detail,
            String targetType, String targetId) {

        /** True when the reference needs attention: missing, external or not checked. */
        public boolean isProblem() {
            return status == Status.MISSING || status == Status.EXTERNAL
                    || status == Status.UNCHECKED;
        }

        /** True when a server read can decide whether the target exists. */
        public boolean canCheckOnServer() {
            return (status == Status.MISSING || status == Status.UNCHECKED)
                    && targetType != null && !targetType.isBlank()
                    && targetId != null && !targetId.isBlank();
        }

        /** A copy of this entry with a new status and detail. */
        public Entry withStatus(Status newStatus, String newDetail) {
            return new Entry(path, target, newStatus, newDetail, targetType, targetId);
        }
    }

    /** All references found in one resource, in the order they appear in the model. */
    public record Report(List<Entry> entries) {

        public Report {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }

        /** How many entries have the given status. */
        public long count(Status status) {
            return entries.stream().filter(entry -> entry.status() == status).count();
        }

        /** True when any reference is missing, external or not checked. */
        public boolean hasProblems() {
            return entries.stream().anyMatch(Entry::isProblem);
        }

        /** One line with the total and the count for each status that occurs. */
        public String summary() {
            if (entries.isEmpty()) {
                return "No references found in the open resource.";
            }
            List<String> parts = new ArrayList<>();
            addCount(parts, Status.RESOLVED);
            addCount(parts, Status.CONTAINED);
            addCount(parts, Status.FOUND_ON_SERVER);
            addCount(parts, Status.MISSING);
            addCount(parts, Status.EXTERNAL);
            addCount(parts, Status.UNCHECKED);
            return entries.size() + (entries.size() == 1 ? " reference: " : " references: ")
                    + String.join(", ", parts) + ".";
        }

        private void addCount(List<String> parts, Status status) {
            long count = count(status);
            if (count > 0) {
                parts.add(count + " " + status.label().toLowerCase());
            }
        }
    }

    private final FhirModelAdapter adapter;

    /** Creates a checker on the model adapter for the application's FHIR version. */
    public ReferenceIntegrityChecker(FhirModelAdapter adapter) {
        this.adapter = adapter;
    }

    /**
     * Finds every reference in the resource.
     *
     * @param resource       the open resource, or the whole loaded Bundle
     * @param serverBaseUrl  the base URL of the server the resource came from, or {@code null}
     *                       when it did not come from a server
     * @return the report, never {@code null}
     */
    public Report check(IBaseResource resource, String serverBaseUrl) {
        return checkInContext(resource, resource, serverBaseUrl);
    }

    /**
     * Finds every reference in one resource and resolves its targets against a larger
     * loaded resource that holds them, for example the Bundle an entry belongs to. The
     * reported paths stay relative to {@code resource}.
     *
     * @param context        the loaded data that holds the targets, for example the Bundle
     * @param resource       the resource to check
     * @param serverBaseUrl  the base URL of the server the resource came from, or {@code null}
     *                       when it did not come from a server
     * @return the report, never {@code null}
     */
    public Report checkInContext(IBaseResource context, IBaseResource resource,
            String serverBaseUrl) {
        if (context == null || resource == null) {
            throw new IllegalArgumentException("A resource is required to check references.");
        }
        Index index = new Index();
        indexElement(context, index);
        List<Entry> entries = new ArrayList<>();
        collect(resource, resource.fhirType(), new ArrayList<>(), index, entries,
                normalizeBase(serverBaseUrl));
        return new Report(entries);
    }

    // ------------------------------------------------------------------
    // Index of the loaded data
    // ------------------------------------------------------------------

    private static final class Index {
        private final Set<String> loadedKeys = new LinkedHashSet<>();
        private final Set<String> fullUrls = new LinkedHashSet<>();
        private final Map<IBaseResource, Set<String>> containedIds = new IdentityHashMap<>();
        private final Map<IBase, List<ElementProperty>> properties = new IdentityHashMap<>();

        private List<ElementProperty> propertiesOf(FhirModelAdapter adapter, IBase element) {
            return properties.computeIfAbsent(element, key -> adapter.propertiesOf(key));
        }
    }

    private void indexElement(IBase element, Index index) {
        if (element instanceof IBaseResource resource) {
            String type = resource.fhirType();
            String id = idOf(resource);
            if (type != null && !type.isBlank() && id != null) {
                index.loadedKeys.add(type + "/" + id);
            }
            if ("Bundle".equals(type)) {
                for (BundleEntryInfo entry : adapter.entriesOf(resource)) {
                    if (entry.fullUrl() != null && !entry.fullUrl().isBlank()) {
                        index.fullUrls.add(entry.fullUrl().trim());
                    }
                }
            }
            Set<String> contained = new LinkedHashSet<>();
            for (ElementProperty property : index.propertiesOf(adapter, resource)) {
                if (!"contained".equals(property.name())) {
                    continue;
                }
                for (IBase value : property.values()) {
                    if (value instanceof IBaseResource containedResource) {
                        String containedId = idOf(containedResource);
                        if (containedId != null) {
                            contained.add(containedId);
                        }
                    }
                }
            }
            index.containedIds.put(resource, contained);
        }
        for (ElementProperty property : index.propertiesOf(adapter, element)) {
            for (IBase value : property.values()) {
                if (value != null) {
                    indexElement(value, index);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Walk and classify
    // ------------------------------------------------------------------

    private void collect(IBase element, String path, List<IBaseResource> resourceStack,
            Index index, Collection<Entry> entries, String baseUrl) {
        boolean isResource = element instanceof IBaseResource;
        if (isResource) {
            resourceStack.add((IBaseResource) element);
        }
        for (ElementProperty property : index.propertiesOf(adapter, element)) {
            List<IBase> values = property.values();
            if (values.isEmpty()) {
                continue;
            }
            boolean repeating = property.isRepeating() || values.size() > 1;
            String propertyPath = path + "." + property.name();
            for (int position = 0; position < values.size(); position++) {
                IBase value = values.get(position);
                if (value == null) {
                    continue;
                }
                String childPath = repeating
                        ? propertyPath + "[" + position + "]"
                        : propertyPath;
                if (value instanceof IBaseReference reference) {
                    String target = referenceValue(reference);
                    if (target != null) {
                        entries.add(classify(childPath, target, resourceStack, index, baseUrl));
                    }
                }
                collect(value, childPath, resourceStack, index, entries, baseUrl);
            }
        }
        if (isResource) {
            resourceStack.remove(resourceStack.size() - 1);
        }
    }

    private Entry classify(String path, String target, List<IBaseResource> resourceStack,
            Index index, String baseUrl) {
        if (target.startsWith("#")) {
            return classifyContained(path, target, resourceStack, index);
        }
        if (index.fullUrls.contains(target)) {
            return new Entry(path, target, Status.RESOLVED,
                    "Found in the loaded data by fullUrl.", null, null);
        }
        if (target.startsWith("urn:")) {
            if (index.fullUrls.contains(target)) {
                return new Entry(path, target, Status.RESOLVED,
                        "Found in the loaded data by fullUrl.", null, null);
            }
            return new Entry(path, target, Status.MISSING,
                    "The loaded data has no entry with this fullUrl.", null, null);
        }
        if (target.startsWith("http://") || target.startsWith("https://")) {
            return classifyAbsolute(path, target, index, baseUrl);
        }
        if (target.contains(":")) {
            return new Entry(path, target, Status.MISSING,
                    "The reference is not a Type/id value that can be checked.",
                    null, null);
        }
        return classifyTypeId(path, target, index);
    }

    private Entry classifyContained(String path, String target, List<IBaseResource> resourceStack,
            Index index) {
        String containedId = target.substring(1).trim();
        if (containedId.isEmpty()) {
            return new Entry(path, target, Status.MISSING,
                    "The reference has no contained resource id.", null, null);
        }
        for (IBaseResource resource : resourceStack) {
            Set<String> ids = index.containedIds.get(resource);
            if (ids != null && ids.contains(containedId)) {
                return new Entry(path, target, Status.CONTAINED,
                        "Contained resource #" + containedId + " is in this resource.",
                        null, null);
            }
        }
        return new Entry(path, target, Status.MISSING,
                "Contained resource #" + containedId + " is not in this resource.",
                null, null);
    }

    private Entry classifyAbsolute(String path, String target, Index index, String baseUrl) {
        if (baseUrl == null || !isUnderBase(target, baseUrl)) {
            String origin = originOf(target);
            return new Entry(path, target, Status.EXTERNAL,
                    "Points to another server (" + origin + "), so it was not checked.",
                    null, null);
        }
        String relative = target.substring(baseUrl.length());
        while (relative.startsWith("/")) {
            relative = relative.substring(1);
        }
        return classifyTypeId(path, relative, index);
    }

    private Entry classifyTypeId(String path, String value, Index index) {
        Matcher matcher = TYPE_ID.matcher(value);
        if (!matcher.matches()) {
            return new Entry(path, value, Status.MISSING,
                    "The reference is not a Type/id value that can be checked.",
                    null, null);
        }
        String type = matcher.group(1);
        String id = matcher.group(2);
        String key = type + "/" + id;
        if (index.loadedKeys.contains(key)) {
            return new Entry(path, value, Status.RESOLVED,
                    "Found in the loaded data.", type, id);
        }
        return new Entry(path, value, Status.MISSING,
                "Not in the loaded data.", type, id);
    }

    // ------------------------------------------------------------------
    // Parsing helpers
    // ------------------------------------------------------------------

    /** The reference target as written, or {@code null} when the reference has none. */
    private static String referenceValue(IBaseReference reference) {
        IIdType element = reference.getReferenceElement();
        String value = element == null ? null : element.getValue();
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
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

    private static String normalizeBase(String baseUrl) {
        if (baseUrl == null) {
            return null;
        }
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.isEmpty() ? null : base;
    }

    private static boolean isUnderBase(String target, String baseUrl) {
        return target.equals(baseUrl)
                || (target.startsWith(baseUrl) && target.charAt(baseUrl.length()) == '/');
    }

    private static String originOf(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return url;
        }
        int pathStart = url.indexOf('/', scheme + 3);
        return pathStart < 0 ? url : url.substring(0, pathStart);
    }
}
