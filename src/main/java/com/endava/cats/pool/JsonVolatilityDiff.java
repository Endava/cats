package com.endava.cats.pool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Facade for JSON path formatting, 2-way structural volatility diffing, and 3-way persistence checks used by
 * {@link VolatileFieldRegistry}. Delegates snapshot building to {@link JsonSnapshot}, array element pairing to
 * {@link JsonSnapshotMatcher}, and 3-way persistence comparison to {@link JsonPersistentDiff}.
 */
final class JsonVolatilityDiff {
    static final int MAX_BODY_LENGTH = JsonSnapshot.MAX_BODY_LENGTH;

    private JsonVolatilityDiff() {
    }

    /**
     * Parses a JSON object or array body into a canonical snapshot bounded by {@link #MAX_BODY_LENGTH}.
     *
     * @param body raw JSON response body
     * @return canonical snapshot, or empty when not a valid JSON container within the passive size bound
     */
    static Optional<JsonSnapshot.SnapshotNode> snapshot(String body) {
        return JsonSnapshot.parse(body, MAX_BODY_LENGTH);
    }

    /**
     * Parses a complete JSON object or array body into a canonical snapshot without the passive cache length bound.
     *
     * @param body raw JSON response body
     * @return canonical snapshot, or empty when not a valid JSON container
     */
    static Optional<JsonSnapshot.SnapshotNode> snapshotFull(String body) {
        return JsonSnapshot.parse(body, Integer.MAX_VALUE);
    }

    /**
     * Diffs two canonical JSON snapshots into differing, equal, and volatility-candidate normalized paths.
     *
     * @param first  earlier snapshot
     * @param second later snapshot
     * @return differing, equal, and paired volatility-candidate paths across both snapshots
     */
    static DiffResult diff(JsonSnapshot.SnapshotNode first, JsonSnapshot.SnapshotNode second) {
        Set<String> differing = new LinkedHashSet<>();
        Set<String> unmatchedDiffering = new LinkedHashSet<>();
        Set<String> equal = new LinkedHashSet<>();
        diffNode("$", first, second, new DiffContext(differing, unmatchedDiffering, equal));
        Set<String> allDiffering = new LinkedHashSet<>(differing);
        allDiffering.addAll(unmatchedDiffering);
        equal.removeAll(allDiffering);
        return new DiffResult(Set.copyOf(allDiffering), Set.copyOf(equal), Set.copyOf(differing));
    }

    /**
     * Performs a 3-way structural comparison of {@code beforeBody}, {@code afterBody}, and {@code probeBody}
     * pivoted on the shared {@code afterBody} snapshot tree.
     *
     * @param beforeBody  response body before the repeated operation
     * @param afterBody   response body after the repeated operation
     * @param probeBody   response body from an immediate follow-up confirmation read
     * @param ignoredPath predicate matching paths already known to be write-volatile before the confirmation read
     * @return persistent differing paths, or empty if any body is not a valid JSON container
     */
    static Optional<Set<String>> persistentDiffs(String beforeBody, String afterBody, String probeBody,
                                                 Predicate<String> ignoredPath) {
        return JsonPersistentDiff.persistentDiffs(beforeBody, afterBody, probeBody, ignoredPath);
    }

    /**
     * Parses and diffs two JSON bodies.
     *
     * @param firstBody  earlier JSON body
     * @param secondBody later JSON body
     * @return diff result when both bodies are valid JSON containers
     */
    static Optional<DiffResult> diffBodies(String firstBody, String secondBody) {
        Optional<JsonSnapshot.SnapshotNode> first = snapshotFull(firstBody);
        Optional<JsonSnapshot.SnapshotNode> second = snapshotFull(secondBody);
        if (first.isEmpty() || second.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(diff(first.get(), second.get()));
    }

    /**
     * Collects primitive string values grouped by normalized JSON path for server-generated field checks.
     *
     * @param body raw JSON body
     * @return map of normalized path to observed primitive strings
     */
    static Map<String, Set<String>> primitiveStringsByPath(String body) {
        return JsonSnapshot.parseContainer(body, MAX_BODY_LENGTH).map(root -> {
            Map<String, Set<String>> values = new LinkedHashMap<>();
            collectPrimitiveStrings("$", root, 0, values);
            return values;
        }).orElseGet(Map::of);
    }

    /**
     * Collects all canonicalized primitive values occurring anywhere in a JSON body.
     *
     * @param body raw JSON body
     * @return set of normalized primitive strings
     */
    static Set<String> allPrimitiveStrings(String body) {
        return primitiveStringsByPath(body).values().stream()
                .flatMap(Set::stream)
                .map(JsonVolatilityDiff::canonicalComparable)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Checks whether a response value is a strict prefix truncation of any value sent at the same path.
     *
     * @param responseValue returned value
     * @param sentValues    values sent at the same path
     * @return {@code true} when {@code responseValue} is a non-empty strict prefix of a sent value
     */
    static boolean isPrefixTruncation(String responseValue, Set<String> sentValues) {
        if (StringUtils.isBlank(responseValue) || sentValues == null || sentValues.isEmpty()) {
            return false;
        }
        String returned = responseValue.trim().toLowerCase(Locale.ROOT);
        return sentValues.stream()
                .filter(StringUtils::isNotBlank)
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .anyMatch(sent -> sent.length() > returned.length() && sent.startsWith(returned));
    }

    /**
     * Normalizes a field name or JSON path to start with {@code $}.
     *
     * @param rawPath raw field name (e.g. {@code lastSeen}) or JSON path (e.g. {@code $.items[].lastSeen})
     * @return normalized JSON path or empty string if blank
     */
    static String normalizePath(String rawPath) {
        if (StringUtils.isBlank(rawPath)) {
            return "";
        }
        String trimmed = rawPath.trim();
        return trimmed.startsWith("$") ? trimmed : "$." + trimmed;
    }

    static boolean isSyntheticLengthPath(String path) {
        return path != null && path.endsWith("#length");
    }

    /**
     * Extracts the leaf property name from a normalized JSON path.
     *
     * @param normalizedPath normalized JSON path
     * @return leaf key without array brackets, or empty string
     */
    static String leafKey(String normalizedPath) {
        if (isSyntheticLengthPath(normalizedPath)) {
            return "";
        }
        String stripped = stripTrailingArraySegments(normalizedPath);
        if (stripped.endsWith("']")) {
            int bracketStart = findMatchingBracketKeyStart(stripped);
            if (bracketStart >= 0) {
                return unescapeBracketKey(stripped.substring(bracketStart + 2, stripped.length() - 2));
            }
        }
        int lastDot = stripped.lastIndexOf('.');
        if (lastDot >= 0 && lastDot + 1 < stripped.length()) {
            return stripped.substring(lastDot + 1);
        }
        return stripped.startsWith("$") ? stripped.substring(1) : stripped;
    }

    static String appendObjectKey(String parentPath, String key) {
        return isSimpleKey(key) ? parentPath + "." + key : parentPath + "['" + escapeBracketKey(key) + "']";
    }

    static String canonicalComparable(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        try {
            BigDecimal number = new BigDecimal(trimmed);
            return BigDecimal.ZERO.compareTo(number) == 0 ? "0" : number.stripTrailingZeros().toPlainString();
        } catch (NumberFormatException _) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
    }

    private static String stripTrailingArraySegments(String path) {
        String stripped = path;
        while (stripped.endsWith("[]")) {
            stripped = stripped.substring(0, stripped.length() - 2);
        }
        return stripped;
    }

    private static boolean isSimpleKey(String key) {
        if (key.isEmpty()) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch == '.' || ch == '[' || ch == ']' || ch == '\'' || ch == '"'
                    || ch == '\\' || ch == '$' || ch == '#' || Character.isWhitespace(ch)) {
                return false;
            }
        }
        return true;
    }

    private static String escapeBracketKey(String key) {
        return key.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String unescapeBracketKey(String escaped) {
        StringBuilder out = new StringBuilder(escaped.length());
        int i = 0;
        while (i < escaped.length()) {
            char ch = escaped.charAt(i++);
            out.append(ch == '\\' && i < escaped.length() ? escaped.charAt(i++) : ch);
        }
        return out.toString();
    }

    private static int findMatchingBracketKeyStart(String path) {
        for (int i = path.length() - 3; i >= 1; i--) {
            if (path.charAt(i) == '\'' && path.charAt(i - 1) == '[' && !isEscaped(path, i)) {
                return i - 1;
            }
        }
        return -1;
    }

    private static boolean isEscaped(String text, int index) {
        int backslashes = 0;
        for (int i = index - 1; i >= 0 && text.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
    }

    private static void diffNode(String path, JsonSnapshot.SnapshotNode first,
                                 JsonSnapshot.SnapshotNode second, DiffContext ctx) {
        if (first.canonicalKey().equals(second.canonicalKey())) {
            collectLeafPaths(path, first, ctx.equal());
            return;
        }
        switch (first) {
            case JsonSnapshot.Obj firstObj when second instanceof JsonSnapshot.Obj secondObj ->
                    diffObjects(path, firstObj, secondObj, ctx);
            case JsonSnapshot.Arr firstArr when second instanceof JsonSnapshot.Arr secondArr ->
                    diffArrays(path, firstArr, secondArr, ctx);
            default -> diffMismatchedNodes(path, first, second, ctx);
        }
    }

    private static void diffMismatchedNodes(String path, JsonSnapshot.SnapshotNode first,
                                            JsonSnapshot.SnapshotNode second, DiffContext ctx) {
        if (JsonSnapshot.isNonEmptyArray(first) || JsonSnapshot.isNonEmptyArray(second)) {
            ctx.differing().add(path + "#length");
        }
        collectLeafPaths(path, first, ctx.differing());
        collectLeafPaths(path, second, ctx.differing());
    }

    private static void diffObjects(String path, JsonSnapshot.Obj first, JsonSnapshot.Obj second, DiffContext ctx) {
        Set<String> allKeys = new LinkedHashSet<>(first.fields().keySet());
        allKeys.addAll(second.fields().keySet());
        for (String key : allKeys) {
            String childPath = appendObjectKey(path, key);
            JsonSnapshot.SnapshotNode firstVal = first.fields().get(key);
            JsonSnapshot.SnapshotNode secondVal = second.fields().get(key);
            if (firstVal == null || secondVal == null) {
                JsonSnapshot.SnapshotNode present = firstVal != null ? firstVal : secondVal;
                recordMissingSubtreeArrays(childPath, present, ctx.differing()::add);
                collectLeafPaths(childPath, present, ctx.differing());
            } else {
                diffNode(childPath, firstVal, secondVal, ctx);
            }
        }
    }

    private static void recordMissingSubtreeArrays(String path, JsonSnapshot.SnapshotNode presentNode,
                                                   Consumer<String> recorder) {
        switch (presentNode) {
            case JsonSnapshot.Arr _ -> recorder.accept(path + "#length");
            case JsonSnapshot.Obj obj -> obj.fields().forEach((key, value) ->
                    recordMissingSubtreeArrays(appendObjectKey(path, key), value, recorder));
            case JsonSnapshot.Primitive _ -> {
                // Primitive keys are already represented directly by collectLeafPaths
            }
        }
    }

    private static void diffArrays(String path, JsonSnapshot.Arr first, JsonSnapshot.Arr second, DiffContext ctx) {
        if (first.elements().size() != second.elements().size()) {
            ctx.differing().add(path + "#length");
        }
        String itemPath = path + "[]";
        Map<String, Deque<JsonSnapshot.SnapshotNode>> remainingSecond = new LinkedHashMap<>();
        for (JsonSnapshot.SnapshotNode item : second.elements()) {
            remainingSecond.computeIfAbsent(item.canonicalKey(), _ -> new ArrayDeque<>()).addLast(item);
        }
        List<JsonSnapshot.SnapshotNode> unmatchedFirst = matchExactElements(
                itemPath, first.elements(), remainingSecond, ctx.equal());
        List<JsonSnapshot.SnapshotNode> unmatchedSecond = remainingSecond.values().stream()
                .flatMap(Deque::stream).toList();
        diffUnmatchedArrayElements(itemPath, unmatchedFirst, unmatchedSecond, ctx);
    }

    private static List<JsonSnapshot.SnapshotNode> matchExactElements(
            String itemPath, List<JsonSnapshot.SnapshotNode> first,
            Map<String, Deque<JsonSnapshot.SnapshotNode>> remainingSecond, Set<String> equal) {
        List<JsonSnapshot.SnapshotNode> unmatched = new ArrayList<>();
        for (JsonSnapshot.SnapshotNode item : first) {
            Deque<JsonSnapshot.SnapshotNode> bucket = remainingSecond.get(item.canonicalKey());
            if (bucket != null && !bucket.isEmpty()) {
                bucket.removeFirst();
                collectLeafPaths(itemPath, item, equal);
            } else {
                unmatched.add(item);
            }
        }
        return unmatched;
    }

    private static void diffUnmatchedArrayElements(String itemPath, List<JsonSnapshot.SnapshotNode> first,
                                                   List<JsonSnapshot.SnapshotNode> second, DiffContext ctx) {
        diffUnmatchedObjects(itemPath,
                JsonSnapshot.filterNodes(first, JsonSnapshot.Obj.class),
                JsonSnapshot.filterNodes(second, JsonSnapshot.Obj.class), ctx);
        diffPositionally(itemPath,
                JsonSnapshot.filterNodes(first, JsonSnapshot.Arr.class),
                JsonSnapshot.filterNodes(second, JsonSnapshot.Arr.class), ctx);
        diffUnmatchedPrimitives(itemPath, first, second, ctx);
    }

    private static void diffUnmatchedPrimitives(String itemPath, List<JsonSnapshot.SnapshotNode> first,
                                                List<JsonSnapshot.SnapshotNode> second, DiffContext ctx) {
        boolean firstHasPrim = first.stream().anyMatch(JsonSnapshot.Primitive.class::isInstance);
        boolean secondHasPrim = second.stream().anyMatch(JsonSnapshot.Primitive.class::isInstance);
        if (firstHasPrim && secondHasPrim) {
            ctx.differing().add(itemPath);
        } else if (firstHasPrim || secondHasPrim) {
            ctx.unmatchedDiffering().add(itemPath);
        }
    }

    private static void diffUnmatchedObjects(String itemPath, List<JsonSnapshot.Obj> first,
                                             List<JsonSnapshot.Obj> second, DiffContext ctx) {
        JsonSnapshotMatcher.ObjectMatchResult match = JsonSnapshotMatcher.matchUnmatchedObjects(first, second);
        DiffContext replacementCtx = new DiffContext(ctx.unmatchedDiffering(), ctx.unmatchedDiffering(), ctx.equal());
        for (JsonSnapshotMatcher.ObjectPair pair : match.pairs()) {
            DiffContext targetCtx = JsonSnapshotMatcher.hasConflictingEntityId(pair.first(), pair.second())
                    ? replacementCtx : ctx;
            diffNode(itemPath, pair.first(), pair.second(), targetCtx);
        }
        match.unmatchedFirst().forEach(obj -> collectLeafPaths(itemPath, obj, ctx.unmatchedDiffering()));
        match.unmatchedSecond().forEach(obj -> collectLeafPaths(itemPath, obj, ctx.unmatchedDiffering()));
    }

    private static void diffPositionally(String itemPath, List<? extends JsonSnapshot.SnapshotNode> first,
                                         List<? extends JsonSnapshot.SnapshotNode> second, DiffContext ctx) {
        int paired = Math.min(first.size(), second.size());
        for (int i = 0; i < paired; i++) {
            diffNode(itemPath, first.get(i), second.get(i), ctx);
        }
        for (int i = paired; i < first.size(); i++) {
            collectLeafPaths(itemPath, first.get(i), ctx.unmatchedDiffering());
        }
        for (int i = paired; i < second.size(); i++) {
            collectLeafPaths(itemPath, second.get(i), ctx.unmatchedDiffering());
        }
    }

    private static void collectLeafPaths(String path, JsonSnapshot.SnapshotNode node, Set<String> out) {
        switch (node) {
            case JsonSnapshot.Primitive _ -> out.add(path);
            case JsonSnapshot.Obj obj -> {
                if (obj.fields().isEmpty()) {
                    out.add(path);
                    return;
                }
                obj.fields().forEach((key, value) -> collectLeafPaths(appendObjectKey(path, key), value, out));
            }
            case JsonSnapshot.Arr arr -> {
                if (arr.elements().isEmpty()) {
                    out.add(path);
                    return;
                }
                String itemPath = path + "[]";
                arr.elements().forEach(element -> collectLeafPaths(itemPath, element, out));
            }
        }
    }

    private static void collectPrimitiveStrings(String path, JsonElement element, int depth,
                                                Map<String, Set<String>> out) {
        if (depth > JsonSnapshot.MAX_DEPTH || element == null || element.isJsonNull()) {
            return;
        }
        if (element instanceof JsonPrimitive primitive) {
            out.computeIfAbsent(path, _ -> new LinkedHashSet<>()).add(primitive.getAsString());
        } else if (element instanceof JsonArray array) {
            String itemPath = path + "[]";
            array.forEach(item -> collectPrimitiveStrings(itemPath, item, depth + 1, out));
        } else if (element instanceof JsonObject object) {
            object.entrySet().forEach(entry ->
                    collectPrimitiveStrings(appendObjectKey(path, entry.getKey()), entry.getValue(), depth + 1, out));
        }
    }

    private record DiffContext(Set<String> differing, Set<String> unmatchedDiffering, Set<String> equal) {
    }

    record DiffResult(Set<String> differingPaths, Set<String> equalPaths, Set<String> volatileCandidatePaths) {
    }
}
