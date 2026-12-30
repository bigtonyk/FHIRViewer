package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.model.BundleEntryInfo;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Entry;
import com.spiraleyes.fhirviewer.service.ReferenceIntegrityChecker.Status;

/**
 * Finds every missing or external reference in the entries of a loaded Bundle.
 *
 * <p>Pure: no UI, no network. Each entry is checked in the context of the whole Bundle,
 * so a reference to another entry resolves normally, a reference to data that is not
 * loaded stays missing and a reference to another server stays external. Each issue
 * keeps the entry that holds it and a path relative to that entry.</p>
 */
public final class ReferenceBundleIssueFinder {

    /** One missing or external reference and the Bundle entry that holds it. */
    public record Issue(BundleEntryInfo entry, Entry reference) {

        /** The readable name of the entry, for example {@code Observation/o1}. */
        public String entryName() {
            return entry.displayName();
        }
    }

    private final ReferenceIntegrityChecker checker;

    /** Creates a finder on the checker for the application's FHIR version. */
    public ReferenceBundleIssueFinder(ReferenceIntegrityChecker checker) {
        this.checker = checker;
    }

    /**
     * Lists the missing and external references of every entry.
     *
     * @param bundle        the loaded Bundle, used to resolve targets
     * @param entries       the entries to check, including nested entries
     * @param serverBaseUrl the base URL of the server the Bundle came from, or {@code null}
     * @return the issues in entry order, never {@code null}
     */
    public List<Issue> find(IBaseResource bundle, List<BundleEntryInfo> entries,
            String serverBaseUrl) {
        if (bundle == null || entries == null) {
            return List.of();
        }
        List<Issue> issues = new ArrayList<>();
        for (BundleEntryInfo entry : entries) {
            IBaseResource resource = entry.resource();
            // The entries of a nested Bundle are listed on their own, so checking the
            // Bundle resource itself would report the same references twice.
            if (resource == null || "Bundle".equals(resource.fhirType())) {
                continue;
            }
            for (Entry reference : checker.checkInContext(bundle, resource, serverBaseUrl)
                    .entries()) {
                if (reference.status() == Status.MISSING
                        || reference.status() == Status.EXTERNAL) {
                    issues.add(new Issue(entry, reference));
                }
            }
        }
        return issues;
    }
}
