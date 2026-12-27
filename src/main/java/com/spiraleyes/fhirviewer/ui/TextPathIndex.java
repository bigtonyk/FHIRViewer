package com.spiraleyes.fhirviewer.ui;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Maps a character offset in a JSON or XML document to candidate tree paths, so a find
 * match can select the matching node in the resource tree.
 *
 * <p>JSON fields keep the element names of the resource, so the path is built from the
 * token stream ({@code Patient.name[0].family}). XML has no array indexes, so each element
 * yields two candidates, with and without an index ({@code Patient.address[0].city} and
 * {@code Patient.address.city}); the caller picks the one the tree actually contains.
 * Pure Java, no JavaFX, so the mapping rule can be tested directly.</p>
 */
final class TextPathIndex {

    private TextPathIndex() {
    }

    /**
     * Candidate tree paths for the JSON text at the given character offset. The first
     * candidate is the path of the deepest token at or before the offset.
     *
     * @return candidate paths, or an empty list when the text is not valid JSON
     */
    static List<String> jsonCandidatesAt(String text, int offset) {
        if (text == null || text.isBlank() || offset < 0) {
            return List.of();
        }
        String root = jsonRootType(text);
        List<Anchor> anchors = new ArrayList<>();
        try (JsonParser parser = new JsonFactory().createParser(text)) {
            Deque<Frame> stack = new ArrayDeque<>();
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                int start = (int) Math.max(0, parser.currentTokenLocation().getCharOffset());
                if (token == JsonToken.FIELD_NAME) {
                    Frame container = stack.peek();
                    if (container == null) {
                        continue;
                    }
                    container.pendingField = container.path.isEmpty()
                            ? parser.currentName()
                            : container.path + "." + parser.currentName();
                    anchors.add(new Anchor(start, List.of(container.pendingField)));
                    continue;
                }
                if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                    Frame container = stack.peek();
                    String path;
                    if (container == null) {
                        path = root;
                    } else {
                        path = container.nextValuePath();
                    }
                    anchors.add(new Anchor(start, List.of(path)));
                    stack.push(new Frame(path, token == JsonToken.START_ARRAY));
                    continue;
                }
                if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) {
                    if (!stack.isEmpty()) {
                        stack.pop();
                    }
                    continue;
                }
                Frame container = stack.peek();
                String path = container == null ? root : container.nextValuePath();
                anchors.add(new Anchor(start, List.of(path)));
            }
        } catch (IOException | RuntimeException unreadable) {
            // Edited or invalid JSON: no path mapping, but the text search still works.
            return List.of();
        }
        String found = root;
        for (Anchor anchor : anchors) {
            if (anchor.start() > offset) {
                break;
            }
            found = anchor.candidates().get(0);
        }
        return List.of(found);
    }

    /**
     * Candidate tree paths for the XML text at the given character offset.
     *
     * @return candidate paths (indexed first, then plain), or an empty list when the text
     *         has no enclosing element at that offset
     */
    static List<String> xmlCandidatesAt(String text, int offset) {
        if (text == null || text.isBlank() || offset < 0) {
            return List.of();
        }
        List<Anchor> anchors = new ArrayList<>();
        Deque<XmlFrame> stack = new ArrayDeque<>();
        int index = 0;
        while (index < text.length()) {
            int open = text.indexOf('<', index);
            if (open < 0) {
                break;
            }
            if (text.startsWith("<!--", open)) {
                int end = text.indexOf("-->", open + 4);
                index = end < 0 ? text.length() : end + 3;
                continue;
            }
            if (text.startsWith("<![CDATA[", open)) {
                int end = text.indexOf("]]>", open + 9);
                index = end < 0 ? text.length() : end + 3;
                continue;
            }
            if (text.startsWith("<?", open)) {
                int end = text.indexOf("?>", open + 2);
                index = end < 0 ? text.length() : end + 2;
                continue;
            }
            int close = findTagEnd(text, open + 1);
            if (close < 0) {
                break;
            }
            String inside = text.substring(open + 1, close);
            if (inside.startsWith("/")) {
                if (!stack.isEmpty()) {
                    stack.pop();
                }
                index = close + 1;
                continue;
            }
            boolean selfClosing = inside.endsWith("/");
            String tag = selfClosing ? inside.substring(0, inside.length() - 1) : inside;
            String name = tagName(tag);
            if (name.isEmpty()) {
                index = close + 1;
                continue;
            }
            XmlFrame parent = stack.peek();
            String path;
            List<String> candidates;
            if (parent == null) {
                path = name;
                candidates = List.of(name);
            } else {
                int occurrence = parent.siblingCounts.merge(name, 1, Integer::sum) - 1;
                String indexed = parent.path + "." + name + "[" + occurrence + "]";
                String plain = parent.path + "." + name;
                path = indexed;
                candidates = List.of(indexed, plain);
            }
            anchors.add(new Anchor(open, candidates));
            if (!selfClosing) {
                stack.push(new XmlFrame(path));
            }
            index = close + 1;
        }
        List<String> found = List.of();
        for (Anchor anchor : anchors) {
            if (anchor.start() > offset) {
                break;
            }
            found = anchor.candidates();
        }
        return found;
    }

    private record Anchor(int start, List<String> candidates) {
    }

    private static final class Frame {

        private final String path;
        private final boolean array;
        private int nextIndex;
        private String pendingField;

        private Frame(String path, boolean array) {
            this.path = path;
            this.array = array;
        }

        /** The path of the next value in this container, consuming a pending field. */
        private String nextValuePath() {
            if (array) {
                return path + "[" + nextIndex++ + "]";
            }
            String field = pendingField;
            pendingField = null;
            return field == null ? path : field;
        }
    }

    private static final class XmlFrame {

        private final String path;
        private final Map<String, Integer> siblingCounts = new HashMap<>();

        private XmlFrame(String path) {
            this.path = path;
        }
    }

    private static String jsonRootType(String text) {
        try {
            JsonNode root = new ObjectMapper().readTree(text);
            if (root != null && root.isObject() && root.hasNonNull("resourceType")) {
                return root.get("resourceType").asText();
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through to the neutral root name.
        }
        return "(root)";
    }

    /** The index of the {@code >} that closes the tag, skipping quoted attribute values. */
    private static int findTagEnd(String text, int from) {
        char quote = 0;
        for (int position = from; position < text.length(); position++) {
            char character = text.charAt(position);
            if (quote != 0) {
                if (character == quote) {
                    quote = 0;
                }
            } else if (character == '"' || character == '\'') {
                quote = character;
            } else if (character == '>') {
                return position;
            }
        }
        return -1;
    }

    private static String tagName(String tag) {
        int end = 0;
        while (end < tag.length()) {
            char character = tag.charAt(end);
            if (Character.isWhitespace(character) || character == '/') {
                break;
            }
            end++;
        }
        String name = tag.substring(0, end);
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }
}
