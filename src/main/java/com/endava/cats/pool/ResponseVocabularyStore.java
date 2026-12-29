package com.endava.cats.pool;

import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Passively mines bounded scalar response vocabularies (such as language codes, category slugs,
 * country codes, or domain statuses) from 2XX JSON responses so downstream fuzzers and mutators
 * can exercise realistic domain values in sibling query, form, and body fields.
 */
final class ResponseVocabularyStore {
    static final int MAX_KEYS = 200;
    static final int MAX_VALUES_PER_KEY = 64;
    static final int MAX_ITEMS_PER_RESPONSE = 100;
    static final int MAX_SCALAR_LENGTH = 64;

    private static final Pattern CAMEL_OR_DELIMITER_SPLIT = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|[_\\-.\\s]+");
    private static final Set<String> HIGH_PRIORITY_CODE_KEYS = Set.of(
            "longcode", "code", "iso", "iso2", "iso3", "locale", "slug", "key", "abbr", "abbreviation", "symbol", "tag");
    private static final Set<String> SECONDARY_IDENTIFYING_KEYS = Set.of(
            "name", "type", "status", "label", "value", "category", "role", "region", "currency");
    private static final Set<String> STOP_TOKENS = Set.of(
            "list", "item", "items", "data", "text", "value", "values", "field", "param", "input", "body", "request",
            "default", "preferred", "target", "source", "primary", "secondary", "alt", "alternate", "other", "filter");

    private final Map<String, LinkedHashSet<Object>> valuesByKey = new LinkedHashMap<>();

    void record(String relativePath, String responseBody) {
        if (StringUtils.isBlank(responseBody)) {
            return;
        }
        String trimmed = responseBody.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return;
        }
        JsonElement root = parseSilently(trimmed);
        if (root == null) {
            return;
        }
        Set<String> pathNouns = extractNounForms(ResourceSemanticNaming.lastRawResourceSegment(relativePath));
        recordElement(root, pathNouns);
    }

    List<Object> valuesForField(String fieldName) {
        if (StringUtils.isBlank(fieldName) || valuesByKey.isEmpty()) {
            return List.of();
        }
        String leaf = extractLeafName(fieldName);
        String normalized = ResourceSemanticNaming.normalize(leaf);
        LinkedHashSet<Object> matched = new LinkedHashSet<>();

        addValuesForKey(normalized, matched);
        for (String form : WordUtils.nounForms(normalized)) {
            addValuesForKey(form, matched);
        }
        if (matched.isEmpty()) {
            addTokenMatches(leaf, matched);
        }
        return List.copyOf(matched);
    }

    void clear() {
        valuesByKey.clear();
    }

    private void recordElement(JsonElement element, Set<String> pathNouns) {
        if (element.isJsonArray()) {
            recordArray(element.getAsJsonArray(), pathNouns);
        } else if (element.isJsonObject()) {
            recordObject(element.getAsJsonObject(), pathNouns, true);
        }
    }

    private void recordArray(JsonArray array, Set<String> nouns) {
        int limit = Math.min(array.size(), MAX_ITEMS_PER_RESPONSE);
        for (int i = 0; i < limit; i++) {
            JsonElement item = array.get(i);
            if (item != null && item.isJsonObject()) {
                recordObject(item.getAsJsonObject(), nouns, false);
            } else if (item != null && item.isJsonPrimitive()) {
                extractReusableScalar(item.getAsJsonPrimitive())
                        .ifPresent(scalar -> nouns.forEach(noun -> putValue(noun, scalar)));
            }
        }
    }

    private void recordObject(JsonObject object, Set<String> nouns, boolean descendArrays) {
        List<Map.Entry<String, Object>> highPriority = new ArrayList<>();
        List<Map.Entry<String, Object>> secondary = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            if (key == null || key.startsWith("_") || value == null || value.isJsonNull()) {
                continue;
            }
            if (value.isJsonPrimitive()) {
                classifyPrimitive(key, value.getAsJsonPrimitive(), highPriority, secondary);
            } else if (descendArrays && value.isJsonArray()) {
                Set<String> childNouns = new LinkedHashSet<>(extractNounForms(key));
                childNouns.addAll(nouns);
                recordArray(value.getAsJsonArray(), childNouns);
            }
        }
        highPriority.sort(Comparator.comparingInt(entry -> "longcode".equals(entry.getKey()) ? 0 : 1));
        indexEntries(highPriority, nouns, true);
        indexEntries(secondary, nouns, false);
    }

    private void classifyPrimitive(String key, JsonPrimitive primitive,
                                   List<Map.Entry<String, Object>> highPriority,
                                   List<Map.Entry<String, Object>> secondary) {
        Optional<Object> scalar = extractReusableScalar(primitive);
        if (scalar.isEmpty() || isSensitiveKey(key)) {
            return;
        }
        String normalized = ResourceSemanticNaming.normalize(key);
        if (normalized.isEmpty()) {
            return;
        }
        putValue(normalized, scalar.get());
        if (isHighPriorityCodeKey(normalized)) {
            highPriority.add(Map.entry(normalized, scalar.get()));
        } else if (SECONDARY_IDENTIFYING_KEYS.contains(normalized)) {
            secondary.add(Map.entry(normalized, scalar.get()));
        }
    }

    private void indexEntries(List<Map.Entry<String, Object>> entries, Set<String> nouns, boolean indexOnBareNoun) {
        for (Map.Entry<String, Object> entry : entries) {
            String propKey = entry.getKey();
            Object scalar = entry.getValue();
            for (String noun : nouns) {
                if (indexOnBareNoun || isShortSingleToken(scalar)) {
                    putValue(noun, scalar);
                }
                putValue(noun + propKey, scalar);
                if (propKey.endsWith("code") && !"code".equals(propKey)) {
                    putValue(noun + "code", scalar);
                }
            }
        }
    }

    private void addTokenMatches(String leaf, LinkedHashSet<Object> matched) {
        String[] rawTokens = CAMEL_OR_DELIMITER_SPLIT.split(leaf);
        if (rawTokens.length < 2) {
            return;
        }
        for (int i = rawTokens.length - 1; i >= 0; i--) {
            String token = ResourceSemanticNaming.normalize(rawTokens[i]);
            if (token.length() < 4 || STOP_TOKENS.contains(token)) {
                continue;
            }
            addValuesForKey(token, matched);
            for (String form : WordUtils.nounForms(token)) {
                addValuesForKey(form, matched);
            }
        }
    }

    private void addValuesForKey(String key, LinkedHashSet<Object> target) {
        if (StringUtils.isBlank(key)) {
            return;
        }
        LinkedHashSet<Object> stored = valuesByKey.get(key);
        if (stored != null) {
            target.addAll(stored);
        }
    }

    private void putValue(String key, Object value) {
        if (StringUtils.isBlank(key) || value == null) {
            return;
        }
        LinkedHashSet<Object> bucket = valuesByKey.get(key);
        if (bucket == null) {
            if (valuesByKey.size() >= MAX_KEYS) {
                return;
            }
            bucket = new LinkedHashSet<>();
            valuesByKey.put(key, bucket);
        }
        if (bucket.size() < MAX_VALUES_PER_KEY) {
            bucket.add(value);
        }
    }

    private static Optional<Object> extractReusableScalar(JsonPrimitive primitive) {
        if (primitive.isBoolean()) {
            return Optional.empty();
        }
        if (primitive.isNumber()) {
            return Optional.of(ResourceSemanticNaming.primitiveValue(primitive));
        }
        String raw = primitive.getAsString();
        if (StringUtils.isBlank(raw) || raw.length() > MAX_SCALAR_LENGTH) {
            return Optional.empty();
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("<") || trimmed.startsWith("{") || trimmed.startsWith("[")
                || containsLineBreakOrTab(trimmed)) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    private static boolean containsLineBreakOrTab(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t') {
                return true;
            }
        }
        return false;
    }

    private static boolean isSensitiveKey(String key) {
        return SensitiveDataPolicy.isSensitiveHeader(key, Set.of(), false)
                || SensitiveDataPolicy.isSensitiveQueryParam(key, Set.of(), false);
    }

    private static boolean isHighPriorityCodeKey(String normalized) {
        return HIGH_PRIORITY_CODE_KEYS.contains(normalized)
                || normalized.endsWith("code")
                || normalized.endsWith("slug")
                || normalized.endsWith("locale");
    }

    private static boolean isShortSingleToken(Object scalar) {
        if (!(scalar instanceof String text)) {
            return true;
        }
        return text.length() <= 24 && text.indexOf(' ') < 0;
    }

    private static Set<String> extractNounForms(String segment) {
        String normalized = ResourceSemanticNaming.normalize(segment);
        if (normalized.length() < 3) {
            return Set.of();
        }
        return WordUtils.nounForms(normalized);
    }

    private static String extractLeafName(String fieldPath) {
        int hashIndex = fieldPath.lastIndexOf('#');
        int dotIndex = fieldPath.lastIndexOf('.');
        int cut = Math.max(hashIndex, dotIndex);
        String leaf = cut >= 0 ? fieldPath.substring(cut + 1) : fieldPath;
        return leaf.replace("[]", "").trim();
    }

    private static JsonElement parseSilently(String json) {
        try {
            return JsonUtils.parseAsJsonElement(json);
        } catch (RuntimeException _) {
            return null;
        }
    }
}
