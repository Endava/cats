package com.endava.cats.openapi.overlay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Parses and navigates canonical bracket-notation JSONPath strings emitted by Jayway's {@code Option.AS_PATH_LIST}
 * (for example {@code $['paths']['/pets']['get']['responses']} or {@code $['servers'][0]}).
 */
final class CanonicalJsonPath {
    private final List<Segment> segments;

    private CanonicalJsonPath(List<Segment> segments) {
        this.segments = List.copyOf(segments);
    }

    sealed interface Segment permits PropertySegment, IndexSegment {
    }

    record PropertySegment(String name) implements Segment {
    }

    record IndexSegment(int index) implements Segment {
    }

    static CanonicalJsonPath parse(String canonicalPath) {
        if (canonicalPath == null || !canonicalPath.startsWith("$")) {
            throw new IllegalArgumentException("Expected canonical JSONPath starting with '$': " + canonicalPath);
        }
        List<Segment> parsed = new ArrayList<>();
        int cursor = 1;
        while (cursor < canonicalPath.length()) {
            if (canonicalPath.charAt(cursor) != '[') {
                throw new IllegalArgumentException("Unexpected token at index %d in path: %s".formatted(cursor, canonicalPath));
            }
            ParseStep step = readBracketSegment(canonicalPath, cursor);
            parsed.add(step.segment());
            cursor = step.nextCursor();
        }
        return new CanonicalJsonPath(parsed);
    }

    boolean isRoot() {
        return segments.isEmpty();
    }

    Optional<Segment> lastSegment() {
        return segments.isEmpty() ? Optional.empty() : Optional.of(segments.getLast());
    }

    String parentPathKey() {
        if (segments.size() <= 1) {
            return "$";
        }
        StringBuilder sb = new StringBuilder("$");
        for (int i = 0; i < segments.size() - 1; i++) {
            sb.append(formatSegment(segments.get(i)));
        }
        return sb.toString();
    }

    Optional<JsonNode> resolve(JsonNode root) {
        JsonNode current = root;
        for (Segment segment : segments) {
            current = stepInto(current, segment);
            if (current == null) {
                return Optional.empty();
            }
        }
        return Optional.ofNullable(current);
    }

    Optional<JsonNode> resolveParent(JsonNode root) {
        if (segments.isEmpty()) {
            return Optional.empty();
        }
        JsonNode current = root;
        for (int i = 0; i < segments.size() - 1; i++) {
            current = stepInto(current, segments.get(i));
            if (current == null) {
                return Optional.empty();
            }
        }
        return Optional.ofNullable(current);
    }

    private static JsonNode stepInto(JsonNode node, Segment segment) {
        return switch (segment) {
            case PropertySegment(String name) -> node instanceof ObjectNode obj ? obj.get(name) : null;
            case IndexSegment(int index) -> node instanceof ArrayNode arr && index >= 0 && index < arr.size()
                    ? arr.get(index) : null;
        };
    }

    private static String formatSegment(Segment segment) {
        return switch (segment) {
            case PropertySegment(String name) -> "['" + name + "']";
            case IndexSegment(int index) -> "[" + index + "]";
        };
    }

    private record ParseStep(Segment segment, int nextCursor) {
    }

    private static ParseStep readBracketSegment(String path, int openBracket) {
        int start = openBracket + 1;
        if (start >= path.length()) {
            throw new IllegalArgumentException("Unclosed bracket in path: " + path);
        }
        char first = path.charAt(start);
        if (first == '\'' || first == '"') {
            return readQuotedProperty(path, start, first);
        }
        return readArrayIndex(path, start);
    }

    private static ParseStep readQuotedProperty(String path, int quoteStart, char quote) {
        int closeBracket = findClosingQuoteBracket(path, quoteStart + 1, quote);
        if (closeBracket < 0) {
            throw new IllegalArgumentException("Unclosed quoted segment in path: " + path);
        }
        String rawKey = path.substring(quoteStart + 1, closeBracket - 1);
        return new ParseStep(new PropertySegment(rawKey), closeBracket + 1);
    }

    private static int findClosingQuoteBracket(String path, int from, char quote) {
        for (int i = from; i < path.length() - 1; i++) {
            if (path.charAt(i) == quote && path.charAt(i + 1) == ']'
                    && (i + 2 == path.length() || path.charAt(i + 2) == '[')) {
                return i + 1;
            }
        }
        return -1;
    }

    private static ParseStep readArrayIndex(String path, int start) {
        int close = path.indexOf(']', start);
        if (close < 0) {
            throw new IllegalArgumentException("Unclosed index segment in path: " + path);
        }
        int index = Integer.parseInt(path.substring(start, close).trim());
        return new ParseStep(new IndexSegment(index), close + 1);
    }
}
