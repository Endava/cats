package com.endava.cats.fuzzer.fields;

import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.PayloadFormat;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.SchemaPathResolver;
import com.endava.cats.util.WordUtils;
import com.google.common.base.Splitter;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Creates request payloads containing only properties marked as required for the generated payload,
 * or strips unmarked server-generated metadata fields when the schema declares no required fields.
 */
public final class RequiredOnlyPayloadGenerator {
    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(RequiredOnlyPayloadGenerator.class);
    private static final Set<String> PRIMARY_ID_FIELDS = WordUtils.PRIMARY_IDENTIFIER_NAMES;

    /**
     * Schema and transport context used to avoid emptying constrained containers.
     */
    public record GenerationContext(String contractPath,
                                    boolean bodyMethod,
                                    Schema<?> rootSchema,
                                    Map<String, Schema> requestPropertyTypes,
                                    Map<String, Schema> schemaMap,
                                    boolean requestBodyRequired,
                                    PayloadFormat payloadFormat) {
        public static final GenerationContext NONE = new GenerationContext(
                null, false, null, Map.of(), Map.of(), false, PayloadFormat.JSON);

        public static GenerationContext from(FuzzingData data) {
            return new GenerationContext(
                    data.getPath(), FuzzingData.sendsRequestBody(data), data.getReqSchema(),
                    data.getRequestPropertyTypes(), data.getSchemaMap(),
                    data.isRequestBodyRequired(), data.getPayloadFormat());
        }

        private SchemaPathResolver schemas() {
            return new SchemaPathResolver(schemaMap);
        }
    }

    private RequiredOnlyPayloadGenerator() {
        // utility class
    }

    public static String generate(String payload, List<String> requiredFields) {
        return generate(payload, requiredFields, GenerationContext.NONE);
    }

    /**
     * Retains required properties and recursively applies the same rule to objects and array items.
     * When {@code requiredFields} is empty on a body request, strips unmarked server-generated metadata fields
     * (primary IDs, resource-qualified IDs, audit timestamps, and hypermedia {@code _*} properties) at the root level
     * while retaining business fields.
     *
     * @param payload        the generated request payload
     * @param requiredFields required field paths for the exact generated schema variant
     * @param contractPath   the OpenAPI path template
     * @param bodyMethod     whether the HTTP method sends a request body
     * @return a JSON payload containing only required (or non-metadata) properties
     */
    public static String generate(String payload, List<String> requiredFields, String contractPath, boolean bodyMethod) {
        return generate(payload, requiredFields, new GenerationContext(
                contractPath, bodyMethod, null, Map.of(), Map.of(), false, PayloadFormat.JSON));
    }

    public static String generate(String payload, List<String> requiredFields, GenerationContext context) {
        if (payload == null || payload.isBlank()) {
            return payload;
        }
        GenerationContext effectiveContext = context == null ? GenerationContext.NONE : context;

        try {
            JsonElement root = JsonUtils.parseAsJsonElement(payload);
            Set<String> required = requiredFields == null ? Collections.emptySet() : Set.copyOf(requiredFields);
            if (required.isEmpty() && effectiveContext.bodyMethod()) {
                JsonElement stripped = stripServerGeneratedFields(root, extractResourceIdNames(effectiveContext.contractPath()));
                if (stripped.isJsonObject() && !stripped.getAsJsonObject().isEmpty() && !stripped.equals(root)) {
                    return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(stripped);
                }
            }
            JsonElement requiredOnly = retainRequired(root, required, "", effectiveContext);
            if (isFormOrMultipartBody(root, requiredOnly, effectiveContext)) {
                requiredOnly = populateEmptyRequiredFormObjects(root.getAsJsonObject(), requiredOnly.getAsJsonObject(), new RetentionContext(required, "", effectiveContext));
            }
            if (shouldPreserveNonEmptyRoot(root, requiredOnly, effectiveContext)) {
                requiredOnly = retainMinimalFormBody(root.getAsJsonObject(), requiredOnly.getAsJsonObject(), new RetentionContext(required, "", effectiveContext));
            }
            return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(requiredOnly);
        } catch (RuntimeException exception) {
            LOGGER.debug("Could not create a required-only payload. Using the original payload: {}", exception.getMessage());
            return payload;
        }
    }

    private static boolean isFormOrMultipartBody(JsonElement root, JsonElement requiredOnly, GenerationContext context) {
        return context.bodyMethod()
                && root.isJsonObject() && !root.getAsJsonObject().isEmpty()
                && requiredOnly.isJsonObject()
                && (context.payloadFormat() == PayloadFormat.FORM || context.payloadFormat() == PayloadFormat.MULTIPART);
    }

    private static JsonObject populateEmptyRequiredFormObjects(JsonObject rootObj, JsonObject requiredObj, RetentionContext retention) {
        JsonObject populated = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : requiredObj.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            JsonElement sourceChild = rootObj.get(key);
            if (value.isJsonObject() && sourceChild != null && sourceChild.isJsonObject()) {
                JsonObject sourceObj = sourceChild.getAsJsonObject();
                JsonObject valueObj = value.getAsJsonObject();
                if (hasNoFormLeafValues(valueObj) && !hasNoFormLeafValues(sourceObj)) {
                    populated.add(key, extractSingleLeafPath(sourceObj, retention.child(key)));
                } else {
                    populated.add(key, populateEmptyRequiredFormObjects(sourceObj, valueObj, retention.child(key)));
                }
            } else {
                populated.add(key, value.deepCopy());
            }
        }
        return populated;
    }

    private static boolean shouldPreserveNonEmptyRoot(JsonElement root, JsonElement requiredOnly, GenerationContext context) {
        if (!context.bodyMethod() || !root.isJsonObject() || root.getAsJsonObject().isEmpty()
                || !requiredOnly.isJsonObject()) {
            return false;
        }
        boolean formOrMultipart = context.payloadFormat() == PayloadFormat.MULTIPART
                || (context.payloadFormat() == PayloadFormat.FORM && context.requestBodyRequired());
        return formOrMultipart && hasNoFormLeafValues(requiredOnly);
    }

    private static boolean hasNoFormLeafValues(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return true;
        }
        if (element.isJsonPrimitive()) {
            return false;
        }
        if (element.isJsonArray()) {
            for (JsonElement item : element.getAsJsonArray()) {
                if (!hasNoFormLeafValues(item)) {
                    return false;
                }
            }
            return true;
        }
        for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
            if (!hasNoFormLeafValues(entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static JsonObject retainMinimalFormBody(JsonObject rootObj, JsonObject requiredObj, RetentionContext retention) {
        if (requiredObj.isEmpty()) {
            return retainMinimalOptionalField(rootObj, retention.context());
        }
        JsonObject populated = requiredObj.deepCopy();
        for (Map.Entry<String, JsonElement> entry : populated.entrySet()) {
            JsonElement sourceChild = rootObj.get(entry.getKey());
            if (entry.getValue().isJsonObject() && sourceChild != null && sourceChild.isJsonObject()
                    && !hasNoFormLeafValues(sourceChild)) {
                populated.add(entry.getKey(), extractSingleLeafPath(sourceChild.getAsJsonObject(), retention.child(entry.getKey())));
                return populated;
            }
        }
        JsonObject fallbackOptional = retainMinimalOptionalField(rootObj, retention.context());
        fallbackOptional.entrySet().forEach(entry -> populated.add(entry.getKey(), entry.getValue()));
        return populated;
    }

    /** Keeps one of the optional properties of an object, together with the fields it requires. */
    private static JsonElement extractSingleLeafPath(JsonObject source, RetentionContext retention) {
        JsonObject single = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : source.entrySet()) {
            JsonElement val = entry.getValue();
            if (hasNoFormLeafValues(val)) {
                continue;
            }
            single.add(entry.getKey(), val.isJsonObject() ? retainMinimalObject(val.getAsJsonObject(), retention.child(entry.getKey())) : val.deepCopy());
            return single;
        }
        return single;
    }

    private static JsonElement retainMinimalObject(JsonObject source, RetentionContext retention) {
        JsonElement required = retainRequired(source, retention.requiredFields(), retention.parent(), retention.context());
        return hasNoFormLeafValues(required) ? extractSingleLeafPath(source, retention) : required;
    }

    private static JsonObject retainMinimalOptionalField(JsonObject rootObj, GenerationContext context) {
        JsonObject preserved = new JsonObject();
        Map<String, Schema> propTypes = context.requestPropertyTypes() == null ? Map.of() : context.requestPropertyTypes();
        String chosen = rootObj.keySet().stream()
                .filter(key -> hasDefaultOrExample(propTypes.get(key)))
                .findFirst()
                .orElseGet(() -> rootObj.keySet().stream()
                        .filter(Predicate.not(key -> isServerGeneratedField(key, Set.of())))
                        .findFirst()
                        .orElseGet(() -> rootObj.keySet().iterator().next()));
        preserved.add(chosen, rootObj.get(chosen).deepCopy());
        return preserved;
    }

    private static boolean hasDefaultOrExample(Schema<?> schema) {
        return schema != null && (schema.getDefault() != null || schema.getExample() != null);
    }

    private static JsonElement stripServerGeneratedFields(JsonElement value, Set<String> resourceIdNames) {
        if (value.isJsonArray()) {
            JsonArray result = new JsonArray();
            value.getAsJsonArray().forEach(item -> result.add(stripServerGeneratedFieldsFromObject(item, resourceIdNames)));
            return result;
        }
        return stripServerGeneratedFieldsFromObject(value, resourceIdNames);
    }

    private static JsonElement stripServerGeneratedFieldsFromObject(JsonElement value, Set<String> resourceIdNames) {
        if (!value.isJsonObject()) {
            return value.deepCopy();
        }
        JsonObject result = new JsonObject();
        for (Map.Entry<String, JsonElement> property : value.getAsJsonObject().entrySet()) {
            if (!isServerGeneratedField(property.getKey(), resourceIdNames)) {
                result.add(property.getKey(), property.getValue().deepCopy());
            }
        }
        return result;
    }

    private static boolean isServerGeneratedField(String rawKey, Set<String> resourceIdNames) {
        if (rawKey == null || rawKey.isBlank()) {
            return false;
        }
        if (rawKey.startsWith("_")) {
            return true;
        }
        String normalized = normalize(rawKey);
        if (PRIMARY_ID_FIELDS.contains(normalized) || resourceIdNames.contains(normalized)) {
            return true;
        }
        return WordUtils.isAuditTimestampField(rawKey);
    }

    private static Set<String> extractResourceIdNames(String contractPath) {
        if (contractPath == null || contractPath.isBlank()) {
            return Set.of();
        }
        List<String> segments = Splitter.on('/').omitEmptyStrings().splitToList(contractPath);
        for (int i = segments.size() - 1; i >= 0; i--) {
            String seg = segments.get(i);
            if (!seg.startsWith("{")) {
                String norm = normalize(seg);
                if (!norm.isEmpty()) {
                    return WordUtils.nounForms(norm).stream()
                            .map(form -> form + "id").collect(Collectors.toUnmodifiableSet());
                }
            }
        }
        return Set.of();
    }

    private static String normalize(String name) {
        return WordUtils.normalizeAlphaNumeric(name);
    }

    private static JsonElement retainRequired(JsonElement value, Set<String> requiredFields, String parent) {
        return retainRequired(value, requiredFields, parent, GenerationContext.NONE);
    }

    private static JsonElement retainRequired(JsonElement value, Set<String> requiredFields,
                                              String parent, GenerationContext context) {
        if (value.isJsonArray()) {
            JsonArray sourceArray = value.getAsJsonArray();
            JsonArray result = new JsonArray();
            sourceArray.forEach(item -> result.add(retainRequired(item, requiredFields, parent, context)));
            return enforceUniqueArrayItems(sourceArray, result, resolveContainerSchema(parent, context));
        }

        if (!value.isJsonObject()) {
            return value.deepCopy();
        }

        JsonObject source = value.getAsJsonObject();
        JsonObject result = new JsonObject();
        for (Map.Entry<String, JsonElement> property : source.entrySet()) {
            String propertyPath = appendPath(parent, property.getKey());
            if (requiredFields.contains(propertyPath)) {
                result.add(property.getKey(), retainRequired(property.getValue(), requiredFields, propertyPath, context));
            }
        }
        Schema<?> containerSchema = context.schemas().unwrapArrayItems(resolveContainerSchema(parent, context));
        RetainedObject retained = new RetainedObject(source, result);
        RetentionContext retention = new RetentionContext(requiredFields, parent, context);
        preserveRequiredChoiceBranches(retained, containerSchema, retention);
        if (result.isEmpty() && !source.isEmpty()) {
            preserveMatchingUnionVariantRequired(retained, retention);
        }
        if (result.isEmpty() && !source.isEmpty()) {
            preserveMinPropertiesEntries(source, result, containerSchema, context);
        }
        return result;
    }

    private record RetentionContext(Set<String> requiredFields, String parent, GenerationContext context) {
        private RetentionContext child(String property) {
            return new RetentionContext(requiredFields, appendPath(parent, property), context);
        }
    }

    private record RetainedObject(JsonObject source, JsonObject result) {
        private void addAllOf(List<String> keys, RetentionContext context) {
            keys.stream().filter(key -> !result.has(key) && source.has(key)).forEach(key -> result.add(key, retainRequired(
                    source.get(key), context.requiredFields(), appendPath(context.parent(), key), context.context())));
        }
    }

    private static void preserveMatchingUnionVariantRequired(RetainedObject retained, RetentionContext retention) {
        GenerationContext context = retention.context();
        if (retention.parent().isEmpty() || context == null || context.rootSchema() == null) {
            return;
        }
        List<List<String>> requiredByVariant = context.schemas().findAll(context.rootSchema(), retention.parent()).stream()
                .<Schema<?>>map(context.schemas()::unwrapArrayItems)
                .filter(Objects::nonNull)
                .map(variant -> extractBranchRequired(variant, context.schemaMap()))
                .filter(Predicate.not(List::isEmpty))
                .toList();
        retained.addAllOf(selectSatisfiedBranch(retained, requiredByVariant, true), retention);
    }

    private static JsonArray enforceUniqueArrayItems(JsonArray source, JsonArray retained, Schema<?> arraySchema) {
        if (arraySchema == null || !Boolean.TRUE.equals(arraySchema.getUniqueItems()) || retained.size() <= 1) {
            return retained;
        }
        JsonArray unique = new JsonArray();
        List<JsonElement> seen = new ArrayList<>();
        for (JsonElement item : retained) {
            if (!seen.contains(item)) {
                seen.add(item);
                unique.add(item);
            }
        }
        int minItems = arraySchema.getMinItems() != null ? arraySchema.getMinItems() : 1;
        if (unique.size() >= minItems) {
            return unique;
        }
        JsonArray distinctSource = new JsonArray();
        List<JsonElement> seenSource = new ArrayList<>();
        for (JsonElement item : source) {
            if (!seenSource.contains(item)) {
                seenSource.add(item);
                distinctSource.add(item.deepCopy());
            }
            if (distinctSource.size() >= minItems) {
                break;
            }
        }
        return distinctSource.size() >= unique.size() ? distinctSource : unique;
    }

    private static void preserveRequiredChoiceBranches(RetainedObject retained, Schema<?> containerSchema, RetentionContext retention) {
        if (containerSchema == null || retained.source().isEmpty()) {
            return;
        }
        List<Schema<?>> choiceOwners = new ArrayList<>();
        collectChoiceOwners(containerSchema, retention.context().schemaMap(), choiceOwners, Collections.newSetFromMap(new IdentityHashMap<>()));
        for (Schema<?> owner : choiceOwners) {
            preserveSingleChoiceGroup(retained, owner.getAnyOf(), false, retention);
            preserveSingleChoiceGroup(retained, owner.getOneOf(), true, retention);
        }
    }

    private static void collectChoiceOwners(Schema<?> schema, Map<String, Schema> schemaMap,
                                            List<Schema<?>> owners, Set<Schema<?>> visited) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(schema, schemaMap);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (CatsModelUtils.hasAnyOf(resolved) || CatsModelUtils.hasOneOf(resolved)) {
            owners.add(resolved);
        }
        if (resolved.getAllOf() != null) {
            resolved.getAllOf().forEach(branch -> collectChoiceOwners(branch, schemaMap, owners, visited));
        }
    }

    private static void preserveSingleChoiceGroup(RetainedObject retained, List<Schema> branches, boolean exclusive, RetentionContext retention) {
        List<List<String>> requiredByBranch = Optional.ofNullable(branches).orElse(List.of()).stream()
                .map(branch -> extractBranchRequired(branch, retention.context().schemaMap()))
                .filter(Predicate.not(List::isEmpty))
                .toList();
        if (requiredByBranch.stream().noneMatch(required -> required.stream().allMatch(retained.result()::has))) {
            retained.addAllOf(selectSatisfiedBranch(retained, requiredByBranch, exclusive), retention);
        }
    }

    private static List<String> selectSatisfiedBranch(RetainedObject retained, List<List<String>> requiredByBranch, boolean exclusive) {
        List<List<String>> candidates = requiredByBranch.stream()
                .filter(required -> required.stream().allMatch(retained.source()::has))
                .toList();
        return candidates.stream()
                .filter(candidate -> !exclusive || matchesExactlyOneBranch(retained.result(), candidate, requiredByBranch))
                .findFirst()
                .or(() -> candidates.stream().findFirst())
                .orElse(List.of());
    }

    private static boolean matchesExactlyOneBranch(JsonObject result, List<String> addedKeys,
                                                   List<List<String>> allBranches) {
        Set<String> keysAfter = new LinkedHashSet<>(result.keySet());
        keysAfter.addAll(addedKeys);
        long matches = allBranches.stream()
                .filter(list -> !list.isEmpty() && keysAfter.containsAll(list))
                .count();
        return matches == 1;
    }

    private static List<String> extractBranchRequired(Schema<?> branch, Map<String, Schema> schemaMap) {
        Set<String> required = new LinkedHashSet<>();
        collectBranchRequired(branch, schemaMap, required, Collections.newSetFromMap(new IdentityHashMap<>()));
        return List.copyOf(required);
    }

    private static void collectBranchRequired(Schema<?> branch, Map<String, Schema> schemaMap,
                                              Set<String> required, Set<Schema<?>> visited) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(branch, schemaMap);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        if (resolved.getRequired() != null) {
            required.addAll(resolved.getRequired());
        }
        if (resolved.getAllOf() != null) {
            resolved.getAllOf().forEach(sub -> collectBranchRequired(sub, schemaMap, required, visited));
        }
    }

    private static Schema<?> resolveContainerSchema(String parent, GenerationContext context) {
        if (context == null) {
            return null;
        }
        Schema<?> schema = parent.isEmpty()
                ? context.rootSchema()
                : (context.requestPropertyTypes() == null ? null : context.requestPropertyTypes().get(parent));
        if (schema != null) {
            return CatsModelUtils.resolveSchema(schema, context.schemaMap());
        }
        List<Schema<?>> candidates = context.schemas().findAll(context.rootSchema(), parent);
        return candidates.isEmpty() ? null : candidates.getFirst();
    }

    private static void preserveMinPropertiesEntries(JsonObject source, JsonObject result,
                                                     Schema<?> containerSchema, GenerationContext context) {
        int needed = effectiveMinProperties(containerSchema, context.schemaMap(), Collections.newSetFromMap(new IdentityHashMap<>()));
        if (needed <= result.size()) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : source.entrySet()) {
            if (result.size() >= needed) {
                break;
            }
            if (!result.has(entry.getKey())) {
                result.add(entry.getKey(), entry.getValue().deepCopy());
            }
        }
    }

    private static int effectiveMinProperties(Schema<?> schema, Map<String, Schema> schemaMap, Set<Schema<?>> visited) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(schema, schemaMap);
        if (resolved == null || !visited.add(resolved)) {
            return 0;
        }
        int min = resolved.getMinProperties() != null ? resolved.getMinProperties() : 0;
        if (resolved.getAllOf() != null) {
            for (Schema<?> branch : resolved.getAllOf()) {
                min = Math.max(min, effectiveMinProperties(branch, schemaMap, visited));
            }
        }
        return min;
    }

    private static String appendPath(String parent, String property) {
        return parent.isEmpty() ? property : parent + "#" + property;
    }

    /**
     * Generates candidate minimal payloads when the strict required-only payload is rejected with 4XX:
     * first a payload retaining required + schema-defaulted/exampled fields (if distinct), followed by
     * payloads retaining required fields + one top-level optional field at a time (up to {@code maxSingleOptional}).
     */
    public static List<String> generateFallbackMinimalPayloads(String payload, List<String> requiredFields,
                                                               String requiredOnlyPayload,
                                                               Map<String, Schema> requestPropertyTypes,
                                                               int maxSingleOptional) {
        if (payload == null || payload.isBlank() || !JsonUtils.isValidJson(payload)) {
            return List.of();
        }
        try {
            JsonElement root = JsonUtils.parseAsJsonElement(payload);
            if (!root.isJsonObject() && !isObjectArray(root)) {
                return List.of();
            }
            Set<String> required = requiredFields == null ? Set.of() : Set.copyOf(requiredFields);
            Set<String> candidates = new LinkedHashSet<>();

            addDefaultedVariantIfDistinct(root, payload, requiredOnlyPayload, required, requestPropertyTypes, candidates);
            addSingleOptionalVariants(root, payload, requiredOnlyPayload, required, maxSingleOptional, candidates);
            if (root.isJsonObject() && requestPropertyTypes != null && !requestPropertyTypes.isEmpty()) {
                addEnumVariantFallbacks(root.getAsJsonObject(), required, requestPropertyTypes, candidates, maxSingleOptional);
            }
            return new ArrayList<>(candidates);
        } catch (RuntimeException _) {
            return List.of();
        }
    }

    private static boolean isObjectArray(JsonElement root) {
        if (!root.isJsonArray() || root.getAsJsonArray().isEmpty()) {
            return false;
        }
        for (JsonElement element : root.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> collectTopLevelKeys(JsonElement root) {
        Set<String> keys = new LinkedHashSet<>();
        if (root.isJsonObject()) {
            keys.addAll(root.getAsJsonObject().keySet());
        } else if (root.isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray()) {
                if (el.isJsonObject()) {
                    keys.addAll(el.getAsJsonObject().keySet());
                }
            }
        }
        return keys;
    }

    private static void addDefaultedVariantIfDistinct(JsonElement root, String payload, String requiredOnlyPayload,
                                                      Set<String> required, Map<String, Schema> requestPropertyTypes,
                                                      Set<String> candidates) {
        if (requestPropertyTypes == null || requestPropertyTypes.isEmpty()) {
            return;
        }
        Set<String> requiredOrDefaulted = new LinkedHashSet<>(required);
        requestPropertyTypes.forEach((field, schema) -> {
            if (field != null && schema != null && (schema.getDefault() != null || schema.getExample() != null)) {
                requiredOrDefaulted.add(field);
            }
        });
        if (!requiredOrDefaulted.equals(required)) {
            String withDefaults = JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(retainRequired(root, requiredOrDefaulted, ""));
            if (!withDefaults.equals(requiredOnlyPayload) && !withDefaults.equals(payload)) {
                candidates.add(withDefaults);
            }
        }
    }

    private static void addSingleOptionalVariants(JsonElement root, String payload, String requiredOnlyPayload,
                                                  Set<String> required, int maxSingleOptional, Set<String> candidates) {
        int addedSingle = 0;
        for (String topKey : collectTopLevelKeys(root)) {
            if (addedSingle >= maxSingleOptional) {
                break;
            }
            if (!required.contains(topKey) && !isServerGeneratedField(topKey, Set.of())) {
                Set<String> singlePlusRequired = new LinkedHashSet<>(required);
                singlePlusRequired.add(topKey);
                String candidate = JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(retainRequired(root, singlePlusRequired, ""));
                if (!candidate.equals(requiredOnlyPayload) && !candidate.equals(payload) && candidates.add(candidate)) {
                    addedSingle++;
                }
            }
        }
    }

    private static void addEnumVariantFallbacks(JsonObject rootObj, Set<String> required,
                                                Map<String, Schema> requestPropertyTypes, Set<String> candidates,
                                                int maxCandidates) {
        for (Map.Entry<String, JsonElement> entry : rootObj.entrySet()) {
            if (candidates.size() >= maxCandidates) {
                return;
            }
            String topKey = entry.getKey();
            Schema<?> schema = requestPropertyTypes.get(topKey);
            if (schema != null && schema.getEnum() != null && schema.getEnum().size() > 1) {
                addVariantsForEnumField(rootObj, required, topKey, schema.getEnum(), candidates, maxCandidates);
            }
        }
    }

    private static void addVariantsForEnumField(JsonObject rootObj, Set<String> required, String topKey,
                                                List<?> enumValues, Set<String> candidates, int maxCandidates) {
        for (Object enumVal : enumValues) {
            if (candidates.size() >= maxCandidates) {
                return;
            }
            if (enumVal != null) {
                String enumStr = String.valueOf(enumVal);
                candidates.add(buildEnumVariantJson(rootObj, topKey, enumStr,
                        otherKey -> isRequiredOrIdentifierSibling(otherKey, required)));
                if (candidates.size() < maxCandidates) {
                    candidates.add(buildEnumVariantJson(rootObj, topKey, enumStr,
                            otherKey -> !isServerGeneratedField(otherKey, Set.of())));
                }
            }
        }
    }

    private static boolean isRequiredOrIdentifierSibling(String otherKey, Set<String> required) {
        String normOther = normalize(otherKey);
        return required.contains(otherKey)
                || "key".equals(normOther)
                || WordUtils.IDENTIFIER_SUFFIXES.stream().anyMatch(normOther::endsWith);
    }

    private static String buildEnumVariantJson(JsonObject rootObj, String topKey, String enumStr,
                                               Predicate<String> includeSibling) {
        JsonObject variant = new JsonObject();
        variant.addProperty(topKey, enumStr);
        for (Map.Entry<String, JsonElement> other : rootObj.entrySet()) {
            String otherKey = other.getKey();
            if (!otherKey.equals(topKey) && includeSibling.test(otherKey)) {
                variant.add(otherKey, other.getValue().deepCopy());
            }
        }
        return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(variant);
    }
}
