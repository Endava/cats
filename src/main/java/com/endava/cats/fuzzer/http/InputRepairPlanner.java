package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.RepairHint;
import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.ValueDomain;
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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

final class InputRepairPlanner {
    private static final int MAX_FIELDS_TO_SCAN = 40;
    private static final int MAX_DEPTH = 3;

    private InputRepairPlanner() {
    }

    static Map<String, String> extractSentPrimitiveFields(String payload) {
        Map<String, String> fields = new LinkedHashMap<>();
        JsonElement root = JsonUtils.parseAsJsonElement(payload);
        if (root != null && root.isJsonObject()) {
            collectPrimitiveFields(root.getAsJsonObject(), "", 0, fields);
        }
        return fields;
    }

    static Optional<String> applyDomainRepair(String payload, FuzzingData data, String fieldPath,
                                              RepairHint hint, int attemptIndex) {
        if (isImmutableContractField(data, fieldPath)) {
            return Optional.empty();
        }
        Object replacement = buildReplacementValue(data, fieldPath, hint, attemptIndex);
        if (replacement == null) {
            return Optional.empty();
        }
        try {
            String updated = CatsUtil.justReplaceField(payload, fieldPath, replacement).json();
            return updated.equals(payload) ? Optional.empty() : Optional.of(updated);
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    static List<String> buildSimultaneousStringProjections(String payload, FuzzingData data) {
        List<String> unconstrainedStrings = findUnconstrainedStringFields(payload, data);
        if (unconstrainedStrings.size() < 2) {
            return List.of();
        }
        List<String> projections = new ArrayList<>();
        for (String token : List.of("1", "0")) {
            String candidate = applyTokenToFields(payload, data, unconstrainedStrings, token);
            if (!candidate.equals(payload) && !projections.contains(candidate)) {
                projections.add(candidate);
            }
        }
        return List.copyOf(projections);
    }

    static List<String> buildOptionalFieldDdminSubsets(String payload, FuzzingData data) {
        JsonElement root = JsonUtils.parseAsJsonElement(payload);
        if (root == null || !root.isJsonObject()) {
            return List.of();
        }
        JsonObject obj = root.getAsJsonObject();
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

    private static List<String> findUnconstrainedStringFields(String payload, FuzzingData data) {
        Map<String, String> sentFields = extractSentPrimitiveFields(payload);
        Set<String> pathVars = safePathVariables(data);
        JsonElement root = JsonUtils.parseAsJsonElement(payload);
        return sentFields.keySet().stream()
                .filter(field -> !pathVars.contains(field))
                .filter(field -> isUnconstrainedStringField(data, root, field))
                .toList();
    }

    private static boolean isUnconstrainedStringField(FuzzingData data, JsonElement root, String fieldPath) {
        if (isImmutableContractField(data, fieldPath)) {
            return false;
        }
        Schema<?> schema = lookupSchema(data, fieldPath);
        if (schema != null) {
            return CatsModelUtils.isStringSchema(schema)
                    && CatsUtil.isEmpty(schema.getEnum())
                    && schema.getConst() == null
                    && StringUtils.isBlank(schema.getFormat())
                    && StringUtils.isBlank(schema.getPattern());
        }
        return isJsonStringAt(root, fieldPath);
    }

    private static boolean isJsonStringAt(JsonElement root, String fieldPath) {
        if (root == null || !root.isJsonObject() || fieldPath.contains("#")) {
            return false;
        }
        JsonElement el = root.getAsJsonObject().get(fieldPath);
        return el instanceof JsonPrimitive primitive && primitive.isString();
    }

    private static String applyTokenToFields(String payload, FuzzingData data, List<String> fields, String token) {
        String updated = payload;
        for (String field : fields) {
            String sized = fitStringLength(token, lookupSchema(data, field));
            if (sized != null) {
                updated = CatsUtil.justReplaceField(updated, field, sized).json();
            }
        }
        return updated;
    }

    private static Object buildReplacementValue(FuzzingData data, String fieldPath, RepairHint hint, int attemptIndex) {
        Schema<?> schema = lookupSchema(data, fieldPath);
        boolean stringTarget = schema == null || CatsModelUtils.isStringSchema(schema);
        return switch (hint.domain()) {
            case ALLOWED_LITERAL -> attemptIndex < hint.allowedLiterals().size()
                    ? hint.allowedLiterals().get(attemptIndex) : null;
            case INTEGER -> buildNumericReplacement(stringTarget, schema, attemptIndex);
            case DATE -> attemptIndex == 0 ? LocalDate.now(ZoneOffset.UTC).plusDays(2).toString() : null;
            case DATE_TIME -> attemptIndex == 0 ? LocalDate.now(ZoneOffset.UTC).plusDays(2) + "T10:15:30Z" : null;
            case UUID -> attemptIndex == 0 ? deterministicUuid() : null;
            case BOOLEAN -> buildBooleanReplacement(stringTarget, attemptIndex);
            case UNKNOWN -> null;
        };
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

    private static List<String> extractTopLevelOptionalFields(JsonObject obj, FuzzingData data) {
        Set<String> required = Set.copyOf(safeRequiredFields(data));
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
