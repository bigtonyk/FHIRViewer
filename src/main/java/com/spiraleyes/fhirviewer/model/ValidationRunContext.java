package com.spiraleyes.fhirviewer.model;

import java.time.Instant;
import java.util.List;

/**
 * What one validation run validated and against which packages.
 *
 * <p>The context is captured when the run finishes, so a report keeps saying what it
 * ran against even after packages are installed, activated or deactivated later.</p>
 *
 * @param validatedAt        when the run finished, or {@code null} for an empty context
 * @param resourceType       the FHIR resource type that was validated
 * @param resourceId         the logical id, or empty when the resource has none
 * @param sourceLabel        where the resource came from, for example a file name,
 *                           {@code Unsaved} or {@code Server Patient/1}
 * @param mode               how the profiles to validate against were chosen
 * @param requestedProfile   the explicit profile canonical when the mode is
 *                           {@link Mode#EXPLICIT}, otherwise empty
 * @param activePackages     the IG packages that were active during the run
 * @param unmetDependencies  package dependencies that were not installed during the run
 * @param validatorFhirVersion the validator's FHIR version, for example {@code R4}
 */
public record ValidationRunContext(
        Instant validatedAt,
        String resourceType,
        String resourceId,
        String sourceLabel,
        Mode mode,
        String requestedProfile,
        List<ActivePackage> activePackages,
        List<String> unmetDependencies,
        String validatorFhirVersion,
        List<UnresolvedProfile> unresolvedProfiles,
        long packageRevision) {

    /** The FHIR version this build validates; kept in the report for later versions. */
    public static final String VALIDATOR_R4 = "R4";

    /** How the profiles to validate against were chosen. */
    public enum Mode {
        /** Use the resource's own {@code meta.profile}. */
        AUTOMATIC("automatic meta.profile"),
        /** Validate against the base FHIR R4 definition only. */
        BASE_R4("base R4"),
        /** Validate against the profile the user selected. */
        EXPLICIT("explicit");

        private final String label;

        Mode(String label) {
            this.label = label;
        }

        /** Short text shown in the run summary. */
        public String label() {
            return label;
        }
    }

    /** One IG package that was active during the run. */
    public record ActivePackage(String name, String version, String fhirVersion) {

        public ActivePackage {
            name = name == null ? "" : name;
            version = version == null ? "" : version;
            fhirVersion = fhirVersion == null ? "" : fhirVersion;
        }

        /** A short label such as {@code hl7.fhir.us.core 9.0.0}. */
        public String label() {
            return version.isEmpty() ? name : name + " " + version;
        }
    }

    /**
     * A profile that was requested for validation but could not be resolved.
     *
     * @param canonical      the profile canonical URL that failed to resolve
     * @param packageId      the installed package that provides the profile, or
     *                       empty when no installed package provides it
     * @param packageVersion the version of that installed package
     * @param active         true when that installed package was active at run time
     */
    public record UnresolvedProfile(
            String canonical,
            String packageId,
            String packageVersion,
            boolean active) {

        public UnresolvedProfile {
            canonical = canonical == null ? "" : canonical;
            packageId = packageId == null ? "" : packageId;
            packageVersion = packageVersion == null ? "" : packageVersion;
        }

        /** True when an installed package provides the profile. */
        public boolean installed() {
            return !packageId.isEmpty();
        }

        /** The installed package with its version, or empty when none provides it. */
        public String packageLabel() {
            if (packageId.isEmpty()) {
                return "";
            }
            return packageVersion.isEmpty() ? packageId : packageId + " " + packageVersion;
        }

        /** A plain hint saying why the profile could not be resolved. */
        public String hint() {
            if (!installed()) {
                return "The package that provides this profile is not installed.";
            }
            if (!active) {
                return "Package " + packageLabel() + " is installed but not active.";
            }
            return "Package " + packageLabel() + " is installed and active, but the profile did not resolve.";
        }
    }

    public ValidationRunContext {
        resourceType = resourceType == null ? "" : resourceType;
        resourceId = resourceId == null ? "" : resourceId;
        sourceLabel = sourceLabel == null ? "" : sourceLabel;
        requestedProfile = requestedProfile == null ? "" : requestedProfile;
        activePackages = activePackages == null ? List.of() : List.copyOf(activePackages);
        unmetDependencies = unmetDependencies == null ? List.of() : List.copyOf(unmetDependencies);
        validatorFhirVersion = validatorFhirVersion == null ? "" : validatorFhirVersion;
        unresolvedProfiles = unresolvedProfiles == null ? List.of() : List.copyOf(unresolvedProfiles);
    }

    /** A context without unresolved-profile hints and package revision, for older callers. */
    public ValidationRunContext(Instant validatedAt, String resourceType, String resourceId,
            String sourceLabel, Mode mode, String requestedProfile,
            List<ActivePackage> activePackages, List<String> unmetDependencies,
            String validatorFhirVersion) {
        this(validatedAt, resourceType, resourceId, sourceLabel, mode, requestedProfile,
                activePackages, unmetDependencies, validatorFhirVersion, List.of(), -1L);
    }

    /** A context for reports built without a validation run, such as a successful save. */
    public static ValidationRunContext empty() {
        return new ValidationRunContext(null, "", "", "", null, "", List.of(), List.of(), "",
                List.of(), -1L);
    }

    /**
     * True when the package state now differs from the state at run time: the
     * revision changed, the active package list differs, or unmet dependencies differ.
     */
    public boolean packageStateDiffers(long currentRevision, List<ActivePackage> currentActive,
            List<String> currentUnmet) {
        List<ActivePackage> activeNow = currentActive == null ? List.of() : currentActive;
        List<String> unmetNow = currentUnmet == null ? List.of() : currentUnmet;
        return packageRevision != currentRevision || !activePackages.equals(activeNow)
                || !unmetDependencies.equals(unmetNow);
    }

    /** True when this context describes a real validation run. */
    public boolean hasRun() {
        return validatedAt != null && mode != null;
    }

    /** The resource as {@code Type/id}, or just the type when it has no id. */
    public String resourceLabel() {
        if (resourceType.isEmpty()) {
            return resourceId;
        }
        return resourceId.isEmpty() ? resourceType : resourceType + "/" + resourceId;
    }
}
