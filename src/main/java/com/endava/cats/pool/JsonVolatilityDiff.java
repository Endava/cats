package com.endava.cats.pool;

import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Pure JSON flattening and multiset path diffing used by {@link VolatileFieldRegistry}.
 * Object keys are joined with {@code .} and array indices collapse to {@code []}; unordered arrays are compared
 * as multisets per normalized path so element permutation noise does not trigger false volatility.
 */
final class JsonVolatilityDiff {
    static final int MAX_BODY_LENGTH = 32_768;
    private static final int MAX_DEPTH = 16;

    private JsonVolatilityDiff() {
    }

    /**
     * Parses a JSON object or array body into normalized path multisets.
     *
     * @param body raw JSON response body
     * @return map of normalized JSON path to value-token multiset, or empty when not a valid JSON container
     */
    static Optional<Map<String, Map<String, Integer>>> flatten(String body) {
        return parseContainer(body).map(root -> {
            Map<String, Map<String, Integer>> result = new LinkedHashMap<>();
            collect("$", root, 0, result);
            return result;
        });
    }

    /**
     * Diffs two flattened JSON snapshots into differing and equal normalized paths.
     *
     * @param first  earlier snapshot
     * @param second later snapshot
     * @return differing and equal paths across the union of both snapshots
     */
    static DiffResult diff(Map<String, Map<String, Integer>> first, Map<String, Map<String, Integer>> second) {
        Set<String> allPaths = new LinkedHashSet<>(first.keySet());
        allPaths.addAll(second.keySet());
        Set<String> differing = new LinkedHashSet<>();
        Set<String> equal = new LinkedHashSet<>();
        for (String path : allPaths) {
            if (Objects.equals(first.get(path), second.get(path))) {
                equal.add(path);
            } else {
                differing.add(path);
            }
        }
        return new DiffResult(Set.copyOf(differing), Set.copyOf(equal));
    }

    /**
     * Flattens and diffs two JSON bodies.
     *
     * @param firstBody  earlier JSON body
     * @param secondBody later JSON body
     * @return diff result when both bodies are valid JSON containers
     */
    static Optional<DiffResult> diffBodies(String firstBody, String secondBody) {
        Optional<Map<String, Map<String, Integer>>> first = flatten(firstBody);
        Optional<Map<String, Map<String, Integer>>> second = flatten(secondBody);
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
        return parseContainer(body).map(root -> {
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

    /**
     * Extracts the leaf property name from a normalized JSON path.
     *
     * @param normalizedPath normalized JSON path
     * @return leaf key without array brackets, or empty string
     */
    static String leafKey(String normalizedPath) {
        String stripped = normalizedPath;
        while (stripped.endsWith("[]")) {
            stripped = stripped.substring(0, stripped.length() - 2);
        }
        int lastDot = stripped.lastIndexOf('.');
        if (lastDot >= 0 && lastDot + 1 < stripped.length()) {
            return stripped.substring(lastDot + 1);
        }
        return stripped.startsWith("$") ? stripped.substring(1) : stripped;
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

    private static Optional<JsonElement> parseContainer(String body) {
        if (StringUtils.isBlank(body) || body.length() > MAX_BODY_LENGTH) {
            return Optional.empty();
        }
        String trimmed = body.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return Optional.empty();
        }
        try {
            JsonElement parsed = JsonUtils.JSON_STRICT_PARSER.fromJson(trimmed, JsonElement.class);
            if (parsed == null || (!parsed.isJsonObject() && !parsed.isJsonArray())) {
                return Optional.empty();
            }
            return Optional.of(parsed);
        } catch (JsonParseException | IllegalStateException _) {
            return Optional.empty();
        }
    }

    private static void collect(String path, JsonElement element, int depth, Map<String, Map<String, Integer>> out) {
        if (depth > MAX_DEPTH) {
            return;
        }
        if (element == null || element.isJsonNull()) {
            addToken(out, path, "null");
        } else if (element instanceof JsonPrimitive primitive) {
            addToken(out, path, primitiveToken(primitive));
        } else if (element instanceof JsonArray array) {
            collectArray(path, array, depth, out);
        } else if (element instanceof JsonObject object) {
            collectObject(path, object, depth, out);
        }
    }

    private static void collectArray(String path, JsonArray array, int depth, Map<String, Map<String, Integer>> out) {
        if (array.isEmpty()) {
            addToken(out, path, "arr:empty");
            return;
        }
        String itemPath = path + "[]";
        for (JsonElement item : array) {
            collect(itemPath, item, depth + 1, out);
        }
    }

    private static void collectObject(String path, JsonObject object, int depth, Map<String, Map<String, Integer>> out) {
        if (object.isEmpty()) {
            addToken(out, path, "obj:empty");
            return;
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            collect(path + "." + entry.getKey(), entry.getValue(), depth + 1, out);
        }
    }

    private static void collectPrimitiveStrings(String path, JsonElement element, int depth,
                                                Map<String, Set<String>> out) {
        if (depth > MAX_DEPTH || element == null || element.isJsonNull()) {
            return;
        }
        if (element instanceof JsonPrimitive primitive) {
            out.computeIfAbsent(path, _ -> new LinkedHashSet<>()).add(primitive.getAsString());
        } else if (element instanceof JsonArray array) {
            String itemPath = path + "[]";
            for (JsonElement item : array) {
                collectPrimitiveStrings(itemPath, item, depth + 1, out);
            }
        } else if (element instanceof JsonObject object) {
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                collectPrimitiveStrings(path + "." + entry.getKey(), entry.getValue(), depth + 1, out);
            }
        }
    }

    private static String primitiveToken(JsonPrimitive primitive) {
        if (primitive.isBoolean()) {
            return "bool:" + primitive.getAsBoolean();
        }
        if (primitive.isNumber()) {
            try {
                BigDecimal bd = primitive.getAsBigDecimal();
                String normalized = BigDecimal.ZERO.compareTo(bd) == 0 ? "0" : bd.stripTrailingZeros().toPlainString();
                return "num:" + normalized;
            } catch (NumberFormatException _) {
                return "num:" + primitive.getAsString();
            }
        }
        return "str:" + primitive.getAsString();
    }

    private static void addToken(Map<String, Map<String, Integer>> out, String path, String token) {
        out.computeIfAbsent(path, _ -> new LinkedHashMap<>()).merge(token, 1, Integer::sum);
    }

    record DiffResult(Set<String> differingPaths, Set<String> equalPaths) {
    }
}
