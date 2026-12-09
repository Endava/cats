package com.endava.cats.pool;

import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Canonical immutable JSON tree representation used for structural volatility diffing and 3-way persistence checks.
 */
final class JsonSnapshot {
    static final int MAX_BODY_LENGTH = 32_768;
    static final int MAX_DEPTH = 16;

    private JsonSnapshot() {
    }

    static Optional<SnapshotNode> parse(String body, int maxBodyLength) {
        return parseContainer(body, maxBodyLength).map(root -> toSnapshot(root, 0));
    }

    static Optional<JsonElement> parseContainer(String body, int maxBodyLength) {
        if (StringUtils.isBlank(body) || body.length() > maxBodyLength) {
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

    static <T extends SnapshotNode> List<T> filterNodes(List<SnapshotNode> nodes, Class<T> type) {
        return nodes.stream().filter(type::isInstance).map(type::cast).toList();
    }

    static boolean isNonEmptyArray(SnapshotNode node) {
        return node instanceof Arr arr && !arr.elements().isEmpty();
    }

    private static SnapshotNode toSnapshot(JsonElement element, int depth) {
        if (element == null || element.isJsonNull()) {
            return new Primitive("null");
        }
        if (element instanceof JsonPrimitive primitive) {
            return new Primitive(primitiveToken(primitive));
        }
        if (depth >= MAX_DEPTH) {
            return new Primitive("raw:" + element);
        }
        if (element instanceof JsonArray array) {
            return toArraySnapshot(array, depth);
        }
        return toObjectSnapshot(element.getAsJsonObject(), depth);
    }

    private static Arr toArraySnapshot(JsonArray array, int depth) {
        List<SnapshotNode> elements = new ArrayList<>(array.size());
        List<String> keys = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            SnapshotNode node = toSnapshot(item, depth + 1);
            elements.add(node);
            keys.add(node.canonicalKey());
        }
        keys.sort(Comparator.naturalOrder());
        StringBuilder canonical = new StringBuilder("A[");
        for (String key : keys) {
            canonical.append(key.length()).append(':').append(key).append(',');
        }
        return new Arr(List.copyOf(elements), canonical.append(']').toString());
    }

    private static Obj toObjectSnapshot(JsonObject object, int depth) {
        Map<String, SnapshotNode> fields = new TreeMap<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            fields.put(entry.getKey(), toSnapshot(entry.getValue(), depth + 1));
        }
        StringBuilder canonical = new StringBuilder("O{");
        fields.forEach((k, value) -> {
            String v = value.canonicalKey();
            canonical.append(k.length()).append(':').append(k).append('=')
                    .append(v.length()).append(':').append(v).append(',');
        });
        return new Obj(Map.copyOf(fields), canonical.append('}').toString());
    }

    private static String primitiveToken(JsonPrimitive primitive) {
        if (primitive.isBoolean()) {
            return "bool:" + primitive.getAsBoolean();
        }
        if (primitive.isNumber()) {
            return normalizedNumberToken(primitive);
        }
        return "str:" + primitive.getAsString();
    }

    private static String normalizedNumberToken(JsonPrimitive primitive) {
        try {
            BigDecimal bd = primitive.getAsBigDecimal();
            String normalized = BigDecimal.ZERO.compareTo(bd) == 0 ? "0" : bd.stripTrailingZeros().toPlainString();
            return "num:" + normalized;
        } catch (NumberFormatException _) {
            return "num:" + primitive.getAsString();
        }
    }

    sealed interface SnapshotNode permits Primitive, Obj, Arr {
        String canonicalKey();
    }

    record Primitive(String token) implements SnapshotNode {
        @Override
        public String canonicalKey() {
            return token;
        }
    }

    record Obj(Map<String, SnapshotNode> fields, String canonicalKey) implements SnapshotNode {
    }

    record Arr(List<SnapshotNode> elements, String canonicalKey) implements SnapshotNode {
    }
}
