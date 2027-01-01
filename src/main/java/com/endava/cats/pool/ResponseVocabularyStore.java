package com.endava.cats.pool;

import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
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
 * country codes, or domain statuses) and observed 2XX free text from JSON responses, ranking sibling
 * source keys by distinct cardinality with round-robin interleaving and adapting source priority
 * from per-(operation, field, sourceKey) 2XX/4XX feedback.
 */
final class ResponseVocabularyStore {
    static final int MAX_KEYS = 200;
    static final int MAX_VALUES_PER_KEY = 64;
    static final int MAX_ITEMS_PER_RESPONSE = 100;
    static final int MAX_SCALAR_LENGTH = 64;
    static final int MAX_FREE_TEXT_VALUES = 16;
    static final int MAX_FEEDBACK_ENTRIES = 1024;
    private static final int MIN_FREE_TEXT_LENGTH = 16;
    private static final int MAX_FREE_TEXT_LENGTH = 512;
    private static final int MAX_FEEDBACK_JSON_DEPTH = 3;
    private static final String AMBIGUOUS_SOURCE = "";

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

    private final Map<String, LinkedHashMap<Object, String>> valuesByKey = new LinkedHashMap<>();
    private final LinkedHashSet<String> observedFreeText = new LinkedHashSet<>();
    private final Map<FeedbackKey, FeedbackStats> feedbackBySource = new LinkedHashMap<>();

    private record FeedbackKey(String operationKey, String fieldKey, String sourceKey) {
    }

    private record FeedbackStats(int successes, int failures) {
        double score() {
            return (successes + 1.0) / (successes + failures + 2.0);
        }

        FeedbackStats withOutcome(boolean accepted2xx) {
            return accepted2xx ? new FeedbackStats(successes + 1, failures) : new FeedbackStats(successes, failures + 1);
        }
    }

    void recordResponse(String relativePath, String responseBody) {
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
        return collectCandidatesForField(fieldName).stream()
                .map(VocabularyCandidate::value)
                .toList();
    }

    List<VocabularyCandidate> candidatesForField(String operationKey, String fieldName) {
        return rankCandidates(operationKey, fieldName, collectCandidatesForField(fieldName));
    }

    List<VocabularyCandidate> rankCandidates(String operationKey, String fieldName, List<VocabularyCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Map<Object, VocabularyCandidate> bestByValue = new LinkedHashMap<>();
        for (VocabularyCandidate candidate : candidates) {
            if (candidate == null || candidate.value() == null) {
                continue;
            }
            bestByValue.merge(candidate.value(), candidate, (existing, incoming) ->
                    feedbackScore(operationKey, fieldName, incoming.sourceKey())
                            > feedbackScore(operationKey, fieldName, existing.sourceKey()) ? incoming : existing);
        }
        if (StringUtils.isBlank(operationKey) || feedbackBySource.isEmpty()) {
            return List.copyOf(bestByValue.values());
        }
        return bestByValue.values().stream()
                .sorted(Comparator.<VocabularyCandidate>comparingDouble(
                        c -> feedbackScore(operationKey, fieldName, c.sourceKey())).reversed())
                .toList();
    }

    double feedbackScoreFor(String operationKey, String fieldName, String sourceKey) {
        return feedbackScore(operationKey, fieldName, sourceKey);
    }

    void recordFeedback(String operationKey, String fieldName, String sourceKey, int responseCode) {
        if (StringUtils.isBlank(operationKey) || StringUtils.isBlank(fieldName) || StringUtils.isBlank(sourceKey)) {
            return;
        }
        boolean accepted2xx = ResponseCodeFamily.is2xxCode(responseCode);
        if (!accepted2xx && !ResponseCodeFamily.is4xxCode(responseCode)) {
            return;
        }
        String normalizedField = ResourceSemanticNaming.normalize(extractLeafName(fieldName));
        String normalizedSource = ResourceSemanticNaming.normalize(sourceKey);
        if (normalizedField.isEmpty() || normalizedSource.isEmpty()) {
            return;
        }
        FeedbackKey key = new FeedbackKey(operationKey, normalizedField, normalizedSource);
        FeedbackStats updated = feedbackBySource.getOrDefault(key, new FeedbackStats(0, 0)).withOutcome(accepted2xx);
        feedbackBySource.remove(key);
        feedbackBySource.put(key, updated);
        while (feedbackBySource.size() > MAX_FEEDBACK_ENTRIES) {
            feedbackBySource.remove(feedbackBySource.keySet().iterator().next());
        }
    }

    void recordObservedOutcome(String operationKey, String requestPayload, int responseCode) {
        recordObservedOutcome(operationKey, requestPayload, responseCode, Set.of());
    }

    void recordObservedOutcome(String operationKey, String requestPayload, int responseCode, Set<String> mutatedFields) {
        if (valuesByKey.isEmpty() || StringUtils.isBlank(operationKey) || StringUtils.isBlank(requestPayload)) {
            return;
        }
        if (!ResponseCodeFamily.is2xxCode(responseCode) && !ResponseCodeFamily.is4xxCode(responseCode)) {
            return;
        }
        String trimmed = requestPayload.trim();
        if (!trimmed.startsWith("{")) {
            return;
        }
        JsonElement root = parseSilently(trimmed);
        if (root != null && root.isJsonObject()) {
            Set<String> filter = mutatedFields == null ? Set.of() : mutatedFields;
            attributeObjectFields(operationKey, root.getAsJsonObject(), responseCode, 0, filter);
        }
    }

    List<String> observedFreeTextValues() {
        return List.copyOf(observedFreeText);
    }

    void clear() {
        valuesByKey.clear();
        observedFreeText.clear();
        feedbackBySource.clear();
    }

    private void attributeObjectFields(String operationKey, JsonObject object, int responseCode, int depth,
                                       Set<String> mutatedFields) {
        if (depth >= MAX_FEEDBACK_JSON_DEPTH) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            JsonElement val = entry.getValue();
            if (val == null || val.isJsonNull()) {
                continue;
            }
            if (val.isJsonPrimitive()) {
                if (!mutatedFields.isEmpty() && !mutatedFields.contains(ResourceSemanticNaming.normalize(entry.getKey()))) {
                    continue;
                }
                extractReusableScalar(val.getAsJsonPrimitive())
                        .ifPresent(scalar -> attributeScalarField(operationKey, entry.getKey(), scalar, responseCode));
            } else if (val.isJsonObject()) {
                attributeObjectFields(operationKey, val.getAsJsonObject(), responseCode, depth + 1, mutatedFields);
            }
        }
    }

    private void attributeScalarField(String operationKey, String fieldName, Object sentValue, int responseCode) {
        for (VocabularyCandidate candidate : collectCandidatesForField(fieldName)) {
            if (ResourceSemanticNaming.sameValue(sentValue, candidate.value()) && StringUtils.isNotBlank(candidate.sourceKey())) {
                recordFeedback(operationKey, fieldName, candidate.sourceKey(), responseCode);
                return;
            }
        }
    }

    private double feedbackScore(String operationKey, String fieldName, String sourceKey) {
        if (StringUtils.isBlank(operationKey) || StringUtils.isBlank(fieldName) || StringUtils.isBlank(sourceKey)) {
            return 0.5;
        }
        FeedbackKey key = new FeedbackKey(
                operationKey,
                ResourceSemanticNaming.normalize(extractLeafName(fieldName)),
                ResourceSemanticNaming.normalize(sourceKey));
        FeedbackStats stats = feedbackBySource.get(key);
        return stats == null ? 0.5 : stats.score();
    }

    private List<VocabularyCandidate> collectCandidatesForField(String fieldName) {
        if (StringUtils.isBlank(fieldName) || valuesByKey.isEmpty()) {
            return List.of();
        }
        String leaf = extractLeafName(fieldName);
        String normalized = ResourceSemanticNaming.normalize(leaf);
        LinkedHashMap<Object, String> matched = new LinkedHashMap<>();

        addValuesForKey(normalized, matched);
        for (String form : WordUtils.nounForms(normalized)) {
            addValuesForKey(form, matched);
        }
        if (matched.isEmpty()) {
            addTokenMatches(leaf, matched);
        }
        return matched.entrySet().stream()
                .map(entry -> new VocabularyCandidate(entry.getKey(), entry.getValue()))
                .toList();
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
                        .ifPresent(scalar -> nouns.stream()
                                .filter(noun -> !isSensitiveKey(noun))
                                .forEach(noun -> putValue(noun, scalar, VocabularyCandidate.SOURCE_LITERAL)));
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
        putValue(normalized, scalar.get(), normalized);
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
                putValue(noun, scalar, propKey);
            }
            putValue(noun + propKey, scalar, propKey);
            if (propKey.endsWith("code") && !"code".equals(propKey)) {
                putValue(noun + "code", scalar, propKey);
            }
        }
    }

    private void addTokenMatches(String leaf, LinkedHashMap<Object, String> matched) {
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

    private void addValuesForKey(String key, LinkedHashMap<Object, String> target) {
        if (StringUtils.isBlank(key)) {
            return;
        }
        LinkedHashMap<Object, String> stored = valuesByKey.get(key);
        if (stored != null) {
            stored.forEach(target::putIfAbsent);
        }
    }

    private void putValue(String key, Object value, String sourceKey) {
        if (StringUtils.isBlank(key) || value == null) {
            return;
        }
        LinkedHashMap<Object, String> bucket = valuesByKey.get(key);
        if (bucket == null) {
            if (valuesByKey.size() >= MAX_KEYS) {
                return;
            }
            bucket = new LinkedHashMap<>();
            valuesByKey.put(key, bucket);
        }
        Object canonical = normalizeStoredValue(value);
        String existingSource = bucket.get(canonical);
        if (existingSource != null) {
            if (!existingSource.equals(sourceKey)) {
                bucket.put(canonical, AMBIGUOUS_SOURCE);
            }
            return;
        }
        if (bucket.size() < MAX_VALUES_PER_KEY) {
            bucket.put(canonical, sourceKey == null ? "" : sourceKey);
        }
    }

    private static Object normalizeStoredValue(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros();
        }
        return value;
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
