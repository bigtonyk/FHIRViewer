package com.spiraleyes.fhirviewer.service;

import java.nio.file.Path;
import java.util.List;

import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import com.spiraleyes.fhirviewer.fhir.FhirContextFactory;
import com.spiraleyes.fhirviewer.fhir.FhirModelAdapter;
import com.spiraleyes.fhirviewer.fhir.ResourceParser;
import com.spiraleyes.fhirviewer.fhir.ResourceSerializer;
import com.spiraleyes.fhirviewer.fhir.ResourceTreeBuilder;
import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ResourceFormat;
import com.spiraleyes.fhirviewer.model.ResourceNode;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.pretty.PrettyDocument;
import com.spiraleyes.fhirviewer.pretty.PrettyModelBuilder;

import ca.uhn.fhir.context.FhirContext;

/**
 * The application/service layer: coordinates loading, tree building, serialization
 * and validation.
 *
 * <p>The UI talks to this class and never directly to HAPI FHIR, keeping FHIR
 * processing out of the JavaFX event handlers.</p>
 */
public class FhirService {

    /** The sample resources that ship with the application. */
    public static final String SAMPLE_PATIENT = "/samples/patient-example.json";
    public static final String SAMPLE_BUNDLE = "/samples/bundle-example.json";

    private final FhirModelAdapter modelAdapter;
    private final ResourceSerializer serializer;
    private final ResourceLoader loader;
    private final ResourceTreeBuilder treeBuilder;
    private final PrettyModelBuilder prettyBuilder;
    private final ValidationService validationService;
    private final FHIRPathService fhirPathService;
    private final ReferenceIntegrityChecker referenceChecker;
    private final ReferenceTargetLookup referenceTargetLookup;
    private final ReferenceInboundFinder referenceInboundFinder;
    private final ReferenceBundleIssueFinder referenceBundleIssueFinder;

    /** Creates a service for the default (R4) FHIR version. */
    public FhirService() {
        this(FhirContextFactory.r4(), FhirContextFactory.r4ModelAdapter());
    }

    /**
     * Creates a service for a specific context and model adapter. Kept public so a
     * future FHIR version can be wired in without changing this class.
     */
    public FhirService(FhirContext context, FhirModelAdapter modelAdapter) {
        this.modelAdapter = modelAdapter;
        this.serializer = new ResourceSerializer(context);
        this.loader = new ResourceLoader(new ResourceParser(context));
        this.treeBuilder = new ResourceTreeBuilder(modelAdapter);
        this.prettyBuilder = new PrettyModelBuilder(modelAdapter);
        this.validationService = new ValidationService(context);
        this.fhirPathService = new FHIRPathService(context);
        this.referenceChecker = new ReferenceIntegrityChecker(modelAdapter);
        this.referenceTargetLookup = new ReferenceTargetLookup(modelAdapter);
        this.referenceInboundFinder = new ReferenceInboundFinder(modelAdapter);
        this.referenceBundleIssueFinder = new ReferenceBundleIssueFinder(referenceChecker);
    }

    /** Opens a resource file from disk. */
    public LoadedResource openFile(Path path) {
        return loader.loadFile(path);
    }

    /** Opens a sample resource bundled with the application. */
    public LoadedResource openSample(String classpathResource) {
        return loader.loadClasspathResource(classpathResource);
    }

    /** Opens a resource held in memory, for example pasted text. */
    public LoadedResource openText(String text, String sourceName) {
        return loader.loadText(text, sourceName);
    }

    /**
     * Builds the resource tree for a loaded resource.
     *
     * @param includeUnpopulated when {@code true} elements that are defined but empty
     *                           are included, which is useful when inspecting the
     *                           structure of a resource
     */
    public ResourceNode buildTree(LoadedResource loaded, boolean includeUnpopulated) {
        IBaseResource resource = loaded.getResource();
        return treeBuilder.build(resource, resource.fhirType(), loaded.getResourceId(), includeUnpopulated);
    }

    /** Builds the resource tree for one Bundle entry. */
    public ResourceNode buildTree(BundleEntryInfo entry, boolean includeUnpopulated) {
        IBaseResource resource = entry.resource();
        if (resource == null) {
            throw new ResourceLoadException("Bundle entry " + entry.index() + " does not contain a resource.", null);
        }
        return treeBuilder.build(resource, entry.displayName(), null, includeUnpopulated);
    }

    /**
     * Builds the human friendly presentation model of a loaded resource for the
     * Pretty View.
     */
    public PrettyDocument buildPrettyView(LoadedResource loaded) {
        return prettyBuilder.build(loaded.getResource());
    }

    /** Builds the human friendly presentation model of one Bundle entry for the Pretty View. */
    public PrettyDocument buildPrettyView(BundleEntryInfo entry) {
        IBaseResource resource = entry.resource();
        if (resource == null) {
            throw new ResourceLoadException("Bundle entry " + entry.index() + " does not contain a resource.", null);
        }
        return prettyBuilder.build(resource);
    }

    /**
     * Builds the human friendly presentation model of a single element selected
     * in the resource tree, rather than the whole resource. The node's path is
     * resolved against the live HAPI model so the formatting matches the full
     * resource view exactly.
     */
    public PrettyDocument buildPrettyView(IBaseResource resource, ResourceNode node) {
        return prettyBuilder.build(resource, node);
    }

    /** Renders a resource as pretty printed JSON. */
    public String toJson(IBaseResource resource) {
        return serializer.toJson(resource);
    }

    /**
     * Builds the resource tree for a bare resource. Used by the FHIR server layer for
     * resources that were fetched from a server and are not {@link LoadedResource}s yet.
     */
    public ResourceNode buildTree(IBaseResource resource, boolean includeUnpopulated) {
        IIdType id = resource.getIdElement();
        String idPart = id == null || !id.hasIdPart() ? null : id.getIdPart();
        return treeBuilder.build(resource, resource.fhirType(), idPart, includeUnpopulated);
    }

    /**
     * A short, generic one line summary of a resource for result lists, for example
     * <code>active: true, gender: male, birthDate: 1974-12-25</code>. It is built from
     * the same tree the viewer shows, so no resource type is hard-coded anywhere.
     */
    public String summaryText(IBaseResource resource) {
        if (resource == null) {
            return "";
        }
        List<String> values = new java.util.ArrayList<>();
        for (ResourceNode child : buildTree(resource, false).getChildren()) {
            if (child.getValueText() != null && !child.getValueText().isBlank()) {
                values.add(child.getDisplayText());
            }
            if (values.size() == 4) {
                break;
            }
        }
        return String.join(", ", values);
    }

    /** Renders a resource as pretty printed XML. */
    public String toXml(IBaseResource resource) {
        return serializer.toXml(resource);
    }

    /** Renders a resource in the requested format. */
    public String serialize(IBaseResource resource, ResourceFormat format) {
        return serializer.serialize(resource, format);
    }

    /** Validates a resource and returns the issues found (never throws). */
    public ValidationReport validate(IBaseResource resource) {
        return validationService.validate(resource);
    }

    /**
     * Validates a resource against a selected profile (Update 11/12). A blank
     * profile means "use the resource's own meta.profile".
     */
    public ValidationReport validate(IBaseResource resource, String profileCanonical) {
        return validationService.validate(resource, profileCanonical);
    }

    /**
     * Validates a resource against a selected profile and records where the resource
     * came from in the run context.
     */
    public ValidationReport validate(IBaseResource resource, String profileCanonical,
            String sourceLabel) {
        return validationService.validate(resource, profileCanonical, sourceLabel);
    }

    /**
     * Evaluates a FHIRPath expression against a resource and reports the outcome:
     * a value, no value or a broken expression (never throws).
     */
    public FHIRPathService.Result evaluateFHIRPath(IBaseResource resource, String expression) {
        return fhirPathService.evaluate(resource, expression);
    }

    /**
     * Checks every reference in a resource or Bundle against the loaded data and the
     * server base URL the resource came from, if any.
     */
    public ReferenceIntegrityChecker.Report checkReferences(IBaseResource resource,
            String serverBaseUrl) {
        return referenceChecker.check(resource, serverBaseUrl);
    }

    /**
     * Checks the references of one resource of the loaded data, for example one entry of
     * the displayed Bundle. Targets resolve against {@code context}; the reported paths
     * stay relative to {@code resource}.
     */
    public ReferenceIntegrityChecker.Report checkReferences(IBaseResource context,
            IBaseResource resource, String serverBaseUrl) {
        return referenceChecker.checkInContext(context, resource, serverBaseUrl);
    }

    /** Missing and external references in every entry of the loaded Bundle. */
    public List<ReferenceBundleIssueFinder.Issue> bundleReferenceIssues(IBaseResource bundle,
            String serverBaseUrl) {
        return referenceBundleIssueFinder.find(bundle,
                referenceTargetLookup.flattenEntries(bundle), serverBaseUrl);
    }

    /** Returns the entries of a Bundle, or an empty list for other resources. */
    public List<BundleEntryInfo> bundleEntries(IBaseResource resource) {
        return modelAdapter.entriesOf(resource);
    }

    /** Decides what a reference row can open in the loaded data. */
    public ReferenceTargetLookup.OpenTarget openTarget(IBaseResource root,
            ReferenceIntegrityChecker.Entry entry) {
        return referenceTargetLookup.openTarget(root, entry);
    }

    /**
     * Decides what a reference row can open when the rows belong to a resource displayed
     * from inside the loaded data, for example one Bundle entry. Targets are looked up in
     * {@code root}; paths are walked from {@code displayed}.
     */
    public ReferenceTargetLookup.OpenTarget openTarget(IBaseResource root,
            IBaseResource displayed, ReferenceIntegrityChecker.Entry entry) {
        return referenceTargetLookup.openTarget(root, displayed, entry);
    }

    /**
     * Decides what a reference row can open when the rows belong to a resource displayed
     * from inside the loaded data, with external references resolved against the
     * configured server base URLs.
     */
    public ReferenceTargetLookup.OpenTarget openTarget(IBaseResource root,
            IBaseResource displayed, ReferenceIntegrityChecker.Entry entry,
            List<String> serverBaseUrls) {
        return referenceTargetLookup.openTarget(root, displayed, entry, serverBaseUrls);
    }

    /**
     * Decides what a reference row can open on a server the user picked, when no
     * configured server base URL matches the reference.
     */
    public ReferenceTargetLookup.OpenTarget openTargetOnServer(
            ReferenceIntegrityChecker.Entry entry, String serverBaseUrl) {
        return referenceTargetLookup.openTargetOnServer(entry, serverBaseUrl);
    }

    /** The tree path of the contained resource a reference row points to, or null. */
    public String containedTreePath(IBaseResource root, ReferenceIntegrityChecker.Entry entry) {
        return referenceTargetLookup.containedTreePath(root, entry);
    }

    /** References in the loaded data that point to the target resource. */
    public List<ReferenceInboundFinder.Inbound> inboundReferences(IBaseResource root,
            IBaseResource target, String serverBaseUrl) {
        return referenceInboundFinder.find(root, target, serverBaseUrl);
    }

    /** References inside one resource, for example a server search result, that point to the target. */
    public List<ReferenceInboundFinder.Inbound> inboundReferencesIn(IBaseResource source,
            IBaseResource target, String serverBaseUrl) {
        return referenceInboundFinder.findIn(source, target, serverBaseUrl);
    }

    /**
     * Finds a Bundle entry by fullUrl or by resource type and id, including entries of a
     * nested Bundle. Returns {@code null} when the Bundle has no matching entry.
     */
    public BundleEntryInfo findBundleEntry(IBaseResource root, String targetType,
            String targetId, String fullUrl) {
        return referenceTargetLookup.findBundleEntry(root, targetType, targetId, fullUrl);
    }

    /** All entries of a Bundle, including entries of a nested Bundle. */
    public List<BundleEntryInfo> flattenBundleEntries(IBaseResource resource) {
        return referenceTargetLookup.flattenEntries(resource);
    }

    /** True when the resource is a Bundle. */
    public boolean isBundle(IBaseResource resource) {
        return resource != null && "Bundle".equals(resource.fhirType());
    }

    /** The FHIR version this service is configured for, for example <code>R4</code>. */
    public String fhirVersion() {
        return modelAdapter.fhirVersionName();
    }

    /** Returns the validation service for IG package management. */
    public ValidationService validationService() {
        return validationService;
    }
}