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
        Map<String, List<Schema<?>>> overrides = new LinkedHashMap<>();
        Set<String> discriminatorPaths = new HashSet<>();
        walk(rootSchema, rootNode, "", false, 0, overrides, discriminatorPaths, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (overrides.isEmpty()) {
            return safeBase;
        }
        Map<String, Schema> merged = new LinkedHashMap<>(safeBase);
        overrides.forEach((path, schemas) -> applyOverride(merged, path, schemas, discriminatorPaths));
        return Collections.unmodifiableMap(merged);
    }

    private static JsonNode parseJson(String json) {
        try {
            return JsonUtils.getSimpleObjectMapper().readTree(json);
        } catch (Exception _) {
            return null;
        }
    }

    private boolean containsPolymorphicChoice(Schema<?> schema) {
        return containsPolymorphicChoice(schema, Collections.newSetFromMap(new IdentityHashMap<>()), new LinkedHashSet<>(), 0);
    }

    @SuppressWarnings("unchecked")
    private boolean containsPolymorphicChoice(Schema<?> schema, Set<Schema<?>> visited, Set<String> visitedRefs, int depth) {
        if (schema == null || depth > MAX_DEPTH || !visited.add(schema)) {
            return false;
        }
        if (StringUtils.isNotBlank(schema.get$ref()) && !visitedRefs.add(schema.get$ref())) {
            return false;
        }
        if (hasChoices(schema) || schema.getDiscriminator() != null) {
            return true;
        }
        Schema<?> resolved = resolveRef(schema);
        if (resolved != schema && containsPolymorphicChoice(resolved, visited, visitedRefs, depth + 1)) {
            return true;
        }
        if (schema.getAllOf() != null && schema.getAllOf().stream().anyMatch(s -> containsPolymorphicChoice(s, visited, visitedRefs, depth + 1))) {
            return true;
        }
        if (schema.getItems() != null && containsPolymorphicChoice(schema.getItems(), visited, visitedRefs, depth + 1)) {
            return true;
        }
        if (schema.getProperties() != null) {
            for (Object prop : schema.getProperties().values()) {
                if (prop instanceof Schema<?> propSchema && containsPolymorphicChoice(propSchema, visited, visitedRefs, depth + 1)) {
                    return true;
                }
            }
        }
        return schema.getAdditionalProperties() instanceof Schema<?> addProps
                && containsPolymorphicChoice(addProps, visited, visitedRefs, depth + 1);
    }

    private static boolean hasChoices(Schema<?> schema) {
        return !CatsUtil.isEmpty(schema.getOneOf()) || !CatsUtil.isEmpty(schema.getAnyOf());
    }

    private void walk(Schema<?> rawSchema, JsonNode node, String path, boolean insideVariant,
                      int depth, Map<String, List<Schema<?>>> overrides, Set<String> discriminatorPaths,
                      Set<Schema<?>> activeAtNode) {
        if (rawSchema == null || node == null || node.isNull() || depth > MAX_DEPTH) {
            return;
        }
        Schema<?> resolved = resolveRef(rawSchema);
        if (!activeAtNode.add(resolved)) {
            return;
        }
        try {
            if (resolved != rawSchema) {
                walkStructure(rawSchema, node, path, insideVariant, depth, overrides, discriminatorPaths, activeAtNode);
            }
            walkStructure(resolved, node, path, insideVariant, depth, overrides, discriminatorPaths, activeAtNode);
        } finally {
            activeAtNode.remove(resolved);
        }
    }

    private void walkStructure(Schema<?> schema, JsonNode node, String path, boolean insideVariant,
                               int depth, Map<String, List<Schema<?>>> overrides, Set<String> discriminatorPaths,
                               Set<Schema<?>> activeAtNode) {
        if (schema.getAllOf() != null) {
            for (Schema<?> part : schema.getAllOf()) {
                walk(part, node, path, insideVariant, depth + 1, overrides, discriminatorPaths, activeAtNode);
            }
        }
        if (schema.getDiscriminator() != null && StringUtils.isNotBlank(schema.getDiscriminator().getPropertyName())) {
            String discProp = schema.getDiscriminator().getPropertyName();
            discriminatorPaths.add(path.isEmpty() ? discProp : path + "#" + discProp);
        }
        Optional<Schema<?>> subtype = resolveDiscriminatorSubtype(schema, node);
        if (subtype.isPresent()) {
            walk(subtype.get(), node, path, true, depth + 1, overrides, discriminatorPaths, activeAtNode);
        } else if (hasChoices(schema)) {
            walkChoices(schema, node, path, depth, overrides, discriminatorPaths, activeAtNode);
        }
        if (node.isObject()) {
            walkObjectProperties(schema, node, path, insideVariant, depth, overrides, discriminatorPaths);
        } else if (node.isArray() && !node.isEmpty() && schema.getItems() != null) {
            walk(schema.getItems(), node.get(0), path, insideVariant, depth + 1, overrides, discriminatorPaths,
                    Collections.newSetFromMap(new IdentityHashMap<>()));
        }
    }

    private void walkChoices(Schema<?> schema, JsonNode node, String path, int depth,
                             Map<String, List<Schema<?>>> overrides, Set<String> discriminatorPaths,
                             Set<Schema<?>> activeAtNode) {
        boolean isOneOf = !CatsUtil.isEmpty(schema.getOneOf());
        List<Schema<?>> rawBranches = (isOneOf ? schema.getOneOf() : schema.getAnyOf()).stream()
                .<Schema<?>>map(s -> (Schema<?>) s)
                .filter(Objects::nonNull)
                .filter(branch -> !isNullOnlySchema(branch))
                .toList();
        if (rawBranches.isEmpty()) {
            return;
        }
        List<Schema<?>> selected = selectMatchingBranches(rawBranches, node, isOneOf);
        for (Schema<?> branch : selected) {
            Schema<?> resolvedBranch = resolveRef(branch);
            if (!path.isEmpty() && resolvedBranch != null && !hasChoices(resolvedBranch)) {
                recordOverride(overrides, path, resolvedBranch);
            }
            walk(branch, node, path, true, depth + 1, overrides, discriminatorPaths, activeAtNode);
        }
    }

    @SuppressWarnings("unchecked")
    private void walkObjectProperties(Schema<?> schema, JsonNode node, String path, boolean insideVariant,
                                      int depth, Map<String, List<Schema<?>>> overrides, Set<String> discriminatorPaths) {
        Map<String, Schema> props = schema.getProperties();
        if (props != null) {
            for (Map.Entry<String, Schema> entry : props.entrySet()) {
                String propName = entry.getKey();
                Schema<?> propSchema = entry.getValue();
                String childPath = path.isEmpty() ? propName : path + "#" + propName;
                Schema<?> resolvedProp = resolveRef(propSchema);
                if (insideVariant && resolvedProp != null && !hasChoices(resolvedProp)) {
                    recordOverride(overrides, childPath, resolvedProp);
                }
                if (node.has(propName)) {
                    walk(propSchema, node.get(propName), childPath, insideVariant, depth + 1, overrides,
                            discriminatorPaths, Collections.newSetFromMap(new IdentityHashMap<>()));
                }
            }
        }
        if (schema.getAdditionalProperties() instanceof Schema<?> addProps
                && addProps.getBooleanSchemaValue() == null) {
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                if (props != null && props.containsKey(field.getKey())) {
                    continue;
                }
                String childPath = path.isEmpty() ? field.getKey() : path + "#" + field.getKey();
                Schema<?> resolvedAdd = resolveRef(addProps);
                if (insideVariant && resolvedAdd != null && !hasChoices(resolvedAdd)) {
                    recordOverride(overrides, childPath, resolvedAdd);
                }
                walk(addProps, field.getValue(), childPath, insideVariant, depth + 1, overrides,
                        discriminatorPaths, Collections.newSetFromMap(new IdentityHashMap<>()));
            }
        }
    }

    private List<Schema<?>> selectMatchingBranches(List<Schema<?>> branches, JsonNode node, boolean isOneOf) {
        List<Schema<?>> strictlyAccepted = branches.stream()
                .filter(branch -> validator.acceptsExample(node, branch, ExampleValueValidator.Direction.REQUEST))
                .toList();
        List<Schema<?>> pool = strictlyAccepted.isEmpty() ? branches : strictlyAccepted;
        if (pool.size() == 1) {
            return pool;
        }
        return pool.stream()
                .max(Comparator.comparingInt(branch -> scoreBranch(branch, node)))
                .map(branch -> List.<Schema<?>>of(branch))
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
        collectObjectProperties(branch, declaredProps, Collections.newSetFromMap(new IdentityHashMap<>()));
        int score = 0;
        for (Map.Entry<String, Schema<?>> entry : declaredProps.entrySet()) {
            if (!node.has(entry.getKey())) {
                continue;
            }
            score += 10;
            Schema<?> propResolved = resolveRef(entry.getValue());
            if (propResolved != null && matchesConstOrEnum(propResolved, node.get(entry.getKey()))) {
                score += 20;
            }
        }
        return score;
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
        if (matchesConstOrEnum(resolved, node)) {
            score += 20;
        }
        return score;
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
        if (resolved.getProperties() != null) {
            resolved.getProperties().forEach((k, v) -> target.putIfAbsent(String.valueOf(k), (Schema<?>) v));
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
        Map<String, String> mapping = discriminator.getMapping();
        if (!CatsUtil.isEmpty(mapping)) {
            String mapped = mapping.get(discValue);
            if (mapped == null) {
                mapped = mapping.entrySet().stream()
                        .filter(e -> e.getKey().equalsIgnoreCase(discValue))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElse(null);
            }
            if (mapped != null) {
                Schema<?> target = schemaResolver.apply(mapped);
                if (target != null && target != schema) {
                    return Optional.of(target);
                }
            }
        }
        for (Schema<?> variant : CatsModelUtils.getChoiceBranches(schema)) {
            if (variant.get$ref() != null && CatsModelUtils.getSimpleRef(variant.get$ref()).equalsIgnoreCase(discValue)) {
                Schema<?> target = schemaResolver.apply(variant.get$ref());
                if (target != null && target != schema) {
                    return Optional.of(target);
                }
            }
        }
        Schema<?> byName = schemaMap.get(discValue);
        return byName != null && byName != schema ? Optional.of(byName) : Optional.empty();
    }

    private static void recordOverride(Map<String, List<Schema<?>>> overrides, String path, Schema<?> schema) {
        List<Schema<?>> list = overrides.computeIfAbsent(path, _ -> new ArrayList<>());
        if (list.stream().noneMatch(existing -> existing == schema)) {
            list.add(schema);
        }
    }

    private static void applyOverride(Map<String, Schema> merged, String path, List<Schema<?>> schemas,
                                      Set<String> discriminatorPaths) {
        Schema<?> chosen = schemas.size() == 1 ? schemas.getFirst() : mergeSchemas(schemas);
        Schema<?> existing = merged.get(path);
        if (discriminatorPaths.contains(path) && existing != null && !CatsUtil.isEmpty(existing.getEnum())
                && CatsUtil.isEmpty(chosen.getEnum()) && chosen.getConst() == null
                && Objects.equals(existing.getType(), chosen.getType()) && isSameBoundsAndPattern(existing, chosen)) {
            return;
        }
        merged.put(path, chosen);
    }

    private static boolean isSameBoundsAndPattern(Schema<?> a, Schema<?> b) {
        return Objects.equals(a.getMinimum(), b.getMinimum())
                && Objects.equals(a.getMaximum(), b.getMaximum())
                && Objects.equals(a.getMinLength(), b.getMinLength())
                && Objects.equals(a.getMaxLength(), b.getMaxLength())
                && Objects.equals(a.getPattern(), b.getPattern())
                && Objects.equals(a.getFormat(), b.getFormat());
    }

    private static Schema<?> mergeSchemas(List<Schema<?>> schemas) {
        Schema<?> merged = CatsModelUtils.copySchema(schemas.getFirst());
        for (int i = 1; i < schemas.size(); i++) {
            mergeConstraintsInto(merged, schemas.get(i));
        }
        return merged;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void mergeConstraintsInto(Schema target, Schema<?> source) {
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

    private Schema<?> resolveRef(Schema<?> schema) {
        if (schema == null || schema.get$ref() == null) {
            return schema;
        }
        Schema<?> resolved = schemaResolver.apply(schema.get$ref());
        return resolved != null ? resolved : schema;
    }
}
