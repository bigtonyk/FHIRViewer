package com.spiraleyes.fhirviewer.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import org.hl7.fhir.instance.model.api.IBaseResource;

import com.spiraleyes.fhirviewer.model.LoadedResource;
import com.spiraleyes.fhirviewer.service.FhirFieldDiff.FieldChange;

/**
 * Compares two FHIR resources field by field through {@link FhirFieldDiff}.
 *
 * <p>Both sides are rendered as JSON with the same {@link FhirService} serializer the
 * viewer already uses, so a local file and a resource read from a server are compared in
 * the same shape, and formatting never counts as a difference.</p>
 */
public final class ResourceComparison {

    private final FhirService fhirService;

    public ResourceComparison(FhirService fhirService) {
        this.fhirService = Objects.requireNonNull(fhirService, "fhirService");
    }

    /** Compares two resources and returns one row per changed field. */
    public List<FieldChange> compareResources(IBaseResource left, IBaseResource right) {
        if (left == null || right == null) {
            throw new IllegalArgumentException("Both resources are required.");
        }
        return compareJson(fhirService.toJson(left), fhirService.toJson(right));
    }

    /** Compares two resources that are already rendered as JSON text. */
    public List<FieldChange> compareJson(String leftJson, String rightJson) {
        return FhirFieldDiff.compareJson(leftJson, rightJson);
    }

    /** Opens two local files and compares their resources. */
    public List<FieldChange> compareFiles(Path leftFile, Path rightFile) {
        Objects.requireNonNull(leftFile, "leftFile");
        Objects.requireNonNull(rightFile, "rightFile");
        LoadedResource left = fhirService.openFile(leftFile);
        LoadedResource right = fhirService.openFile(rightFile);
        return compareResources(left.getResource(), right.getResource());
    }
}
