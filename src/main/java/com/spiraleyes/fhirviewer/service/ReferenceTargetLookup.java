package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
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
     * @param kind          the action a row offers
     * @param reason        why the row cannot open, or {@code null} when it can open
     * @param bundleEntry   the Bundle entry to show for {@link OpenKind#LOADED_BUNDLE_ENTRY}
     * @param targetType    resource type to read for {@link OpenKind#ON_SERVER}
     * @param targetId      resource id to read for {@link OpenKind#ON_SERVER}
     * @param containedId   contained resource id for {@link OpenKind#CONTAINED}
     * @param serverBaseUrl the configured server for an external target, or {@code null}
     *                      when the target belongs to the open resource's own server
     */
    public record OpenTarget(OpenKind kind, String reason, BundleEntryInfo bundleEntry,
            String targetType, String targetId, String containedId, String serverBaseUrl) {

        /** A target without a separate server, for example a Bundle entry or a contained node. */
        public OpenTarget(OpenKind kind, String reason, BundleEntryInfo bundleEntry,
                String targetType, String targetId, String containedId) {
            this(kind, reason, bundleEntry, targetType, targetId, containedId, null);
        }

        /** True when the row has a target that can be opened. */
        public boolean canOpen() {
            return kind != OpenKind.UNAVAILABLE;
        }
    }

    /**
     * An absolute reference that points into a configured server, split into the server
     * base URL and the resource type and id to read.
     */
    private record ExternalTarget(String serverBaseUrl, String targetType, String targetId) {
    }

    private static final Pattern SEGMENT = Pattern.compile("^([A-Za-z0-9]+)(?:\\[(\\d+)\\])?$");
    private static final Pattern RESOURCE_TYPE = Pattern.compile("^[A-Z][A-Za-z0-9]*$");
    private static final Pattern RESOURCE_ID = Pattern.compile("^[A-Za-z0-9.-]{1,64}$");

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
        return openTarget(root, displayed, entry, List.of());
    }

    /**
     * Decides what a reference row can open when the rows belong to a resource displayed
     * from inside the loaded data, for example one entry of a loaded Bundle. Entry paths
     * are walked from {@code displayed}, and targets are looked up in {@code root}. An
     * external reference can open when its target belongs to one of the configured server
     * base URLs.
     *
     * @param root           the loaded data that holds the targets, for example the Bundle
     * @param displayed      the resource whose references were checked
     * @param entry          a reference found by {@link ReferenceIntegrityChecker}
     * @param serverBaseUrls base URLs of the configured servers
     * @return the open target, never {@code null}
     */
    public OpenTarget openTarget(IBaseResource root, IBaseResource displayed, Entry entry,
            List<String> serverBaseUrls) {
        if (entry == null) {
            return unavailable("No reference is selected.");
        }
        return switch (entry.status()) {
            case CONTAINED -> contained(entry.target());
            case FOUND_ON_SERVER -> onServer(entry);
            case RESOLVED -> resolved(root, displayed, entry);
            case MISSING -> unavailable("The target is not in the loaded data.");
            case EXTERNAL -> external(entry, serverBaseUrls);
            case UNCHECKED -> unavailable("The server check failed for this target.");
        };
    }

    /**
     * Decides what a server target can open on a server the user picked, when no
     * configured server base URL matches the reference. For an entry with a known target
     * type and id, those are used. Otherwise the last two path segments of an absolute
     * reference URL name the resource; a trailing {@code /_history/<version>} is ignored.
     *
     * @param entry         a reference found by {@link ReferenceIntegrityChecker}
     * @param serverBaseUrl base URL of the server the user picked
     * @return an {@link OpenKind#ON_SERVER} target with that server base, or an
     *         unavailable target when the reference names no resource
     */
    public OpenTarget openTargetOnServer(Entry entry, String serverBaseUrl) {
        if (entry == null || isBlank(serverBaseUrl)) {
            return unavailable("No server is selected.");
        }
        String base = serverBaseUrl.trim();
        if (!isBlank(entry.targetType()) && !isBlank(entry.targetId())) {
            return new OpenTarget(OpenKind.ON_SERVER, null, null, entry.targetType(),
                    entry.targetId(), null, base);
        }
        ExternalTarget parsed = externalFromUrl(entry.target(), base);
        if (parsed == null) {
            return unavailable(
                    "The reference does not name a resource that can be read from a server.");
        }
        return new OpenTarget(OpenKind.ON_SERVER, null, null, parsed.targetType(),
                parsed.targetId(), null, parsed.serverBaseUrl());
    }

    /**
     * Reads the resource type and id from the last two path segments of an absolute
     * reference URL. A trailing {@code /_history/<version>} is skipped, and the type must
     * start with a capital letter so a server base path alone is not taken for a resource.
     */
    private static ExternalTarget externalFromUrl(String target, String serverBaseUrl) {
        UrlParts parts = parseUrl(target);
        if (parts == null) {
            return null;
        }
        String path = parts.path();
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        String[] segments = path.split("/");
        int end = segments.length;
        if (end >= 2 && "_history".equals(segments[end - 2])) {
            end -= 2;
        }
        if (end < 2) {
            return null;
        }
        String type = segments[end - 2];
        String id = segments[end - 1];
        if (!RESOURCE_TYPE.matcher(type).matches() || !RESOURCE_ID.matcher(id).matches()) {
            return null;
        }
        return new ExternalTarget(serverBaseUrl, type, id);
    }

    /**
     * Matches an absolute reference target against the configured server base URLs and
     * reads the resource type and id from the target. The longest matching base URL wins.
     * The scheme and host ignore case, default ports ({@code :80} for http, {@code :443}
     * for https) are ignored, and a trailing slash on the target URL is ignored. A trailing
     * {@code /_history/<version>} is ignored too, so the logical resource opens. The path
     * itself stays case-sensitive.
     *
     * @param target         the reference value, for example
     *                       {@code http://other.example.org/fhir/Encounter/e1}
     * @param serverBaseUrls base URLs of the configured servers
     * @return the matching server and target, or {@code null} when no configured server
     *         fits or the target names no resource
     */
    private ExternalTarget matchExternal(String target, List<String> serverBaseUrls) {
        if (isBlank(target) || serverBaseUrls == null) {
            return null;
        }
        UrlParts wanted = parseUrl(target);
        if (wanted == null) {
            return null;
        }
        ExternalTarget best = null;
        int bestLength = -1;
        for (String candidate : serverBaseUrls) {
            if (isBlank(candidate)) {
                continue;
            }
            String base = stripTrailingSlash(candidate.trim());
            UrlParts baseParts = parseUrl(base);
            if (baseParts == null || !baseParts.scheme().equals(wanted.scheme())
                    || !baseParts.authority().equals(wanted.authority())) {
                continue;
            }
            String relative;
            if (baseParts.path().isEmpty()) {
                relative = wanted.path();
            } else if (wanted.path().startsWith(baseParts.path() + "/")) {
                relative = wanted.path().substring(baseParts.path().length() + 1);
            } else {
                continue;
            }
            if (baseParts.path().length() <= bestLength) {
                continue;
            }
            ExternalTarget parsed = externalFrom(base, relative);
            if (parsed != null) {
                best = parsed;
                bestLength = baseParts.path().length();
            }
        }
        return best;
    }

    /** A URL split into its parts, already normalized for matching. */
    private record UrlParts(String scheme, String authority, String path) {
    }

    /**
     * Reads scheme, authority and path. The scheme and host are lower case, a default port
     * is dropped, and the query, fragment and trailing slashes are removed.
     */
    private static UrlParts parseUrl(String value) {
        String text = value.trim();
        int schemeEnd = text.indexOf("://");
        if (schemeEnd <= 0) {
            return null;
        }
        String scheme = text.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        String rest = text.substring(schemeEnd + 3);
        int end = rest.length();
        int query = rest.indexOf('?');
        int fragment = rest.indexOf('#');
        if (query >= 0 && query < end) {
            end = query;
        }
        if (fragment >= 0 && fragment < end) {
            end = fragment;
        }
        rest = rest.substring(0, end);
        int slash = rest.indexOf('/');
        String authority = normalizeAuthority(scheme,
                slash < 0 ? rest : rest.substring(0, slash));
        if (authority.isEmpty()) {
            return null;
        }
        String path = slash < 0 ? "" : rest.substring(slash);
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return new UrlParts(scheme, authority, path);
    }

    /** Lower-case host and port, with a default port for the scheme dropped. */
    private static String normalizeAuthority(String scheme, String authority) {
        String lower = authority.toLowerCase(Locale.ROOT);
        int colon = lower.lastIndexOf(':');
        if (colon < 0 || lower.indexOf(']') > colon) {
            return lower;
        }
        String host = lower.substring(0, colon);
        String port = lower.substring(colon + 1);
        boolean defaultPort = ("http".equals(scheme) && "80".equals(port))
                || ("https".equals(scheme) && "443".equals(port));
        return defaultPort ? host : lower;
    }

    private OpenTarget external(Entry entry, List<String> serverBaseUrls) {
        ExternalTarget match = matchExternal(entry.target(), serverBaseUrls);
        if (match == null) {
            return unavailable("The target is on another server.");
        }
        return new OpenTarget(OpenKind.ON_SERVER, null, null, match.targetType(),
                match.targetId(), null, match.serverBaseUrl());
    }

    private static ExternalTarget externalFrom(String base, String relative) {
        String[] segments = relative.split("/");
        if (segments.length != 2 && segments.length != 4) {
            return null;
        }
        if (segments.length == 4
                && (!"_history".equals(segments[2]) || isBlank(segments[3]))) {
            return null;
        }
        if (isBlank(segments[0]) || isBlank(segments[1])) {
            return null;
        }
        return new ExternalTarget(base, segments[0], segments[1]);
    }

    private static String stripTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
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
