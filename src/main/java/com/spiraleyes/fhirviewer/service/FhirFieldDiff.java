package com.spiraleyes.fhirviewer.service;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Compares two FHIR resources as JSON trees and returns one row per changed field.
 *
 * <p>Paths use the resource tree's style, starting with the resource type, for example
 * {@code Patient.name[0].family}. Arrays compare by index. Primitive values show as
 * readable text; objects and arrays show as short compact JSON. This class is pure: it
 * does no network or UI work so every rule can be tested directly.</p>
 */
public final class FhirFieldDiff {

    /** What happened to one field. */
    public enum ChangeKind {
        ADDED, REMOVED, CHANGED
    }

    /**
     * One changed field.
     *
     * @param path     field path, for example {@code Patient.name[0].family}
     * @param kind     added, removed or changed
     * @param oldValue old readable value, empty for an added field
     * @param newValue new readable value, empty for a removed field
     */
    public record FieldChange(String path, ChangeKind kind, String oldValue, String newValue) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_VALUE_CHARS = 120;

    private FhirFieldDiff() {
    }

    /** Parses two JSON documents and compares them. */
    public static List<FieldChange> compareJson(String oldJson, String newJson) {
        if (oldJson == null || newJson == null
                || oldJson.isBlank() || newJson.isBlank()) {
            throw new IllegalArgumentException("Both resources must be valid JSON.");
        }
        try {
            return compare(MAPPER.readTree(oldJson), MAPPER.readTree(newJson));
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Both resources must be valid JSON.", invalid);
        }
    }

    /** Compares two parsed JSON trees. */
    public static List<FieldChange> compare(JsonNode oldRoot, JsonNode newRoot) {
        if (oldRoot == null || newRoot == null) {
            throw new IllegalArgumentException("Both resources are required.");
        }
        List<FieldChange> changes = new ArrayList<>();
        String prefix = rootPath(oldRoot, newRoot);
        compareNodes(prefix, oldRoot, newRoot, changes);
        return changes;
    }

    private static String rootPath(JsonNode oldRoot, JsonNode newRoot) {
        for (JsonNode root : List.of(oldRoot, newRoot)) {
            if (root.isObject() && root.hasNonNull("resourceType")
                    && root.get("resourceType").isTextual()) {
                return root.get("resourceType").asText();
            }
        }
        return "(root)";
    }

    private static void compareNodes(String path, JsonNode oldNode, JsonNode newNode,
            List<FieldChange> changes) {
        if (oldNode == null || oldNode.isMissingNode()) {
            changes.add(new FieldChange(path, ChangeKind.ADDED, "", summarize(newNode)));
            return;
        }
        if (newNode == null || newNode.isMissingNode()) {
            changes.add(new FieldChange(path, ChangeKind.REMOVED, summarize(oldNode), ""));
            return;
        }
        if (oldNode.isObject() && newNode.isObject()) {
            compareObjects(path, oldNode, newNode, changes);
            return;
        }
        if (oldNode.isArray() && newNode.isArray()) {
            compareArrays(path, oldNode, newNode, changes);
            return;
        }
        if (!oldNode.equals(newNode)) {
            changes.add(new FieldChange(path, ChangeKind.CHANGED,
                    summarize(oldNode), summarize(newNode)));
        }
    }

    private static void compareObjects(String path, JsonNode oldObject, JsonNode newObject,
            List<FieldChange> changes) {
        Iterator<Map.Entry<String, JsonNode>> fields = oldObject.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey();
            String childPath = path.isEmpty() ? name : path + "." + name;
            if (newObject.has(name)) {
                compareNodes(childPath, field.getValue(), newObject.get(name), changes);
            } else {
                changes.add(new FieldChange(childPath, ChangeKind.REMOVED,
                        summarize(field.getValue()), ""));
            }
        }
        Iterator<Map.Entry<String, JsonNode>> newFields = newObject.fields();
        while (newFields.hasNext()) {
            Map.Entry<String, JsonNode> field = newFields.next();
            if (!oldObject.has(field.getKey())) {
                String childPath = path.isEmpty() ? field.getKey()
                        : path + "." + field.getKey();
                changes.add(new FieldChange(childPath, ChangeKind.ADDED, "",
                        summarize(field.getValue())));
            }
        }
    }

    private static void compareArrays(String path, JsonNode oldArray, JsonNode newArray,
            List<FieldChange> changes) {
        int max = Math.max(oldArray.size(), newArray.size());
        for (int index = 0; index < max; index++) {
            String itemPath = path + "[" + index + "]";
            if (index >= oldArray.size()) {
                changes.add(new FieldChange(itemPath, ChangeKind.ADDED, "",
                        summarize(newArray.get(index))));
            } else if (index >= newArray.size()) {
                changes.add(new FieldChange(itemPath, ChangeKind.REMOVED,
                        summarize(oldArray.get(index)), ""));
            } else {
                compareNodes(itemPath, oldArray.get(index), newArray.get(index), changes);
            }
        }
    }

    private static String summarize(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "null";
        }
        String text = node.isValueNode() ? node.asText() : node.toString();
        if (text.length() > MAX_VALUE_CHARS) {
            return text.substring(0, MAX_VALUE_CHARS - 3) + "...";
        }
        return text;
    }
}
