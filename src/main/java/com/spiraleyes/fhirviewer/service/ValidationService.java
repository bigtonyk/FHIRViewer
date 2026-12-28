// Copyright (c) 2026 FHIRViewer contributors. SPDX-License-Identifier: GPL-3.0-only.
package com.spiraleyes.fhirviewer.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.NpmPackageValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Meta;

import com.spiraleyes.fhirviewer.model.ValidationIssue;
import com.spiraleyes.fhirviewer.model.ValidationLevel;
import com.spiraleyes.fhirviewer.model.ValidationProfile;
import com.spiraleyes.fhirviewer.model.ValidationReport;
import com.spiraleyes.fhirviewer.model.ValidationRunContext;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;

/**
 * Validates resources with HAPI FHIR, including support for loaded IG packages.
 *
 * <p>Validation runs in two phases so results can say where a problem came
 * from (Update 10): the resource is first validated against its base FHIR R4
 * definition, then against every Implementation Guide profile it claims in
 * {@code meta.profile} or that the caller selected explicitly (Update 11/12).
 * Issues only the profile produces are attributed to that profile and the
 * package that provides it.</p>
 */
public class ValidationService {

    /**
     * Pseudo profile meaning "validate against the base FHIR R4 definition
     * only", used by the profile picker so a user can explicitly ignore
     * {@code meta.profile} (Updates 11/12).
     */
    public static final String BASE_DEFINITION_ONLY = "urn:fhirviewer:profile:base-r4";

    private final FhirContext context;
    private volatile FhirValidator validator;
    /** Validation support chain the cached validator was built with. */
    private volatile IValidationSupport validationSupport;
    /** Package revision the cached validator was built with; -1 before the first build. */
    private volatile long validatorRevision = -1;
    private final IgPackageManager packageManager;

    public ValidationService(FhirContext context) {
        this.context = context;
        this.packageManager = new IgPackageManager(context);
    }

    public IgPackageManager getPackageManager() {
        return packageManager;
    }

    /**
     * Validates a resource against its base definition and the IG profiles it
     * claims in {@code meta.profile}.
     *
     * <p>Validation failures are converted into a {@link ValidationReport} containing an
     * error message rather than thrown, so the UI can display them.</p>
     */
    public ValidationReport validate(IBaseResource resource) {
        return validate(resource, null, null);
    }

    /**
     * Validates a resource.
     *
     * @param requestedProfile canonical URL of the profile to validate against, or
     *                         null/blank to use the resource's own {@code meta.profile}.
     *                         Selecting a profile never modifies the resource
     *                         (Update 11), so a resource without {@code meta.profile}
     *                         can still be validated against an installed profile.
     */
    public ValidationReport validate(IBaseResource resource, String requestedProfile) {
        return validate(resource, requestedProfile, null);
    }

    /**
     * Validates a resource and records the run context in the report: when it ran,
     * which resource and source, how profiles were chosen, and the packages that were
     * active at that moment. The package state is copied at the start of the run, so
     * later package changes do not alter an existing report.
     *
     * @param sourceLabel where the resource came from, for example a file name,
     *                    {@code Unsaved} or {@code Server Patient/1}; may be {@code null}
     */
    public ValidationReport validate(IBaseResource resource, String requestedProfile,
            String sourceLabel) {
        if (resource == null) {
            return ValidationReport.successful("");
        }
        Instant validatedAt = Instant.now();
        ValidationRunContext.Mode mode = modeOf(requestedProfile);
        String requestedCanonical = mode == ValidationRunContext.Mode.EXPLICIT
                ? stripVersion(requestedProfile.trim())
                : "";
        List<ValidationRunContext.ActivePackage> activePackages = packageManager
                .getActivePackages().stream()
                .map(pkg -> new ValidationRunContext.ActivePackage(
                        pkg.name(), pkg.version(), pkg.fhirVersion()))
                .toList();
        List<String> unmetDependencies = List.copyOf(packageManager.getUnmetDependencies());
        long packageRevision = packageManager.getRevision();
        List<ValidationRunContext.UnresolvedProfile> unresolvedProfiles = new ArrayList<>();
        List<ValidationIssue> issues = new ArrayList<>();
        List<ValidationProfile> validatedProfiles = new ArrayList<>();
        try {
            FhirValidator current = validator();
            IValidationSupport support = validationSupport;
            ValidationIssueAnalyzer analyzer = new ValidationIssueAnalyzer(support);
            // Profile and terminology resolution checks run before the validator so
            // missing artifacts are distinguished from real validation failures.
            analyzer.checkProfileBindings(resource, issues);

            List<String> resolvable = new ArrayList<>();
            for (String canonical : requestedProfiles(resource, requestedProfile)) {
                if (support != null && support.fetchStructureDefinition(canonical) != null) {
                    resolvable.add(canonical);
                } else {
                    ValidationRunContext.UnresolvedProfile unresolved =
                            describeUnresolved(canonical);
                    unresolvedProfiles.add(unresolved);
                    issues.add(ValidationIssue.profileResolutionFailure(
                            ValidationIssue.Severity.ERROR,
                            profileNotAvailable(canonical, unresolved), "meta.profile",
                            null, null));
                }
            }

            Set<String> baseIssueKeys = validateAgainstBase(current, analyzer, resource, issues);
            validateAgainstProfiles(current, analyzer, resource, resolvable,
                    baseIssueKeys, issues, validatedProfiles);
        } catch (RuntimeException e) {
            String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            issues.add(new ValidationIssue(
                    ValidationIssue.Severity.ERROR,
                    "Validation could not be completed: " + detail,
                    "", null, null));
        }
        ValidationRunContext context = new ValidationRunContext(validatedAt,
                resource.fhirType(), idPartOf(resource), sourceLabel, mode, requestedCanonical,
                activePackages, unmetDependencies, ValidationRunContext.VALIDATOR_R4,
                unresolvedProfiles, packageRevision);
        return new ValidationReport(labelOf(resource), issues, validatedProfiles, context);
    }

    /** The mode that describes how the profiles for this run were chosen. */
    private static ValidationRunContext.Mode modeOf(String requestedProfile) {
        if (BASE_DEFINITION_ONLY.equals(requestedProfile)) {
            return ValidationRunContext.Mode.BASE_R4;
        }
        if (requestedProfile != null && !requestedProfile.isBlank()) {
            return ValidationRunContext.Mode.EXPLICIT;
        }
        return ValidationRunContext.Mode.AUTOMATIC;
    }

    private static String idPartOf(IBaseResource resource) {
        IIdType id = resource.getIdElement();
        if (id == null || !id.hasIdPart()) {
            return "";
        }
        String part = id.getIdPart();
        return part == null ? "" : part;
    }

    // ------------------------------------------------------------------
    // The two validation phases
    // ------------------------------------------------------------------

    /** Phase one: validate the resource against its base FHIR R4 definition. */
    private Set<String> validateAgainstBase(FhirValidator validator,
            ValidationIssueAnalyzer analyzer, IBaseResource resource,
            List<ValidationIssue> issues) {
        Set<String> keys = new LinkedHashSet<>();
        ValidationResult result = validator.validateWithResult(
                copyWithProfiles(resource, List.of()));
        for (SingleValidationMessage message : result.getMessages()) {
            ValidationIssue issue = analyzer.classify(message);
            if (isBestPracticeRecommendation(issue)) {
                continue;
            }
            keys.add(keyOf(issue));
            issues.add(issue);
        }
        return keys;
    }

    /**
     * Phase two: validate against each resolvable IG profile. Issues the base
     * pass already reported are dropped; the remainder are attributed to the
     * profile that produced them.
     */
    private void validateAgainstProfiles(FhirValidator validator,
            ValidationIssueAnalyzer analyzer, IBaseResource resource,
            List<String> resolvableProfiles, Set<String> baseIssueKeys,
            List<ValidationIssue> issues, List<ValidationProfile> validatedProfiles) {
        for (String canonical : resolvableProfiles) {
            ValidationProfile profile = describe(canonical, analyzer);
            validatedProfiles.add(profile);
            ValidationResult result = validator.validateWithResult(
                    copyWithProfiles(resource, List.of(canonical)));
            for (SingleValidationMessage message : result.getMessages()) {
                ValidationIssue issue = analyzer.classify(message);
                if (isBestPracticeRecommendation(issue)) {
                    continue;
                }
                if (baseIssueKeys.contains(keyOf(issue))) {
                    continue; // already reported by the base pass
                }
                issues.add(issue.withLevel(ValidationLevel.IG_PROFILE, profile));
            }
        }
    }

    /** Profile description including the installed package that provides it. */
    private ValidationProfile describe(String canonical, ValidationIssueAnalyzer analyzer) {
        ValidationProfile indexed = packageManager.describeProfile(canonical);
        return indexed != null ? indexed : analyzer.describe(canonical);
    }

    /** Profiles to validate against: the caller's selection or {@code meta.profile}. */
    private static List<String> requestedProfiles(IBaseResource resource, String requestedProfile) {
        if (BASE_DEFINITION_ONLY.equals(requestedProfile)) {
            return List.of(); // base definition validation only
        }
        if (requestedProfile != null && !requestedProfile.isBlank()) {
            return List.of(stripVersion(requestedProfile.trim()));
        }
        if (!(resource instanceof DomainResource domain) || !domain.hasMeta()) {
            return List.of();
        }
        List<String> canonicals = new ArrayList<>();
        for (CanonicalType profile : domain.getMeta().getProfile()) {
            String value = stripVersion(profile.getValue());
            if (!value.isBlank() && !canonicals.contains(value)) {
                canonicals.add(value);
            }
        }
        return canonicals;
    }

    /** A copy of the resource carrying exactly the given {@code meta.profile} entries. */
    private IBaseResource copyWithProfiles(IBaseResource resource, List<String> profiles) {
        IBaseResource copy = copyOf(resource);
        if (!(copy instanceof DomainResource domain)) {
            return copy;
        }
        Meta meta = domain.getMeta();
        List<CanonicalType> canonicals = new ArrayList<>();
        for (String profile : profiles) {
            canonicals.add(new CanonicalType(profile));
        }
        meta.setProfile(canonicals);
        return copy;
    }

    /**
     * A deep copy of a resource, so the two validation phases can apply
     * different {@code meta.profile} values without touching the caller's
     * resource (Update 11). R4 resources copy natively; anything else is
     * round-tripped through the parser.
     */
    private IBaseResource copyOf(IBaseResource resource) {
        if (resource instanceof org.hl7.fhir.r4.model.Resource r4) {
            return r4.copy();
        }
        String serialized = context.newJsonParser().encodeResourceToString(resource);
        return context.newJsonParser().parseResource(serialized);
    }

    /** Hint for a profile that could not be resolved, using all installed packages. */
    private ValidationRunContext.UnresolvedProfile describeUnresolved(String canonical) {
        IgPackageManager.InstalledProfile installed =
                packageManager.findInstalledProfile(canonical);
        if (installed == null) {
            return new ValidationRunContext.UnresolvedProfile(canonical, "", "", false);
        }
        ValidationProfile profile = installed.profile();
        return new ValidationRunContext.UnresolvedProfile(canonical,
                profile.packageId(), profile.packageVersion(), installed.active());
    }

    /** Message shown when a profile cannot be resolved from the active packages. */
    private String profileNotAvailable(String canonical,
            ValidationRunContext.UnresolvedProfile unresolved) {
        StringBuilder sb = new StringBuilder();
        sb.append("Profile not available: '").append(canonical).append("'. ");
        if (unresolved.installed() && !unresolved.active()) {
            sb.append("Package ").append(unresolved.packageLabel())
                    .append(" is installed but not active. Activate it in Implementation Guide > ")
                    .append("Manage Packages.");
        } else if (unresolved.installed()) {
            sb.append("Package ").append(unresolved.packageLabel())
                    .append(" is installed and active, but the profile did not resolve.");
        } else {
            sb.append("The required Implementation Guide package is not installed. Use ")
                    .append("Implementation Guide > Manage Packages to install it.");
        }
        List<String> active = packageManager.getActivePackages().stream()
                .map(pkg -> pkg.name() + " " + pkg.version())
                .toList();
        if (active.isEmpty()) {
            sb.append(" No IG packages are active.");
        } else {
            sb.append(" Active packages: ").append(String.join(", ", active)).append('.');
        }
        return sb.toString();
    }

    private static boolean isBestPracticeRecommendation(ValidationIssue issue) {
        return issue.severity() == ValidationIssue.Severity.WARNING
                && issue.message() != null
                && issue.message().toLowerCase().contains("best practice recommendation");
    }
    private static String keyOf(ValidationIssue issue) {
        return issue.severity() + "|" + issue.location() + "|" + issue.message();
    }

    /** Removes a version suffix ({@code url|1.0.0}) from a canonical reference. */
    private static String stripVersion(String canonical) {
        if (canonical == null) {
            return "";
        }
        int pipe = canonical.indexOf('|');
        return (pipe < 0 ? canonical : canonical.substring(0, pipe)).trim();
    }

    /**
     * The validator for the current package set. Rebuilt whenever packages are
     * installed, activated or deactivated so the change always takes effect.
     */
    private FhirValidator validator() {
        long revision = packageManager.getRevision();
        FhirValidator existing = validator;
        if (existing != null && validatorRevision == revision) {
            return existing;
        }
        synchronized (this) {
            if (validator == null || validatorRevision != revision) {
                validator = createValidator();
                validatorRevision = revision;
            }
            return validator;
        }
    }

    private FhirValidator createValidator() {
        // Chain order mirrors HAPI's own examples: profiles, packages,
        // snapshots, then terminology. NPM support must come before the
        // snapshot generator so package profiles resolve, and package
        // ValueSets/CodeSystems must be visible to the in-memory
        // terminology server that expands bindings.
        List<IValidationSupport> supports = new ArrayList<>();
        supports.add(new DefaultProfileValidationSupport(context));
        NpmPackageValidationSupport npmSupport = packageManager.getNpmPackageValidationSupport();
        if (npmSupport != null) {
            supports.add(npmSupport);
        }
        supports.add(new SnapshotGeneratingValidationSupport(context));
        supports.add(new InMemoryTerminologyServerValidationSupport(context));

        IValidationSupport chain = new ValidationSupportChain(
                supports.toArray(new IValidationSupport[0]));
        validationSupport = chain;

        FhirValidator fhirValidator = new FhirValidator(context);
        fhirValidator.registerValidatorModule(new FhirInstanceValidator(chain));
        return fhirValidator;
    }

    private static String labelOf(IBaseResource resource) {
        String type = resource.fhirType();
        String id = idPartOf(resource);
        return id.isEmpty() ? type : type + "/" + id;
    }
}
