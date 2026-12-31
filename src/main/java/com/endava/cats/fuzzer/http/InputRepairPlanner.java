package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.RepairHint;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.OpenApiUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

final class InputRepairPlanner {
    private static final int MAX_FIELDS_TO_SCAN = 40;
    private static final int MAX_DEPTH = 3;

    private InputRepairPlanner() {
    }

    static Map<String, String> extractSentPrimitiveFields(String payload) {
        Map<String, String> fields = new LinkedHashMap<>();
        parseJsonObject(payload).ifPresent(obj -> collectPrimitiveFields(obj, "", 0, fields));
        return fields;
    }

    static Optional<String> applyDomainRepair(String payload, FuzzingData data, String fieldPath,
                                              RepairHint hint, int attemptIndex) {
        if (StringUtils.isEmpty(fieldPath) || isImmutableContractField(data, fieldPath)) {
            return Optional.empty();
        }
        Object replacement = buildReplacementValue(data, fieldPath, hint, attemptIndex);
        if (replacement == null) {
            return Optional.empty();
        }
        return parseJsonObject(payload)
                .filter(obj -> replaceFieldByPath(obj, fieldPath, toJsonPrimitive(replacement)))
                .map(JsonObject::toString)
                .filter(updated -> !updated.equals(payload));
    }

    static List<String> buildSimultaneousStringProjections(String payload, FuzzingData data) {
        return parseJsonObject(payload)
                .map(root -> buildSimultaneousStringProjections(root, payload, data))
                .orElse(List.of());
    }

    static List<String> buildOptionalFieldDdminSubsets(String payload, FuzzingData data) {
        return parseJsonObject(payload)
                .map(root -> buildOptionalFieldDdminSubsets(root, payload, data))
                .orElse(List.of());
    }

    private static List<String> buildSimultaneousStringProjections(JsonObject root, String payload, FuzzingData data) {
        List<FieldTarget> unconstrainedStrings = findUnconstrainedStringFields(root, data);
        if (unconstrainedStrings.size() < 2) {
            return List.of();
        }
        Set<String> projections = new LinkedHashSet<>();
        for (String token : List.of("1", "0")) {
            applyTokenToFields(root, data, unconstrainedStrings, token)
                    .filter(candidate -> !candidate.equals(payload))
                    .ifPresent(projections::add);
        }
        return List.copyOf(projections);
    }

    private static List<String> buildOptionalFieldDdminSubsets(JsonObject obj, String payload, FuzzingData data) {
        List<String> optionalFields = extractTopLevelOptionalFields(obj, data);
        if (optionalFields.size() < 2) {
            return List.of();
        }
        Set<String> subsets = new LinkedHashSet<>();
        int mid = optionalFields.size() / 2;
        addSubsetPayload(obj, optionalFields.subList(mid, optionalFields.size()), payload, subsets);
        addSubsetPayload(obj, optionalFields.subList(0, mid), payload, subsets);
        if (optionalFields.size() >= 4 && safeRequiredFields(data).isEmpty()) {
            addPairRetentionSubsets(obj, optionalFields, payload, subsets);
        }
        return List.copyOf(subsets);
    }

    private static Optional<JsonObject> parseJsonObject(String payload) {
        JsonElement root = JsonUtils.parseAsJsonElement(payload);
        return root != null && root.isJsonObject() ? Optional.of(root.getAsJsonObject()) : Optional.empty();
    }

    private static void collectPrimitiveFields(JsonObject obj, String prefix, int depth, Map<String, String> fields) {
        if (depth > MAX_DEPTH || fields.size() >= MAX_FIELDS_TO_SCAN) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if (fields.size() >= MAX_FIELDS_TO_SCAN) {
                return;
            }
            String path = prefix.isEmpty() ? entry.getKey() : prefix + "#" + entry.getKey();
            JsonElement val = entry.getValue();
            if (val != null && val.isJsonPrimitive()) {
                fields.put(path, val.getAsString());
            } else if (val != null && val.isJsonObject()) {
                collectPrimitiveFields(val.getAsJsonObject(), path, depth + 1, fields);
            }
        }
    }

    private static void collectFieldTargets(JsonObject obj, List<String> prefix, int depth, List<FieldTarget> targets) {
        if (depth > MAX_DEPTH || targets.size() >= MAX_FIELDS_TO_SCAN) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if (targets.size() >= MAX_FIELDS_TO_SCAN) {
                return;
            }
            List<String> segments = appendSegment(prefix, entry.getKey());
            JsonElement val = entry.getValue();
            if (val != null && val.isJsonPrimitive()) {
                targets.add(new FieldTarget(String.join("#", segments), segments));
            } else if (val != null && val.isJsonObject()) {
                collectFieldTargets(val.getAsJsonObject(), segments, depth + 1, targets);
            }
        }
    }

    private static List<String> appendSegment(List<String> prefix, String key) {
        List<String> next = new ArrayList<>(prefix.size() + 1);
        next.addAll(prefix);
        next.add(key);
        return List.copyOf(next);
    }

    private static List<FieldTarget> findUnconstrainedStringFields(JsonObject root, FuzzingData data) {
        List<FieldTarget> allTargets = new ArrayList<>();
        collectFieldTargets(root, List.of(), 0, allTargets);
        Set<String> pathVars = safePathVariables(data);
        return allTargets.stream()
                .filter(target -> !pathVars.contains(target.lookupKey()))
                .filter(target -> isUnconstrainedStringField(data, root, target))
                .toList();
    }

    private static boolean isUnconstrainedStringField(FuzzingData data, JsonObject root, FieldTarget target) {
        if (isImmutableContractField(data, target.lookupKey())) {
            return false;
        }
        Schema<?> schema = lookupSchema(data, target.lookupKey());
        if (schema != null) {
            return CatsModelUtils.isStringSchema(schema)
                    && CatsUtil.isEmpty(schema.getEnum())
                    && schema.getConst() == null
                    && StringUtils.isBlank(schema.getFormat())
                    && StringUtils.isBlank(schema.getPattern());
        }
        return isTopLevelJsonString(root, target);
    }

    private static boolean isTopLevelJsonString(JsonObject root, FieldTarget target) {
        if (target.segments().size() != 1) {
            return false;
        }
        JsonElement el = root.get(target.segments().getFirst());
        return el instanceof JsonPrimitive primitive && primitive.isString();
    }

    private static Optional<String> applyTokenToFields(JsonObject root, FuzzingData data,
                                                       List<FieldTarget> fields, String token) {
        JsonObject copy = root.deepCopy();
        boolean changed = false;
        for (FieldTarget target : fields) {
            String sized = fitStringLength(token, lookupSchema(data, target.lookupKey()));
            if (sized != null && replaceFieldBySegments(copy, target.segments(), new JsonPrimitive(sized))) {
                changed = true;
            }
        }
        return changed ? Optional.of(copy.toString()) : Optional.empty();
    }

    private static boolean replaceFieldByPath(JsonObject root, String fieldPath, JsonPrimitive value) {
        if (value == null || StringUtils.isEmpty(fieldPath)) {
            return false;
        }
        if (root.has(fieldPath)) {
            return updateLeaf(root, fieldPath, value);
        }
        return replaceFieldBySegments(root, List.of(fieldPath.split("#", -1)), value);
    }

    private static boolean replaceFieldBySegments(JsonObject root, List<String> segments, JsonPrimitive value) {
        if (segments.isEmpty()) {
            return false;
        }
        JsonObject current = root;
        for (int i = 0; i < segments.size() - 1; i++) {
            JsonElement child = current.get(segments.get(i));
            if (child == null || !child.isJsonObject()) {
                return false;
            }
            current = child.getAsJsonObject();
        }
        return updateLeaf(current, segments.getLast(), value);
    }

    private static boolean updateLeaf(JsonObject parent, String key, JsonPrimitive value) {
        JsonElement existing = parent.get(key);
        if (existing == null || !existing.isJsonPrimitive() || value.equals(existing)) {
            return false;
        }
        parent.add(key, value);
        return true;
    }

    private static JsonPrimitive toJsonPrimitive(Object value) {
        return switch (value) {
            case String s -> new JsonPrimitive(s);
            case Number n -> new JsonPrimitive(n);
            case Boolean b -> new JsonPrimitive(b);
            default -> new JsonPrimitive(String.valueOf(value));
        };
    }

    private record FieldTarget(String lookupKey, List<String> segments) {
    }

    private static Object buildReplacementValue(FuzzingData data, String fieldPath, RepairHint hint, int attemptIndex) {
        Schema<?> schema = lookupSchema(data, fieldPath);
        boolean stringTarget = schema == null || CatsModelUtils.isStringSchema(schema);
        return switch (hint.domain()) {
            case ALLOWED_LITERAL -> buildAllowedLiteralReplacement(stringTarget, schema, hint, attemptIndex);
            case INTEGER -> buildNumericReplacement(stringTarget, schema, attemptIndex);
            case DATE -> stringTarget && attemptIndex == 0
                    ? validateStringCandidate(LocalDate.now(ZoneOffset.UTC).plusDays(2).toString(), schema) : null;
            case DATE_TIME -> stringTarget && attemptIndex == 0
                    ? validateStringCandidate(LocalDate.now(ZoneOffset.UTC).plusDays(2) + "T10:15:30Z", schema) : null;
            case UUID -> stringTarget && attemptIndex == 0 ? validateStringCandidate(deterministicUuid(), schema) : null;
            case HEX_ADDRESS -> stringTarget && attemptIndex == 0 ? buildHexAddressReplacement(schema) : null;
            case BOOLEAN -> buildBooleanReplacement(stringTarget, attemptIndex);
            case UNKNOWN -> null;
        };
    }

    private static Object buildAllowedLiteralReplacement(boolean stringTarget, Schema<?> schema, RepairHint hint, int attemptIndex) {
        if (attemptIndex >= hint.allowedLiterals().size()) {
            return null;
        }
        String literal = hint.allowedLiterals().get(attemptIndex);
        if (stringTarget) {
            return validateStringCandidate(literal, schema);
        }
        if (CatsModelUtils.isIntegerSchema(schema)) {
            try {
                return Long.parseLong(literal);
            } catch (NumberFormatException _) {
                return null;
            }
        }
        if (CatsModelUtils.isNumberSchema(schema)) {
            try {
                return Double.parseDouble(literal);
            } catch (NumberFormatException _) {
                return null;
            }
        }
        return null;
    }

    private static String buildHexAddressReplacement(Schema<?> schema) {
        String lower = deterministicHexAddress();
        if (validateStringCandidate(lower, schema) != null) {
            return lower;
        }
        String upper = "0x" + lower.substring(2).toUpperCase(Locale.ROOT);
        return validateStringCandidate(upper, schema);
    }

    private static String validateStringCandidate(String candidate, Schema<?> schema) {
        if (candidate == null || schema == null) {
            return candidate;
        }
        if ((schema.getMinLength() != null && candidate.length() < schema.getMinLength())
                || (schema.getMaxLength() != null && candidate.length() > schema.getMaxLength())) {
            return null;
        }
        if (StringUtils.isNotBlank(schema.getPattern())) {
            try {
                if (!candidate.matches(schema.getPattern())) {
                    return null;
                }
            } catch (PatternSyntaxException _) {
                return null;
            }
        }
        return candidate;
    }

    private static Object buildNumericReplacement(boolean stringTarget, Schema<?> schema, int attemptIndex) {
        if (attemptIndex > 1) {
            return null;
        }
        int num = attemptIndex == 0 ? 1 : 0;
        return stringTarget ? fitStringLength(String.valueOf(num), schema) : num;
    }

    private static Object buildBooleanReplacement(boolean stringTarget, int attemptIndex) {
        if (attemptIndex > 1) {
            return null;
        }
        boolean val = attemptIndex == 0;
        return stringTarget ? String.valueOf(val) : val;
    }

    private static String fitStringLength(String base, Schema<?> schema) {
        if (schema == null) {
            return base;
        }
        if (schema.getMaxLength() != null && base.length() > schema.getMaxLength()) {
            return null;
        }
        if (schema.getMinLength() != null && base.length() < schema.getMinLength()) {
            if (schema.getMaxLength() != null && schema.getMinLength() > schema.getMaxLength()) {
                return null;
            }
            return "0".repeat(schema.getMinLength() - base.length()) + base;
        }
        return base;
    }

    private static String deterministicUuid() {
        byte[] bytes = new byte[16];
        CatsRandom.instance().nextBytes(bytes);
        return UUID.nameUUIDFromBytes(bytes).toString();
    }

    private static String deterministicHexAddress() {
        byte[] bytes = new byte[20];
        CatsRandom.instance().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(42);
        sb.append("0x");
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static List<String> extractTopLevelOptionalFields(JsonObject obj, FuzzingData data) {
        Set<String> required = safeRequiredFields(data).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
        Set<String> pathVars = safePathVariables(data);
        return obj.keySet().stream()
                .filter(key -> !required.contains(key) && !pathVars.contains(key))
                .sorted()
                .toList();
    }

    private static List<String> safeRequiredFields(FuzzingData data) {
        return data.getAllRequiredFields() == null ? List.of() : data.getAllRequiredFields();
    }

    private static Set<String> safePathVariables(FuzzingData data) {
        return StringUtils.isBlank(data.getPath()) ? Set.of() : OpenApiUtils.getPathVariables(data.getPath());
    }

    private static void addSubsetPayload(JsonObject original, List<String> fieldsToDrop,
                                         String baselinePayload, Set<String> subsets) {
        JsonObject copy = original.deepCopy();
        fieldsToDrop.forEach(copy::remove);
        String candidate = copy.toString();
        if (!copy.isEmpty() && !candidate.equals(baselinePayload)) {
            subsets.add(candidate);
        }
    }

    private static void addPairRetentionSubsets(JsonObject original, List<String> optionalFields,
                                                String baselinePayload, Set<String> subsets) {
        List<List<String>> pairs = List.of(
                List.of(optionalFields.get(0), optionalFields.get(1)),
                List.of(optionalFields.get(0), optionalFields.get(2)));
        for (List<String> keep : pairs) {
            List<String> toDrop = optionalFields.stream().filter(f -> !keep.contains(f)).toList();
            addSubsetPayload(original, toDrop, baselinePayload, subsets);
        }
    }

    private static boolean isImmutableContractField(FuzzingData data, String fieldPath) {
        Schema<?> schema = lookupSchema(data, fieldPath);
        if (schema == null) {
            return false;
        }
        if (schema.getConst() != null || (schema.getEnum() != null && schema.getEnum().size() == 1)) {
            return true;
        }
        Schema<?> reqSchema = data.getReqSchema();
        return reqSchema != null && reqSchema.getDiscriminator() != null
                && fieldPath.equalsIgnoreCase(reqSchema.getDiscriminator().getPropertyName());
    }

    private static Schema<?> lookupSchema(FuzzingData data, String fieldPath) {
        if (data.getRequestPropertyTypes() != null && data.getRequestPropertyTypes().containsKey(fieldPath)) {
            return CatsModelUtils.resolveSchema(data.getRequestPropertyTypes().get(fieldPath), data.getSchemaMap());
        }
        if (data.getParameterPropertyTypes() != null && data.getParameterPropertyTypes().containsKey(fieldPath)) {
            return CatsModelUtils.resolveSchema(data.getParameterPropertyTypes().get(fieldPath), data.getSchemaMap());
        }
        return null;
    }
}
