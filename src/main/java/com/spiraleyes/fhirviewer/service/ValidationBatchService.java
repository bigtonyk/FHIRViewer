package com.spiraleyes.fhirviewer.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationBatchReport;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;
import com.spiraleyes.fhirviewer.model.ValidationRunContext.Mode;

/**
 * Validates a batch of resources one by one and combines the results into one
 * {@link ValidationBatchReport}.
 *
 * <p>Inputs are local files (multi-select), resources from the open Bundle, or
 * resources from a server search result. Servers are never written to. A
 * failure in one resource (unreadable file, parse error, validator error) is
 * recorded for that resource and the batch continues. The batch can be
 * cancelled; the resources already finished are kept and the report is marked
 * as partial.</p>
 *
 * <p>The run is synchronous and runs on the calling thread. The dialog calls
 * it on a background thread and listens for progress and cancellation.</p>
 */
public final class ValidationBatchService {

    /** Largest number of resources one batch validates. */
    public static final int MAX_RESOURCES = 50;
    /** Largest file one batch reads, in bytes. */
    public static final long MAX_FILE_BYTES = 5L * 1024 * 1024;

    /**
     * One input of a batch: either a local file or a resource already in memory.
     *
     * @param sourceLabel a short label for reports, never a full path with user names
     * @param path        the file to read, or {@code null} for an in-memory resource
     * @param resource    the resource to validate, or {@code null} for a file input
     */
    public record Input(String sourceLabel, Path path, IBaseResource resource) {

        public Input {
            sourceLabel = sourceLabel == null ? "" : sourceLabel;
        }

        /** A file on disk. The label is the file name. */
        public static Input file(Path path) {
            String name = path == null || path.getFileName() == null
                    ? "" : path.getFileName().toString();
            return new Input(name, path, null);
        }

        /** A resource already in memory, for example a Bundle entry or a search result. */
        public static Input resource(IBaseResource resource, String sourceLabel) {
            return new Input(sourceLabel, null, resource);
        }

        boolean isFile() {
            return path != null;
        }
    }

    /** Progress of a running batch: resources finished, total planned so far, current label. */
    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(int completed, int total, String currentLabel);
    }

    private final FhirService fhirService;
    private final int maxResources;
    private final long maxFileBytes;

    public ValidationBatchService(FhirService fhirService) {
        this(fhirService, MAX_RESOURCES, MAX_FILE_BYTES);
    }

    /** Test seam: lowers the resource and file size caps so limits are fast to check. */
    ValidationBatchService(FhirService fhirService, int maxResources, long maxFileBytes) {
        this.fhirService = fhirService;
        this.maxResources = maxResources;
        this.maxFileBytes = maxFileBytes;
    }

    /**
     * Expands the entries of a Bundle into batch inputs, keeping nested entries
     * and labelling each one with its position.
     */
    public List<Input> bundleInputs(IBaseResource bundle, String sourceLabel) {
        if (bundle == null || !"Bundle".equals(bundle.fhirType())) {
            return List.of();
        }
        String base = sourceLabel == null || sourceLabel.isBlank() ? "Bundle" : sourceLabel;
        List<Input> inputs = new ArrayList<>();
        collectBundleInputs(fhirService.bundleEntries(bundle), base, "", inputs);
        return List.copyOf(inputs);
    }

    /**
     * Validates every input and returns one batch report.
     *
     * @param inputs           local files or in-memory resources
     * @param requestedProfile profile canonical, {@link ValidationService#BASE_DEFINITION_ONLY}
     *                         for base R4 only, or null/blank for automatic {@code meta.profile}
     * @param listener         told before each resource starts; may be {@code null}
     * @param cancelled        checked before each resource; when it returns true the batch
     *                         stops, keeps finished reports and is marked partial
     */
    public ValidationBatchReport run(List<Input> inputs, String requestedProfile,
            ProgressListener listener, BooleanSupplier cancelled) {
        List<Input> requested = inputs == null ? List.of() : inputs;
        ProgressListener progress = listener == null ? (completed, total, label) -> { } : listener;
        BooleanSupplier stop = cancelled == null ? () -> false : cancelled;

        IgPackageManager manager = fhirService.validationService().getPackageManager();
        List<ValidationRunContext.ActivePackage> activePackages = manager.getActivePackages().stream()
                .map(pkg -> new ValidationRunContext.ActivePackage(
                        pkg.name(), pkg.version(), pkg.fhirVersion()))
                .toList();
        List<String> unmetDependencies = List.copyOf(manager.getUnmetDependencies());
        long revision = manager.getRevision();

        String requestedCanonical = requestedProfile == null ? "" : requestedProfile.trim();
        Mode mode;
        if (requestedCanonical.isEmpty()) {
            mode = Mode.AUTOMATIC;
        } else if (ValidationService.BASE_DEFINITION_ONLY.equals(requestedCanonical)) {
            mode = Mode.BASE_R4;
        } else {
            mode = Mode.EXPLICIT;
        }
        String storedCanonical = mode == Mode.EXPLICIT ? stripVersion(requestedCanonical) : "";
        String validateAgainst = requestedCanonical.isEmpty() ? null : requestedCanonical;

        ArrayDeque<Input> queue = new ArrayDeque<>();
        List<String> notices = new ArrayList<>();
        if (requested.size() > maxResources) {
            notices.add("Only the first " + maxResources + " of " + requested.size()
                    + " resources were validated.");
            for (int i = 0; i < maxResources; i++) {
                queue.add(requested.get(i));
            }
        } else {
            queue.addAll(requested);
        }
        boolean limitNoted = !notices.isEmpty();

        List<ValidationBatchReport.Entry> entries = new ArrayList<>();
        boolean partial = false;

        while (!queue.isEmpty()) {
            if (stop.getAsBoolean()) {
                partial = true;
                break;
            }
            Input input = queue.poll();
            progress.onProgress(entries.size(), entries.size() + queue.size() + 1,
                    input.sourceLabel());

            IBaseResource resource;
            String sourceLabel = input.sourceLabel();
            if (input.isFile()) {
                Path path = input.path();
                try {
                    if (Files.size(path) > maxFileBytes) {
                        entries.add(failureEntry(sourceLabel, "The file is larger than the batch limit.",
                                mode, storedCanonical, activePackages, unmetDependencies, revision));
                        continue;
                    }
                } catch (IOException readProblem) {
                    entries.add(failureEntry(sourceLabel, messageOf(readProblem), mode,
                            storedCanonical, activePackages, unmetDependencies, revision));
                    continue;
                }
                try {
                    LoadedResource loaded = fhirService.openFile(path);
                    resource = loaded.getResource();
                } catch (RuntimeException loadProblem) {
                    entries.add(failureEntry(sourceLabel, messageOf(loadProblem), mode,
                            storedCanonical, activePackages, unmetDependencies, revision));
                    continue;
                }
            } else {
                resource = input.resource();
            }

            if (resource == null) {
                entries.add(failureEntry(sourceLabel, "There is no resource to validate.", mode,
                        storedCanonical, activePackages, unmetDependencies, revision));
                continue;
            }

            if ("Bundle".equals(resource.fhirType())) {
                List<Input> expanded = new ArrayList<>();
                collectBundleInputs(fhirService.bundleEntries(resource), sourceLabel, "", expanded);
                if (expanded.isEmpty()) {
                    notices.add("Bundle " + sourceLabel + " contains no resources to validate.");
                    continue;
                }
                int allowed = maxResources - entries.size() - queue.size();
                if (allowed < 0) {
                    allowed = 0;
                }
                if (expanded.size() > allowed) {
                    if (!limitNoted) {
                        notices.add("Only the first " + maxResources + " resources were validated.");
                        limitNoted = true;
                    }
                    expanded = new ArrayList<>(expanded.subList(0, allowed));
                }
                for (int i = expanded.size() - 1; i >= 0; i--) {
                    queue.addFirst(expanded.get(i));
                }
                continue;
            }

            try {
                ValidationReport report = fhirService.validate(resource, validateAgainst, sourceLabel);
                entries.add(new ValidationBatchReport.Entry(sourceLabel, report, ""));
            } catch (RuntimeException validationProblem) {
                entries.add(failureEntry(sourceLabel, messageOf(validationProblem), mode,
                        storedCanonical, activePackages, unmetDependencies, revision));
            }
        }

        List<ValidationRunContext.UnresolvedProfile> unresolved = new ArrayList<>();
        Set<String> seenCanonical = new HashSet<>();
        for (ValidationBatchReport.Entry entry : entries) {
            for (ValidationRunContext.UnresolvedProfile profile
                    : entry.report().getContext().unresolvedProfiles()) {
                if (seenCanonical.add(profile.canonical())) {
                    unresolved.add(profile);
                }
            }
        }
        ValidationRunContext context = new ValidationRunContext(Instant.now(), "", "", "",
                mode, storedCanonical, activePackages, unmetDependencies,
                ValidationRunContext.VALIDATOR_R4, unresolved, revision);
        return new ValidationBatchReport(entries, partial, context, notices);
    }

    private void collectBundleInputs(List<BundleEntryInfo> bundleEntries, String baseLabel,
            String prefix, List<Input> out) {
        if (bundleEntries == null) {
            return;
        }
        for (BundleEntryInfo entry : bundleEntries) {
            String label = baseLabel + " [" + prefix + entry.index() + "] " + entry.displayName();
            if (entry.resource() != null) {
                out.add(Input.resource(entry.resource(), label));
            }
            if (!entry.childEntries().isEmpty()) {
                collectBundleInputs(entry.childEntries(), baseLabel, prefix + entry.index() + ".", out);
            }
        }
    }

    private ValidationBatchReport.Entry failureEntry(String sourceLabel, String message,
            Mode mode, String requestedCanonical,
            List<ValidationRunContext.ActivePackage> activePackages,
            List<String> unmetDependencies, long revision) {
        ValidationRunContext context = new ValidationRunContext(Instant.now(), "", "", sourceLabel,
                mode, requestedCanonical, activePackages, unmetDependencies,
                ValidationRunContext.VALIDATOR_R4, List.of(), revision);
        String label = sourceLabel.isBlank() ? "the resource" : sourceLabel;
        String text = "Could not validate " + label + ": " + message;
        ValidationIssue issue = new ValidationIssue(ValidationIssue.Severity.ERROR, text, "",
                null, null);
        ValidationReport report = new ValidationReport(sourceLabel, List.of(issue), List.of(), context);
        return new ValidationBatchReport.Entry(sourceLabel, report, message);
    }

    private static String messageOf(Throwable problem) {
        if (problem == null) {
            return "Unknown error.";
        }
        return problem.getMessage() == null || problem.getMessage().isBlank()
                ? problem.getClass().getSimpleName() : problem.getMessage();
    }

    /** Removes a version suffix ({@code url|1.0.0}) from a canonical reference. */
    private static String stripVersion(String canonical) {
        if (canonical == null) {
            return "";
        }
        int pipe = canonical.indexOf('|');
        return (pipe < 0 ? canonical : canonical.substring(0, pipe)).trim();
    }
}
