package com.spiraleyes.fhirviewer.ui;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.model.ResourceFormat;
import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.ServerOrigin;
import com.spiraleyes.fhirviewer.service.FhirService;
import com.spiraleyes.fhirviewer.service.ReferenceBundleIssueFinder.Issue;
import com.spiraleyes.fhirviewer.service.ReferenceInboundFinder.Inbound;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenKind;
import com.spiraleyes.fhirviewer.service.ReferenceTargetLookup.OpenTarget;

/**
 * Opens the target of a reference row: a Bundle entry, a contained resource node, or a
 * resource read from the server the open resource came from.
 *
 * <p>The rules live here, apart from the dialog, so they can be tested without a display.
 * Opening a Bundle entry or a contained resource stays inside the loaded data. Opening a
 * server target replaces the open resource, so it asks about unsaved changes first and
 * reads the resource with the server origin attached.</p>
 */
final class ReferenceOpenActions {

    /** What opening a reference target needs from the document. */
    interface Document extends ReferenceTrail.Host {

        /** Asks before unsaved work is discarded; {@code false} stops the action. */
        boolean confirmDiscard(String action);

        /** Shows one Bundle entry; {@code false} when the user kept unapplied text. */
        boolean displayBundleEntry(BundleEntryInfo entry);

        /** Selects a tree element by its path; {@code false} when the path is not there. */
        boolean selectPath(String path);

        /**
         * Shows the whole loaded Bundle when one of its entries is displayed.
         *
         * @return {@code true} when the whole Bundle is now shown
         */
        default boolean showWholeBundle() {
            return false;
        }

        /** Shows a resource and records where it came from. */
        void show(LoadedResource resource, ServerOrigin origin);
    }

    /** Reads one resource from a server. Replaced in tests so no live server is needed. */
    @FunctionalInterface
    interface ServerReader {

        IBaseResource read(FhirServerConfiguration server, String resourceType, String resourceId)
                throws ServerOperationException;
    }

    /** What happened to one open request. */
    enum Kind {
        /** The target is now on screen. */
        OPENED,
        /** Nothing opened: the user cancelled, or the target is not in the tree. */
        CANCELLED
    }

    /** The outcome of one open request, with the status-bar message when it opened. */
    record Result(Kind kind, String message) {

        static Result opened(String message) {
            return new Result(Kind.OPENED, message);
        }

        static Result cancelled() {
            return new Result(Kind.CANCELLED, null);
        }
    }

    /** The outcome of one server read, produced off the JavaFX thread. */
    record ServerRead(IBaseResource resource, boolean notFound, String failure) {

        static ServerRead found(IBaseResource resource) {
            return new ServerRead(resource, false, null);
        }

        static ServerRead missing() {
            return new ServerRead(null, true, null);
        }

        static ServerRead failed(String failure) {
            return new ServerRead(null, false, failure);
        }
    }

    /**
     * Progress of one server open, reported on the JavaFX thread. Both reference dialogs
     * use it: the Reference Integrity dialog and the Bundle reference check.
     */
    interface ServerOpenListener {

        /** A server read started for the row, after the unsaved-edits question was answered. */
        default void started(FhirServerConfiguration server) {
        }

        /** A row opened in the loaded data, for example the entry that holds the reference. */
        default void opened(Result result) {
        }

        /** The row opened a resource from a server, so the row's dialog should close. */
        default void openedOnServer(Result result) {
        }

        /** The server does not have the target; the row can be marked missing. */
        default void notFound(String rowKey) {
        }

        /**
         * Nothing opened. The message says why on the JavaFX thread, or is {@code null}
         * when the user cancelled the unsaved-edits prompt.
         */
        default void stopped(String message) {
        }
    }

    private final FhirService fhirService;
    private final IBaseResource root;
    private final Document document;
    private final ServerReader reader;
    private final ReferenceTrail trail;
    private final Consumer<String> status;

    /**
     * @param fhirService the service that finds contained resources in the tree
     * @param root        the displayed resource the reference rows belong to
     * @param document    the document that shows the opened target
     * @param reader      reads a target from the server
     * @param trail       records followed references for Back and Forward, or {@code null}
     * @param status      the status-bar callback
     */
    ReferenceOpenActions(FhirService fhirService, IBaseResource root, Document document,
            ServerReader reader, ReferenceTrail trail, Consumer<String> status) {
        this.fhirService = fhirService;
        this.root = root;
        this.document = document;
        this.reader = reader;
        this.trail = trail;
        this.status = status;
    }

    /**
     * True when a server target may replace the open resource. Asks the same
     * unsaved-changes question as Open and Open from Server; a cancelled prompt keeps the
     * current resource and stops the read before it starts. The type and id come from the
     * open target, so an external reference is named as well as a server check result.
     */
    boolean allowServerOpen(OpenTarget target, FhirServerConfiguration server) {
        if (server == null || target == null) {
            return false;
        }
        return document.confirmDiscard("opening " + target.targetType() + "/" + target.targetId()
                + " from " + server.name());
    }

    /**
     * Finds the server a server target belongs to. An external target names its matching
     * configured server; any other server target belongs to the fallback server, which is
     * the server the open resource came from.
     */
    static FhirServerConfiguration serverFor(OpenTarget target,
            FhirServerConfiguration fallback, List<FhirServerConfiguration> configuredServers) {
        if (target == null) {
            return null;
        }
        if (target.serverBaseUrl() == null) {
            return fallback;
        }
        String wanted = baseKey(target.serverBaseUrl());
        if (configuredServers != null) {
            for (FhirServerConfiguration candidate : configuredServers) {
                if (wanted.equals(baseKey(candidate.baseUrl()))) {
                    return candidate;
                }
            }
        }
        return fallback != null && wanted.equals(baseKey(fallback.baseUrl())) ? fallback : null;
    }

    private static String baseKey(String value) {
        if (value == null) {
            return "";
        }
        String result = value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    /**
     * Decides what a reference row can open on a server the user picked, when no
     * configured server base URL matches the reference.
     */
    OpenTarget targetOnServer(Entry entry, FhirServerConfiguration chosen) {
        if (chosen == null) {
            return null;
        }
        return fhirService.openTargetOnServer(entry, chosen.baseUrl());
    }

    /**
     * Opens the reference on one row of the Bundle reference check. Call on the JavaFX
     * thread. A row that points into a configured server opens the target from that
     * server, with the same lookup, unsaved-edits prompt and origin as the Reference
     * Integrity dialog. Any other row opens the Bundle entry that holds the reference and
     * selects the reference element.
     *
     * @param issue             the row of the Bundle reference check
     * @param configuredServers the servers the user has configured
     * @param listener          receives the progress on the JavaFX thread
     * @return the running server read, or {@code null} when no server read started
     */
    BackgroundTasks.Running openBundleIssue(Issue issue,
            List<FhirServerConfiguration> configuredServers, ServerOpenListener listener) {
        ServerOpenListener sink = listener == null ? new ServerOpenListener() { } : listener;
        if (issue == null) {
            return null;
        }
        List<String> baseUrls = configuredServers == null ? List.of()
                : configuredServers.stream().map(FhirServerConfiguration::baseUrl).toList();
        OpenTarget target = fhirService.openTarget(root, root, issue.reference(), baseUrls);
        if (target != null && target.kind() == OpenKind.ON_SERVER) {
            return openServerTarget(target, null, configuredServers, sink);
        }
        Result result = openReference(issue.entry(), issue.entryName(),
                issue.reference().path());
        if (result.kind() == Kind.OPENED) {
            sink.opened(result);
        } else if (result.message() != null) {
            sink.stopped(result.message());
        }
        return null;
    }

    /**
     * Opens a server target from a reference row: finds the matching configured server,
     * asks about unsaved edits, reads the target off the JavaFX thread and shows it with
     * that server's origin. Call on the JavaFX thread.
     *
     * @param target            the open target, with kind {@link OpenKind#ON_SERVER}
     * @param fallbackServer    the server the open resource came from, used when the
     *                          target names none of its own, or {@code null}
     * @param configuredServers the servers the user has configured
     * @param listener          receives the progress on the JavaFX thread
     * @return the running server read, or {@code null} when nothing started
     */
    BackgroundTasks.Running openServerTarget(OpenTarget target,
            FhirServerConfiguration fallbackServer,
            List<FhirServerConfiguration> configuredServers, ServerOpenListener listener) {
        ServerOpenListener sink = listener == null ? new ServerOpenListener() { } : listener;
        if (target == null) {
            sink.stopped("No reference is selected.");
            return null;
        }
        String rowKey = target.targetType() + "/" + target.targetId();
        FhirServerConfiguration targetServer =
                serverFor(target, fallbackServer, configuredServers);
        if (targetServer == null) {
            sink.stopped("Cannot open " + rowKey
                    + ": no configured server matches this target.");
            return null;
        }
        // Asked before the read starts: a cancelled prompt must not contact the server.
        if (!allowServerOpen(target, targetServer)) {
            return null;
        }
        sink.started(targetServer);
        return BackgroundTasks.run("reference-open",
                () -> readServerTarget(targetServer, target), attempt -> {
                    if (attempt.cancelled()) {
                        sink.stopped("Opening " + rowKey + " was cancelled.");
                        return;
                    }
                    if (!attempt.succeeded()) {
                        sink.stopped("Could not open " + rowKey + " from "
                                + targetServer.name() + ": " + attempt.failure());
                        return;
                    }
                    ServerRead read = attempt.value();
                    if (read.notFound()) {
                        sink.notFound(rowKey);
                        return;
                    }
                    if (read.failure() != null || read.resource() == null) {
                        String reason = read.failure() != null ? read.failure()
                                : "the server returned no resource.";
                        sink.stopped("Could not open " + rowKey + " from "
                                + targetServer.name() + ": " + reason);
                        return;
                    }
                    Result result = showServerTarget(target, targetServer, read.resource());
                    if (result.kind() == Kind.OPENED) {
                        sink.openedOnServer(result);
                    } else if (result.message() != null) {
                        sink.stopped(result.message());
                    }
                });
    }

    /**
     * Opens a target that exists in the loaded data: a Bundle entry or a contained
     * resource node. Call on the JavaFX thread.
     */
    Result open(Entry entry, OpenTarget target) {
        if (target == null || !target.canOpen()) {
            return Result.cancelled();
        }
        return switch (target.kind()) {
            case LOADED_BUNDLE_ENTRY -> openLoaded(target);
            case CONTAINED -> openContained(entry, target);
            case ON_SERVER, UNAVAILABLE -> Result.cancelled();
        };
    }

    private Result openLoaded(OpenTarget target) {
        BundleEntryInfo bundleEntry = target.bundleEntry();
        if (bundleEntry == null) {
            return Result.cancelled();
        }
        ReferenceTrail.Place from = document.place();
        if (!document.displayBundleEntry(bundleEntry)) {
            return Result.cancelled();
        }
        if (trail != null) {
            trail.followed(from, document.place());
        }
        String message = "Opened " + bundleEntry.displayName() + " from the loaded Bundle.";
        status.accept(message);
        return Result.opened(message);
    }

    /**
     * Opens the resource that holds an inbound reference and selects the reference
     * element in it. Call on the JavaFX thread.
     */
    Result openInbound(Inbound inbound) {
        if (inbound == null) {
            return Result.cancelled();
        }
        return openReference(inbound.sourceEntry(), inbound.sourceName(), inbound.path());
    }

    /**
     * Opens a Bundle entry that holds a reference and selects the reference element in
     * it, for example a row of the Bundle reference check. Call on the JavaFX thread.
     */
    Result openReference(BundleEntryInfo sourceEntry, String sourceName, String path) {
        if (sourceEntry == null) {
            return Result.cancelled();
        }
        ReferenceTrail.Place from = document.place();
        if (!document.displayBundleEntry(sourceEntry)) {
            return Result.cancelled();
        }
        boolean selected = document.selectPath(path);
        if (trail != null) {
            trail.followed(from, document.place());
        }
        String message = selected
                ? "Opened " + sourceName + " and selected " + path + "."
                : "Opened " + sourceName + ".";
        status.accept(message);
        return Result.opened(message);
    }

    private Result openContained(Entry entry, OpenTarget target) {
        String path = fhirService.containedTreePath(root, entry);
        if (path == null) {
            return Result.cancelled();
        }
        boolean selected = document.selectPath(path);
        // A whole-Bundle row can point into the Bundle tree while one entry is shown.
        if (!selected && "Bundle".equals(root.fhirType()) && document.showWholeBundle()) {
            selected = document.selectPath(path);
        }
        if (!selected) {
            return Result.cancelled();
        }
        String message = "Opened contained resource #" + target.containedId()
                + " in the resource tree.";
        status.accept(message);
        return Result.opened(message);
    }

    /** Reads a target from the server. Runs off the JavaFX thread and touches no UI. */
    ServerRead readServerTarget(FhirServerConfiguration server, OpenTarget target) {
        if (server == null || target == null) {
            return ServerRead.failed("No server or target was given.");
        }
        try {
            IBaseResource resource = reader.read(server, target.targetType(), target.targetId());
            if (resource == null) {
                return ServerRead.failed("The server returned no resource for "
                        + target.targetType() + "/" + target.targetId() + ".");
            }
            String actualType = resource.fhirType();
            String actualId = resource.getIdElement() == null ? null
                    : resource.getIdElement().getIdPart();
            if (!Objects.equals(target.targetType(), actualType)
                    || !Objects.equals(target.targetId(), actualId)) {
                return ServerRead.failed("The server returned " + actualType + "/" + actualId
                        + " instead of " + target.targetType() + "/" + target.targetId() + ".");
            }
            return ServerRead.found(resource);
        } catch (ServerOperationException failure) {
            if (failure.kind() == ServerOperationException.Kind.NOT_FOUND) {
                return ServerRead.missing();
            }
            return ServerRead.failed(ServerErrors.describe(failure));
        } catch (RuntimeException failure) {
            return ServerRead.failed(ServerErrors.describe(failure));
        }
    }

    /**
     * Shows a target just read from the server, with a {@link ServerOrigin} for that
     * server so Save and Reload keep acting on the right server. Call on the JavaFX
     * thread, after the unsaved-changes question has been answered.
     */
    Result showServerTarget(OpenTarget target, FhirServerConfiguration server,
            IBaseResource resource) {
        ReferenceTrail.Place from = document.place();
        ServerOrigin origin = ServerOrigin.of(server.pluginId(), server.baseUrl(),
                target.targetType(), target.targetId(), ServerResourceActions.versionOf(resource));
        String label = target.targetType() + "/" + target.targetId();
        document.show(new LoadedResource(resource, ResourceFormat.JSON, label, null), origin);
        if (trail != null) {
            trail.followed(from, document.place());
        }
        String message = "Opened " + label + " from " + server.name() + ".";
        status.accept(message);
        return Result.opened(message);
    }
}
