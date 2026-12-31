package com.endava.cats.pool;

import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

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
    static final int MAX_FREE_TEXT_VALUES = 16;
    private static final int MIN_FREE_TEXT_LENGTH = 16;
    private static final int MAX_FREE_TEXT_LENGTH = 512;

    private static final Pattern CAMEL_OR_DELIMITER_SPLIT = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|[_\\-.\\s]+");
    private static final Set<String> HIGH_PRIORITY_CODE_KEYS = Set.of(
            "code", "iso", "iso2", "iso3", "cca2", "cca3", "iata", "icao",
            "locale", "slug", "key", "abbr", "abbreviation", "symbol", "tag");
    private static final Set<String> SECONDARY_IDENTIFYING_KEYS = Set.of(
            "name", "type", "status", "label", "value", "category", "role", "region", "currency");
    private static final Set<String> FREE_TEXT_KEYS = Set.of(
            "title", "description", "summary", "subject", "body", "comment",
            "content", "headline", "abstract", "caption", "excerpt", "note", "message");
    private static final Set<String> STOP_TOKENS = Set.of(
            "list", "item", "items", "data", "text", "value", "values", "field", "param", "input", "body", "request",
            "default", "preferred", "target", "source", "primary", "secondary", "alt", "alternate", "other", "filter");

    private final Map<String, LinkedHashSet<Object>> valuesByKey = new LinkedHashMap<>();
    private final LinkedHashSet<String> observedFreeText = new LinkedHashSet<>();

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

    List<String> observedFreeTextValues() {
        return List.copyOf(observedFreeText);
    }

    void clear() {
        valuesByKey.clear();
        observedFreeText.clear();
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
        Map<String, LinkedHashSet<Object>> highPriorityByKey = new LinkedHashMap<>();
        Map<String, LinkedHashSet<Object>> secondaryByKey = new LinkedHashMap<>();
        for (int i = 0; i < limit; i++) {
            JsonElement item = array.get(i);
            if (item != null && item.isJsonObject()) {
                collectObjectValues(item.getAsJsonObject(), nouns, false, highPriorityByKey, secondaryByKey);
            } else if (item != null && item.isJsonPrimitive()) {
                extractReusableScalar(item.getAsJsonPrimitive())
                        .ifPresent(scalar -> nouns.forEach(noun -> putValue(noun, scalar)));
            }
        }
        indexRankedGroups(highPriorityByKey, nouns, true);
        indexRankedGroups(secondaryByKey, nouns, false);
    }

    private void recordObject(JsonObject object, Set<String> nouns, boolean descendArrays) {
        Map<String, LinkedHashSet<Object>> highPriorityByKey = new LinkedHashMap<>();
        Map<String, LinkedHashSet<Object>> secondaryByKey = new LinkedHashMap<>();
        collectObjectValues(object, nouns, descendArrays, highPriorityByKey, secondaryByKey);
        indexRankedGroups(highPriorityByKey, nouns, true);
        indexRankedGroups(secondaryByKey, nouns, false);
    }

    private void collectObjectValues(JsonObject object, Set<String> nouns, boolean descendArrays,
                                     Map<String, LinkedHashSet<Object>> highPriorityByKey,
                                     Map<String, LinkedHashSet<Object>> secondaryByKey) {
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            if (key == null || key.startsWith("_") || value == null || value.isJsonNull()) {
                continue;
            }
            if (value.isJsonPrimitive()) {
                classifyPrimitive(key, value.getAsJsonPrimitive(), highPriorityByKey, secondaryByKey);
            } else if (descendArrays && value.isJsonArray()) {
                Set<String> childNouns = new LinkedHashSet<>(extractNounForms(key));
                childNouns.addAll(nouns);
                recordArray(value.getAsJsonArray(), childNouns);
            }
        }
    }

    private void classifyPrimitive(String key, JsonPrimitive primitive,
                                   Map<String, LinkedHashSet<Object>> highPriorityByKey,
                                   Map<String, LinkedHashSet<Object>> secondaryByKey) {
        if (isSensitiveKey(key)) {
            return;
        }
        String normalized = ResourceSemanticNaming.normalize(key);
        if (normalized.isEmpty()) {
            return;
        }
        maybeRecordFreeText(normalized, primitive);
        Optional<Object> scalar = extractReusableScalar(primitive);
        if (scalar.isEmpty()) {
            return;
        }
        putValue(normalized, scalar.get());
        if (isHighPriorityCodeKey(normalized)) {
            highPriorityByKey.computeIfAbsent(normalized, _ -> new LinkedHashSet<>()).add(scalar.get());
        } else if (SECONDARY_IDENTIFYING_KEYS.contains(normalized)) {
            secondaryByKey.computeIfAbsent(normalized, _ -> new LinkedHashSet<>()).add(scalar.get());
        }
    }

    private void maybeRecordFreeText(String normalizedKey, JsonPrimitive primitive) {
        if (observedFreeText.size() >= MAX_FREE_TEXT_VALUES || !primitive.isString() || !isFreeTextKey(normalizedKey)) {
            return;
        }
        String trimmed = primitive.getAsString().trim();
        if (trimmed.length() < MIN_FREE_TEXT_LENGTH || trimmed.length() > MAX_FREE_TEXT_LENGTH
                || trimmed.indexOf(' ') < 0 || trimmed.startsWith("<") || trimmed.startsWith("{")
                || trimmed.startsWith("[") || containsLineBreakOrTab(trimmed)) {
            return;
        }
        observedFreeText.add(trimmed);
    }

    private static boolean isFreeTextKey(String normalizedKey) {
        return FREE_TEXT_KEYS.contains(normalizedKey)
                || normalizedKey.endsWith("title")
                || normalizedKey.endsWith("description")
                || normalizedKey.endsWith("summary");
    }

    private void indexRankedGroups(Map<String, LinkedHashSet<Object>> grouped, Set<String> nouns, boolean indexOnBareNoun) {
        if (grouped.isEmpty() || nouns.isEmpty()) {
            return;
        }
        List<Map.Entry<String, List<Object>>> ranked = grouped.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<String, LinkedHashSet<Object>>>comparingInt(e -> e.getValue().size()).reversed()
                        .thenComparing(Comparator.<Map.Entry<String, LinkedHashSet<Object>>>comparingInt(e -> e.getKey().length()).reversed())
                        .thenComparing(Map.Entry::getKey))
                .map(e -> Map.entry(e.getKey(), List.copyOf(e.getValue())))
                .toList();
        int maxDepth = ranked.stream().mapToInt(e -> e.getValue().size()).max().orElse(0);
        for (int round = 0; round < maxDepth; round++) {
            for (Map.Entry<String, List<Object>> entry : ranked) {
                if (round < entry.getValue().size()) {
                    indexSingleValue(entry.getKey(), entry.getValue().get(round), nouns, indexOnBareNoun);
                }
            }
        }
    }

    private void indexSingleValue(String propKey, Object scalar, Set<String> nouns, boolean indexOnBareNoun) {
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
        String normalized = ResourceSemanticNaming.normalize(key);
        return SensitiveDataPolicy.isSensitiveHeader(key, Set.of(), false)
                || SensitiveDataPolicy.isSensitiveQueryParam(key, Set.of(), false)
                || normalized.endsWith("privatekey")
                || normalized.endsWith("accesskey")
                || normalized.endsWith("signingkey")
                || normalized.endsWith("encryptionkey")
                || normalized.endsWith("sessionkey");
    }

    private static boolean isHighPriorityCodeKey(String normalized) {
        return HIGH_PRIORITY_CODE_KEYS.contains(normalized)
                || normalized.endsWith("code")
                || normalized.contains("iso")
                || normalized.endsWith("slug")
                || normalized.endsWith("locale")
                || normalized.endsWith("key")
                || normalized.endsWith("abbr")
                || normalized.endsWith("symbol")
                || normalized.endsWith("tag");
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
