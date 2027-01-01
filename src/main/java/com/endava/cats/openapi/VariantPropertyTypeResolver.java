package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Resolves per-variant property schemas for a concrete JSON payload by following the exact
 * {@code oneOf}, {@code anyOf}, and {@code discriminator} branches satisfied by that payload.
 * Prevents sibling union branches that declare the same property name with different constraints
 * from overwriting each other in {@code requestPropertyTypes}.
 */
final class VariantPropertyTypeResolver {
    private static final int MAX_DEPTH = 32;

    private final Map<String, Schema> schemaMap;
    private final Function<String, Schema<?>> schemaResolver;
    private final ExampleValueValidator validator;

    private record ChoiceScanState(Set<Schema<?>> visited, Set<String> visitedRefs) {
    }

    private record WalkPosition(JsonNode node, String path, boolean insideVariant, int depth) {
        WalkPosition deeper(int nextDepth) {
            return new WalkPosition(node, path, insideVariant, nextDepth);
        }

        WalkPosition enterVariant() {
            return new WalkPosition(node, path, true, depth + 1);
        }

        WalkPosition child(JsonNode childNode, String childPath) {
            return new WalkPosition(childNode, childPath, insideVariant, depth + 1);
        }
    }

    private record WalkState(Map<String, List<Schema<?>>> overrides, Set<String> discriminatorPaths) {
        void recordOverride(String path, Schema<?> schema) {
            List<Schema<?>> list = overrides.computeIfAbsent(path, _ -> new ArrayList<>());
            if (list.stream().noneMatch(existing -> existing == schema)) {
                list.add(schema);
            }
        }
    }

    VariantPropertyTypeResolver(Map<String, Schema> schemaMap,
                                Function<String, Schema<?>> schemaResolver,
                                ExampleValueValidator validator) {
        this.schemaMap = schemaMap != null ? schemaMap : Map.of();
        this.schemaResolver = schemaResolver;
        this.validator = validator;
    }

    Map<String, Schema> resolve(Schema<?> rootSchema, String exampleJson, Map<String, Schema> baseRequestDataTypes) {
        Map<String, Schema> safeBase = baseRequestDataTypes != null ? baseRequestDataTypes : Map.of();
        if (rootSchema == null || StringUtils.isBlank(exampleJson) || !containsPolymorphicChoice(rootSchema)) {
            return safeBase;
        }
        JsonNode rootNode = parseJson(exampleJson);
        if (rootNode == null || rootNode.isNull()) {
            return safeBase;
        }
        WalkState state = new WalkState(new LinkedHashMap<>(), new HashSet<>());
        walk(rootSchema, new WalkPosition(rootNode, "", false, 0), state, newIdentitySet());
        if (state.overrides().isEmpty()) {
            return safeBase;
        }
        Map<String, Schema> merged = new LinkedHashMap<>(safeBase);
        state.overrides().forEach((path, schemas) -> applyOverride(merged, path, schemas, state.discriminatorPaths()));
        return Collections.unmodifiableMap(merged);
    }

    private static Set<Schema<?>> newIdentitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static JsonNode parseJson(String json) {
        try {
            return JsonUtils.getSimpleObjectMapper().readTree(json);
        } catch (Exception _) {
            return null;
        }
    }

    private boolean containsPolymorphicChoice(Schema<?> schema) {
        return containsPolymorphicChoice(schema, new ChoiceScanState(newIdentitySet(), new LinkedHashSet<>()), 0);
    }

    private boolean containsPolymorphicChoice(Schema<?> schema, ChoiceScanState scan, int depth) {
        if (!canVisitForChoiceScan(schema, scan, depth)) {
            return false;
        }
        if (hasChoices(schema) || schema.getDiscriminator() != null) {
            return true;
        }
        Schema<?> resolved = resolveRef(schema);
        if (resolved != schema && containsPolymorphicChoice(resolved, scan, depth + 1)) {
            return true;
        }
        return containsPolymorphicChoiceInChildren(schema, scan, depth + 1);
    }

    private static boolean canVisitForChoiceScan(Schema<?> schema, ChoiceScanState scan, int depth) {
        if (schema == null || depth > MAX_DEPTH || !scan.visited().add(schema)) {
            return false;
        }
        return StringUtils.isBlank(schema.get$ref()) || scan.visitedRefs().add(schema.get$ref());
    }

    @SuppressWarnings("unchecked")
    private boolean containsPolymorphicChoiceInChildren(Schema<?> schema, ChoiceScanState scan, int nextDepth) {
        if (schema.getAllOf() != null && containsChoiceInList(schema.getAllOf(), scan, nextDepth)) {
            return true;
        }
        if (schema.getItems() != null && containsPolymorphicChoice(schema.getItems(), scan, nextDepth)) {
            return true;
        }
        if (schema.getProperties() != null && containsChoiceInProperties(schema.getProperties(), scan, nextDepth)) {
            return true;
        }
        return schema.getAdditionalProperties() instanceof Schema<?> addProps
                && containsPolymorphicChoice(addProps, scan, nextDepth);
    }

    private boolean containsChoiceInList(List<Schema> schemas, ChoiceScanState scan, int nextDepth) {
        return schemas.stream().anyMatch(s -> containsPolymorphicChoice(s, scan, nextDepth));
    }

    private boolean containsChoiceInProperties(Map<String, Schema> properties, ChoiceScanState scan, int nextDepth) {
        return properties.values().stream()
                .filter(Objects::nonNull)
                .anyMatch(propSchema -> containsPolymorphicChoice(propSchema, scan, nextDepth));
    }

    private static boolean hasChoices(Schema<?> schema) {
        return !CatsUtil.isEmpty(schema.getOneOf()) || !CatsUtil.isEmpty(schema.getAnyOf());
    }

    private void walk(Schema<?> rawSchema, WalkPosition pos, WalkState state, Set<Schema<?>> activeAtNode) {
        if (rawSchema == null || pos.node() == null || pos.node().isNull() || pos.depth() > MAX_DEPTH) {
            return;
        }
        Schema<?> resolved = resolveRef(rawSchema);
        if (!activeAtNode.add(resolved)) {
            return;
        }
        try {
            if (resolved != rawSchema) {
                walkStructure(rawSchema, pos, state, activeAtNode);
            }
            walkStructure(resolved, pos, state, activeAtNode);
        } finally {
            activeAtNode.remove(resolved);
        }
    }

    private void walkStructure(Schema<?> schema, WalkPosition pos, WalkState state, Set<Schema<?>> activeAtNode) {
        if (schema.getAllOf() != null) {
            WalkPosition nextPos = pos.deeper(pos.depth() + 1);
            schema.getAllOf().forEach(part -> walk(part, nextPos, state, activeAtNode));
        }
        recordDiscriminatorPath(schema, pos.path(), state);
        Optional<Schema<?>> subtype = resolveDiscriminatorSubtype(schema, pos.node());
        if (subtype.isPresent()) {
            walk(subtype.get(), pos.enterVariant(), state, activeAtNode);
        } else if (hasChoices(schema)) {
            walkChoices(schema, pos, state, activeAtNode);
        }
        walkCompositeNode(schema, pos, state);
    }

    private static void recordDiscriminatorPath(Schema<?> schema, String path, WalkState state) {
        if (schema.getDiscriminator() != null && StringUtils.isNotBlank(schema.getDiscriminator().getPropertyName())) {
            String discProp = schema.getDiscriminator().getPropertyName();
            state.discriminatorPaths().add(childPath(path, discProp));
        }
    }

    private void walkCompositeNode(Schema<?> schema, WalkPosition pos, WalkState state) {
        if (pos.node().isObject()) {
            walkObjectProperties(schema, pos, state);
        } else if (pos.node().isArray() && !pos.node().isEmpty() && schema.getItems() != null) {
            walk(schema.getItems(), pos.child(pos.node().get(0), pos.path()), state, newIdentitySet());
        }
    }

    private void walkChoices(Schema<?> schema, WalkPosition pos, WalkState state, Set<Schema<?>> activeAtNode) {
        List<Schema> declaredBranches = !CatsUtil.isEmpty(schema.getOneOf()) ? schema.getOneOf() : schema.getAnyOf();
        List<Schema<?>> rawBranches = declaredBranches.stream()
                .filter(Objects::nonNull)
                .filter(branch -> !isNullOnlySchema(branch))
                .map(VariantPropertyTypeResolver::asWildcard)
                .toList();
        if (rawBranches.isEmpty()) {
            return;
        }
        for (Schema<?> branch : selectMatchingBranches(rawBranches, pos.node())) {
            Schema<?> resolvedBranch = resolveRef(branch);
            if (!pos.path().isEmpty() && resolvedBranch != null && !hasChoices(resolvedBranch)) {
                state.recordOverride(pos.path(), resolvedBranch);
            }
            walk(branch, pos.enterVariant(), state, activeAtNode);
        }
    }

    @SuppressWarnings("unchecked")
    private void walkObjectProperties(Schema<?> schema, WalkPosition pos, WalkState state) {
        Map<String, Schema> props = schema.getProperties();
        if (props != null) {
            walkDeclaredProperties(props, pos, state);
        }
        if (schema.getAdditionalProperties() instanceof Schema<?> addProps
                && addProps.getBooleanSchemaValue() == null) {
            walkAdditionalProperties(addProps, props, pos, state);
        }
    }

    private void walkDeclaredProperties(Map<String, Schema> props, WalkPosition pos, WalkState state) {
        for (Map.Entry<String, Schema> entry : props.entrySet()) {
            String propName = entry.getKey();
            Schema<?> propSchema = entry.getValue();
            String child = childPath(pos.path(), propName);
            recordVariantPropertyOverride(propSchema, child, pos.insideVariant(), state);
            if (pos.node().has(propName)) {
                walk(propSchema, pos.child(pos.node().get(propName), child), state, newIdentitySet());
            }
        }
    }

    private void walkAdditionalProperties(Schema<?> addProps, Map<String, Schema> declaredProps,
                                          WalkPosition pos, WalkState state) {
        for (Map.Entry<String, JsonNode> field : pos.node().properties()) {
            if (declaredProps != null && declaredProps.containsKey(field.getKey())) {
                continue;
            }
            String child = childPath(pos.path(), field.getKey());
            recordVariantPropertyOverride(addProps, child, pos.insideVariant(), state);
            walk(addProps, pos.child(field.getValue(), child), state, newIdentitySet());
        }
    }

    private void recordVariantPropertyOverride(Schema<?> propSchema, String childPath, boolean insideVariant, WalkState state) {
        if (!insideVariant) {
            return;
        }
        Schema<?> resolvedProp = resolveRef(propSchema);
        if (resolvedProp != null && !hasChoices(resolvedProp)) {
            state.recordOverride(childPath, resolvedProp);
        }
    }

    private static String childPath(String parentPath, String propertyName) {
        return parentPath.isEmpty() ? propertyName : parentPath + "#" + propertyName;
    }

    private List<Schema<?>> selectMatchingBranches(List<Schema<?>> branches, JsonNode node) {
        List<Schema<?>> strictlyAccepted = branches.stream()
                .filter(branch -> validator.acceptsExample(node, branch, ExampleValueValidator.Direction.REQUEST))
                .toList();
        List<Schema<?>> pool = strictlyAccepted.isEmpty() ? branches : strictlyAccepted;
        if (pool.size() == 1) {
            return pool;
        }
        return pool.stream()
                .max(Comparator.comparingInt(branch -> scoreBranch(branch, node)))
                .<List<Schema<?>>>map(List::of)
                .orElseGet(List::of);
    }

    private int scoreBranch(Schema<?> branch, JsonNode node) {
        Schema<?> resolved = resolveRef(branch);
        if (resolved == null) {
            return Integer.MIN_VALUE;
        }
        if (!node.isObject()) {
            return scoreScalarOrArrayBranch(resolved, node);
        }
        Map<String, Schema<?>> declaredProps = new LinkedHashMap<>();
        collectObjectProperties(branch, declaredProps, newIdentitySet());
        return declaredProps.entrySet().stream()
                .filter(entry -> node.has(entry.getKey()))
                .mapToInt(entry -> scoreMatchingProperty(entry.getValue(), node.get(entry.getKey())))
                .sum();
    }

    private int scoreMatchingProperty(Schema<?> propSchema, JsonNode propValue) {
        Schema<?> resolved = resolveRef(propSchema);
        return resolved != null && matchesConstOrEnum(resolved, propValue) ? 30 : 10;
    }

    private int scoreScalarOrArrayBranch(Schema<?> resolved, JsonNode node) {
        int score = 0;
        if (node.isTextual() && CatsModelUtils.isStringSchema(resolved)) {
            score += 10;
        } else if (node.isIntegralNumber() && CatsModelUtils.isIntegerSchema(resolved)) {
            score += 15;
        } else if (node.isNumber() && (CatsModelUtils.isNumberSchema(resolved) || CatsModelUtils.isIntegerSchema(resolved))) {
            score += 10;
        } else if (node.isBoolean() && CatsModelUtils.isBooleanSchema(resolved)) {
            score += 10;
        } else if (node.isArray() && CatsModelUtils.isArraySchema(resolved)) {
            score += 10;
        }
        return matchesConstOrEnum(resolved, node) ? score + 20 : score;
    }

    private static boolean matchesConstOrEnum(Schema<?> schema, JsonNode node) {
        if (node == null || !node.isValueNode()) {
            return false;
        }
        String text = node.asText();
        if (schema.getConst() != null && String.valueOf(schema.getConst()).equals(text)) {
            return true;
        }
        return !CatsUtil.isEmpty(schema.getEnum())
                && schema.getEnum().stream().anyMatch(v -> v != null && String.valueOf(v).equals(text));
    }

    @SuppressWarnings("unchecked")
    private void collectObjectProperties(Schema<?> schema, Map<String, Schema<?>> target, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveRef(schema);
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        Map<String, Schema> props = resolved.getProperties();
        if (props != null) {
            props.forEach((k, v) -> target.putIfAbsent(String.valueOf(k), v));
        }
        if (resolved.getAllOf() != null) {
            resolved.getAllOf().forEach(part -> collectObjectProperties(part, target, visited));
        }
    }

    private Optional<Schema<?>> resolveDiscriminatorSubtype(Schema<?> schema, JsonNode node) {
        Discriminator discriminator = schema.getDiscriminator();
        if (discriminator == null || !node.isObject() || StringUtils.isBlank(discriminator.getPropertyName())) {
            return Optional.empty();
        }
        JsonNode discNode = node.get(discriminator.getPropertyName());
        if (discNode == null || !discNode.isValueNode()) {
            return Optional.empty();
        }
        String discValue = discNode.asText();
        return resolveMappedDiscriminator(schema, discriminator.getMapping(), discValue)
                .or(() -> resolveChoiceBranchDiscriminator(schema, discValue))
                .or(() -> resolveSchemaMapDiscriminator(schema, discValue));
    }

    private Optional<Schema<?>> resolveMappedDiscriminator(Schema<?> schema, Map<String, String> mapping, String discValue) {
        if (CatsUtil.isEmpty(mapping)) {
            return Optional.empty();
        }
        String mapped = mapping.get(discValue);
        if (mapped == null) {
            mapped = mapping.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(discValue))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
        }
        return resolveDistinctTarget(schema, mapped);
    }

    private Optional<Schema<?>> resolveChoiceBranchDiscriminator(Schema<?> schema, String discValue) {
        return CatsModelUtils.getChoiceBranches(schema).stream()
                .map(Schema::get$ref)
                .filter(Objects::nonNull)
                .filter(ref -> CatsModelUtils.getSimpleRef(ref).equalsIgnoreCase(discValue))
                .map(ref -> resolveDistinctTarget(schema, ref))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private Optional<Schema<?>> resolveSchemaMapDiscriminator(Schema<?> schema, String discValue) {
        Schema<?> byName = schemaMap.get(discValue);
        return byName != null && byName != schema ? Optional.of(byName) : Optional.empty();
    }

    private Optional<Schema<?>> resolveDistinctTarget(Schema<?> currentSchema, String ref) {
        if (ref == null) {
            return Optional.empty();
        }
        Schema<?> target = schemaResolver.apply(ref);
        return target != null && target != currentSchema ? Optional.of(target) : Optional.empty();
    }

    private static void applyOverride(Map<String, Schema> merged, String path, List<Schema<?>> schemas,
                                      Set<String> discriminatorPaths) {
        Schema<?> chosen = schemas.size() == 1 ? schemas.getFirst() : mergeSchemas(schemas);
        Schema<?> existing = merged.get(path);
        if (shouldPreserveDiscriminatorEnum(path, existing, chosen, discriminatorPaths)) {
            return;
        }
        merged.put(path, chosen);
    }

    private static boolean shouldPreserveDiscriminatorEnum(String path, Schema<?> existing, Schema<?> chosen,
                                                           Set<String> discriminatorPaths) {
        return discriminatorPaths.contains(path)
                && existing != null
                && !CatsUtil.isEmpty(existing.getEnum())
                && CatsUtil.isEmpty(chosen.getEnum())
                && chosen.getConst() == null
                && Objects.equals(existing.getType(), chosen.getType())
                && isSameBoundsAndPattern(existing, chosen);
    }

    private static boolean isSameBoundsAndPattern(Schema<?> a, Schema<?> b) {
        return sameDecimal(a.getMinimum(), b.getMinimum())
                && sameDecimal(a.getMaximum(), b.getMaximum())
                && Objects.equals(a.getMinLength(), b.getMinLength())
                && Objects.equals(a.getMaxLength(), b.getMaxLength())
                && Objects.equals(a.getPattern(), b.getPattern())
                && Objects.equals(a.getFormat(), b.getFormat());
    }

    private static boolean sameDecimal(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : (b != null && a.compareTo(b) == 0);
    }

    private static Schema<?> mergeSchemas(List<Schema<?>> schemas) {
        Schema<?> merged = CatsModelUtils.copySchema(schemas.getFirst());
        if (schemas.getFirst().getType() == null) {
            merged.setType(null);
        }
        for (int i = 1; i < schemas.size(); i++) {
            mergeConstraintsInto(merged, schemas.get(i));
        }
        return merged;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void mergeConstraintsInto(Schema target, Schema<?> source) {
        mergeTypeAndStringConstraints(target, source);
        mergeNumericConstraints(target, source);
        mergeEnumAndMetaConstraints(target, source);
    }

    @SuppressWarnings("rawtypes")
    private static void mergeTypeAndStringConstraints(Schema target, Schema<?> source) {
        if (target.getType() == null && source.getType() != null) {
            target.setType(source.getType());
        }
        if (target.getFormat() == null && source.getFormat() != null) {
            target.setFormat(source.getFormat());
        }
        if (target.getPattern() == null && source.getPattern() != null) {
            target.setPattern(source.getPattern());
        }
        target.setMinLength(maxInt(target.getMinLength(), source.getMinLength()));
        target.setMaxLength(minInt(target.getMaxLength(), source.getMaxLength()));
    }

    @SuppressWarnings("rawtypes")
    private static void mergeNumericConstraints(Schema target, Schema<?> source) {
        target.setMinimum(maxDecimal(target.getMinimum(), source.getMinimum()));
        target.setMaximum(minDecimal(target.getMaximum(), source.getMaximum()));
        if (Boolean.TRUE.equals(source.getExclusiveMinimum())) {
            target.setExclusiveMinimum(true);
        }
        if (Boolean.TRUE.equals(source.getExclusiveMaximum())) {
            target.setExclusiveMaximum(true);
        }
        target.setExclusiveMinimumValue(maxDecimal(target.getExclusiveMinimumValue(), source.getExclusiveMinimumValue()));
        target.setExclusiveMaximumValue(minDecimal(target.getExclusiveMaximumValue(), source.getExclusiveMaximumValue()));
        if (target.getMultipleOf() == null && source.getMultipleOf() != null) {
            target.setMultipleOf(source.getMultipleOf());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void mergeEnumAndMetaConstraints(Schema target, Schema<?> source) {
        if (CatsUtil.isEmpty(target.getEnum()) && !CatsUtil.isEmpty(source.getEnum())) {
            target.setEnum(new ArrayList<>(source.getEnum()));
        }
        if (target.getConst() == null && source.getConst() != null) {
            target.setConst(source.getConst());
        }
        if (target.getDescription() == null && source.getDescription() != null) {
            target.setDescription(source.getDescription());
        }
    }

    private static Integer maxInt(Integer a, Integer b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : Math.max(a, b);
    }

    private static Integer minInt(Integer a, Integer b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : Math.min(a, b);
    }

    private static BigDecimal maxDecimal(BigDecimal a, BigDecimal b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : a.max(b);
    }

    private static BigDecimal minDecimal(BigDecimal a, BigDecimal b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : a.min(b);
    }

    private boolean isNullOnlySchema(Schema<?> schema) {
        Schema<?> resolved = resolveRef(schema);
        if (resolved == null || !CatsUtil.isEmpty(resolved.getProperties())) {
            return false;
        }
        boolean oas30Null = "null".equalsIgnoreCase(resolved.getType()) && CatsUtil.isEmpty(resolved.getTypes());
        boolean oas31Null = resolved.getType() == null && resolved.getTypes() != null
                && resolved.getTypes().size() == 1 && resolved.getTypes().contains("null");
        return oas30Null || oas31Null;
    }

    private static Schema<?> asWildcard(Schema<?> schema) {
        return schema;
    }

    private Schema<?> resolveRef(Schema<?> schema) {
        if (schema == null || schema.get$ref() == null) {
            return schema;
        }
        Schema<?> resolved = schemaResolver.apply(schema.get$ref());
        return resolved != null ? resolved : schema;
    }
}
