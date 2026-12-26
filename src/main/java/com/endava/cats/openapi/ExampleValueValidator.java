package com.endava.cats.openapi;

import com.endava.cats.openapi.DiscriminatorValueInference.DiscriminatorContext;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.WordUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.core.util.Json;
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
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Validates JSON example/default values against OpenAPI 3.0/3.1 schemas, including composed schemas
 * ({@code allOf}/{@code oneOf}/{@code anyOf}/{@code discriminator}), object constraints ({@code required},
 * {@code additionalProperties}, {@code minProperties}/{@code maxProperties}), {@code const}, {@code enum},
 * scalar constraints, and direction-aware {@code readOnly}/{@code writeOnly} required-property semantics.
 */
public final class ExampleValueValidator {
    private static final int MAX_DEPTH = 16;
    private static final String STRING = "string";
    private static final String INTEGER = "integer";
    private static final String NUMBER = "number";
    private static final String ARRAY = "array";
    private static final String OBJECT = "object";
    private static final List<String> DISCRIMINATOR_CASINGS = List.of(
            "PascalCase", "UPPER_SNAKE_CASE", "lower_snake_case", "camelCase", "kebab-case", "UPPERCASE", "lowercase");

    public enum Direction {
        REQUEST,
        RESPONSE,
        SCHEMA
    }

    private record ValidationState(String path, int depth, boolean checkEnum,
                                   Map<String, Schema<?>> inheritedProperties) {
        ValidationState child(String childPath) {
            return new ValidationState(childPath, depth + 1, true, Map.of());
        }

        ValidationState withAllOfProperties(Map<String, Schema<?>> mergedProperties) {
            return new ValidationState(path, depth + 1, checkEnum, mergedProperties);
        }

        ValidationState nextBranch() {
            return new ValidationState(path, depth + 1, true, inheritedProperties);
        }
    }

    private record DiscriminatorHolder(Discriminator discriminator, Schema<?> ownerSchema) {
    }

    @SuppressWarnings("rawtypes")
    private final Map<String, Schema> componentSchemas;
    private final Function<String, Schema<?>> referenceResolver;
    private DiscriminatorValueInference discriminatorInference;
    private final boolean strict;

    @SuppressWarnings("rawtypes")
    public ExampleValueValidator(Map<String, Schema> componentSchemas) {
        this(componentSchemas, null, false);
    }

    @SuppressWarnings("rawtypes")
    private ExampleValueValidator(Map<String, Schema> componentSchemas,
                                  Function<String, Schema<?>> referenceResolver,
                                  boolean strict) {
        this.componentSchemas = componentSchemas == null ? Map.of() : componentSchemas;
        this.referenceResolver = referenceResolver;
        this.strict = strict;
    }

    @SuppressWarnings("rawtypes")
    public static ExampleValueValidator strict(Map<String, Schema> componentSchemas) {
        return new ExampleValueValidator(componentSchemas, null, true);
    }

    @SuppressWarnings("rawtypes")
    public static ExampleValueValidator strict(Map<String, Schema> componentSchemas,
                                               Function<String, Schema<?>> referenceResolver) {
        return new ExampleValueValidator(componentSchemas, referenceResolver, true);
    }

    private Schema<?> resolveSchema(Schema<?> rawSchema) {
        Schema<?> current = CatsModelUtils.resolveSchema(rawSchema, componentSchemas);
        if (current == null || current.get$ref() == null || referenceResolver == null) {
            return current;
        }
        Set<String> visited = new HashSet<>();
        while (current != null && current.get$ref() != null && visited.add(current.get$ref())) {
            Schema<?> next = referenceResolver.apply(current.get$ref());
            if (next == null) {
                break;
            }
            current = CatsModelUtils.resolveSchema(next, componentSchemas);
        }
        return current;
    }

    /**
     * Validates {@code value} against {@code rawSchema} for the given {@code direction}.
     *
     * @param value             JSON value to validate
     * @param rawSchema         target OpenAPI schema
     * @param direction         request, response, or direction-agnostic schema context
     * @param checkTopLevelEnum whether to check {@code enum} at depth 0 (schema-level top enum is checked elsewhere)
     * @return deduplicated list of human-readable violation messages (empty when valid)
     */
    public List<String> validate(JsonNode value, Schema<?> rawSchema, Direction direction, boolean checkTopLevelEnum) {
        ValidationSession session = new ValidationSession(direction);
        session.validateNode(value, rawSchema, new ValidationState("", 0, checkTopLevelEnum, Map.of()));
        return List.copyOf(new LinkedHashSet<>(session.problems));
    }

    /**
     * Checks whether a declared example is acceptable as a payload: it must validate against {@code schema} and must not be
     * a degenerate empty object for a schema that declares writable properties (unless {@code maxProperties: 0}).
     *
     * @param value     JSON value of the declared example
     * @param schema    target OpenAPI schema
     * @param direction request or response context
     * @return true when the example can be used as-is
     */
    public boolean acceptsExample(JsonNode value, Schema<?> schema, Direction direction) {
        return !isDegenerateEmptyObject(value, schema) && validate(value, schema, direction, true).isEmpty();
    }

    private boolean isDegenerateEmptyObject(JsonNode value, Schema<?> schema) {
        return value.isObject() && value.isEmpty()
                && !anyInAllOfChain(schema, candidate -> Integer.valueOf(0).equals(candidate.getMaxProperties()))
                && anyInComposedChain(schema, this::declaresWritableProperty);
    }

    private boolean anyInComposedChain(Schema<?> schema, Predicate<Schema<?>> predicate) {
        return anyInComposedChain(schema, predicate, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean anyInComposedChain(Schema<?> schema, Predicate<Schema<?>> predicate, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return false;
        }
        return predicate.test(schema)
                || (schema.get$ref() != null && anyInComposedChain(resolveSchemaByRef(schema.get$ref()), predicate, visited))
                || anyBranchMatches(schema.getAllOf(), predicate, visited)
                || anyBranchMatches(schema.getOneOf(), predicate, visited)
                || anyBranchMatches(schema.getAnyOf(), predicate, visited);
    }

    @SuppressWarnings("rawtypes")
    private boolean anyBranchMatches(List<Schema> branches, Predicate<Schema<?>> predicate, Set<Schema<?>> visited) {
        return branches != null && branches.stream().anyMatch(branch -> anyInComposedChain(branch, predicate, visited));
    }

    private boolean declaresWritableProperty(Schema<?> schema) {
        return schema.getProperties() != null && schema.getProperties().values().stream().anyMatch(this::isWritableProperty);
    }

    private boolean isWritableProperty(Schema<?> property) {
        Schema<?> target = property.get$ref() != null ? resolveSchemaByRef(property.get$ref()) : null;
        return !Boolean.TRUE.equals(property.getReadOnly()) && (target == null || !Boolean.TRUE.equals(target.getReadOnly()));
    }

    private boolean anyInAllOfChain(Schema<?> schema, Predicate<Schema<?>> predicate) {
        return anyInAllOfChain(schema, predicate, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean anyInAllOfChain(Schema<?> schema, Predicate<Schema<?>> predicate, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return false;
        }
        return predicate.test(schema)
                || (schema.get$ref() != null && anyInAllOfChain(resolveSchemaByRef(schema.get$ref()), predicate, visited))
                || (schema.getAllOf() != null && schema.getAllOf().stream().anyMatch(branch -> anyInAllOfChain(branch, predicate, visited)));
    }

    private final class ValidationSession {
        private final Direction direction;
        private final List<String> problems = new ArrayList<>();

        private ValidationSession(Direction direction) {
            this.direction = direction;
        }

        private DiscriminatorValueInference discriminatorInference() {
            if (discriminatorInference == null) {
                discriminatorInference = new DiscriminatorValueInference(componentSchemas);
            }
            return discriminatorInference;
        }

        private void validateNode(JsonNode value, Schema<?> rawSchema, ValidationState state) {
            validateNode(value, rawSchema, state, Set.of());
        }

        private void validateNode(JsonNode value, Schema<?> rawSchema, ValidationState state, Set<String> activeRefs) {
            if (value == null || rawSchema == null || state.depth() > MAX_DEPTH) {
                return;
            }
            if (rawSchema.get$ref() != null) {
                validateRefSchema(value, rawSchema, state, activeRefs);
                return;
            }
            validateWithoutRef(value, rawSchema, state);
        }

        private void validateRefSchema(JsonNode value, Schema<?> refSchema, ValidationState state, Set<String> activeRefs) {
            String ref = refSchema.get$ref();
            Schema<?> target = activeRefs.contains(ref) ? null : resolveSchemaByRef(ref);
            if (target == null) {
                return;
            }
            if (value.isNull() && Boolean.TRUE.equals(refSchema.getNullable())) {
                validateNullableRefWithNull(value, refSchema, target, state);
                return;
            }
            Set<String> nextRefs = new HashSet<>(activeRefs);
            nextRefs.add(ref);
            validateNode(value, target, state, nextRefs);
        }

        private void validateNullableRefWithNull(JsonNode value, Schema<?> refSchema, Schema<?> target, ValidationState state) {
            Schema<?> resolvedTarget = resolveSchema(target);
            if (strict && resolvedTarget != null
                    && (CatsModelUtils.hasOneOf(resolvedTarget) || CatsModelUtils.hasAnyOf(resolvedTarget))) {
                validateStrictNullChoice(value, resolvedTarget, state.nextBranch(), true);
            }
            if (hasDirectNullConstraints(refSchema)) {
                validateWithoutRef(value, refSchema, state);
            }
        }

        private void validateWithoutRef(JsonNode value, Schema<?> schema, ValidationState state) {
            if (Boolean.FALSE.equals(schema.getBooleanSchemaValue())) {
                problems.add("%sis disallowed by boolean false schema".formatted(at(state.path())));
                return;
            }
            if (Boolean.TRUE.equals(schema.getBooleanSchemaValue())) {
                return;
            }
            if (value.isNull()) {
                validateNullValue(value, schema, state);
                return;
            }
            boolean hasChoice = CatsModelUtils.hasOneOf(schema) || CatsModelUtils.hasAnyOf(schema);
            boolean hasAllOf = CatsModelUtils.isAllOf(schema) || CatsModelUtils.isAllOfWithProperties(schema);
            if (!hasChoice && !hasAllOf) {
                validateConcreteSchema(value, schema, state);
                return;
            }
            ValidationState effectiveState = hasAllOf ? validateAllOfBranches(value, schema, state) : state;
            if (hasChoice) {
                validateChoiceSchema(value, schema, effectiveState);
            }
            if (hasDirectConstraints(schema)) {
                validateConcreteSchema(value, schema, effectiveState);
            }
        }

        private void validateNullValue(JsonNode value, Schema<?> schema, ValidationState state) {
            if (!strict) {
                if (!isNullableSchema(schema, Collections.newSetFromMap(new IdentityHashMap<>()))) {
                    problems.add("%sis null but schema is not nullable".formatted(at(state.path())));
                }
                return;
            }
            validateStrictNullValue(value, schema, state);
        }

        private void validateStrictNullValue(JsonNode value, Schema<?> schema, ValidationState state) {
            boolean hasChoice = CatsModelUtils.hasOneOf(schema) || CatsModelUtils.hasAnyOf(schema);
            boolean hasAllOf = CatsModelUtils.isAllOf(schema) || CatsModelUtils.isAllOfWithProperties(schema);
            boolean outerNullable = Boolean.TRUE.equals(schema.getNullable());
            if (hasAllOf && !outerNullable) {
                validateAllOfBranches(value, schema, state);
            }
            if (hasChoice) {
                validateStrictNullChoice(value, schema, state, outerNullable);
            }
            boolean checkDirect = (!hasChoice && !hasAllOf) || hasDirectNullConstraints(schema);
            if (!checkDirect) {
                return;
            }
            if (!isDirectlyNullable(schema)) {
                problems.add("%sis null but schema is not nullable".formatted(at(state.path())));
                return;
            }
            checkConst(value, schema, state.path());
            if (state.checkEnum() || state.depth() > 0) {
                checkEnum(value, schema, state.path());
            }
        }

        private void validateStrictNullChoice(JsonNode value, Schema<?> schema, ValidationState state, boolean outerNullable) {
            if (!outerNullable) {
                validateChoiceSchema(value, schema, state);
                return;
            }
            ValidationSession probe = new ValidationSession(direction);
            probe.validateChoiceSchema(value, schema, state);
            probe.problems.stream()
                    .filter(msg -> msg.contains("must match exactly 1"))
                    .forEach(problems::add);
        }

        private void validateConcreteSchema(JsonNode value, Schema<?> schema, ValidationState state) {
            Set<String> types = declaredTypes(schema);
            JsonNode node = !strict && expectsContainer(schema, types) ? parseEmbeddedJson(value) : value;
            String actualType = jsonType(node);
            if (!strict && isCoercibleScalar(node, types)) {
                return;
            }
            if (!types.isEmpty() && !isTypeAccepted(actualType, types)) {
                problems.add("%sis %s but schema type is %s".formatted(at(state.path()), actualType, types));
                return;
            }
            dispatchByActualType(node, actualType, schema, state);
            checkConst(node, schema, state.path());
            if (state.checkEnum() || state.depth() > 0) {
                checkEnum(node, schema, state.path());
            }
        }

        private void dispatchByActualType(JsonNode node, String actualType, Schema<?> schema, ValidationState state) {
            switch (actualType) {
                case STRING -> checkString(node.asText(), schema, state.path());
                case INTEGER, NUMBER -> checkNumber(node.decimalValue(), schema, state.path());
                case ARRAY -> checkArray(node, schema, state);
                case OBJECT -> checkObject(node, schema, state);
                default -> {
                    // boolean values have no further type-specific constraints
                }
            }
        }

        @SuppressWarnings("rawtypes")
        private ValidationState validateAllOfBranches(JsonNode value, Schema<?> schema, ValidationState state) {
            Map<String, Schema<?>> mergedProperties = new LinkedHashMap<>(state.inheritedProperties());
            collectAllOfProperties(schema, mergedProperties, Collections.newSetFromMap(new IdentityHashMap<>()));
            ValidationState branchState = state.withAllOfProperties(mergedProperties);
            for (Schema<?> branch : schema.getAllOf()) {
                validateNode(value, branch, branchState.nextBranch());
            }
            return branchState;
        }

        @SuppressWarnings("rawtypes")
        private void validateChoiceSchema(JsonNode value, Schema<?> schema, ValidationState state) {
            if (CatsModelUtils.hasOneOf(schema)) {
                validateChoiceBranches(value, schema, schema.getOneOf(), "oneOf", state);
            }
            if (CatsModelUtils.hasAnyOf(schema)) {
                validateChoiceBranches(value, schema, schema.getAnyOf(), "anyOf", state);
            }
        }

        @SuppressWarnings("rawtypes")
        private void validateChoiceBranches(JsonNode value, Schema<?> schema, List<Schema> rawBranches,
                                            String keyword, ValidationState state) {
            List<Schema> branches = CatsModelUtils.filterPolymorphicBaseSchemas(rawBranches, ExampleValueValidator.this::resolveSchemaByRef);
            if (branches.isEmpty()) {
                return;
            }
            JsonNode node = strict ? value : parseEmbeddedJson(value);
            if (node.isObject() && tryValidateViaDiscriminator(node, schema, branches, state)) {
                return;
            }
            validateBranchesWithoutDiscriminator(node, branches, keyword, state);
        }

        @SuppressWarnings("rawtypes")
        private boolean tryValidateViaDiscriminator(JsonNode node, Schema<?> unionSchema,
                                                    List<Schema> branches, ValidationState state) {
            Optional<DiscriminatorHolder> holderOpt = findDiscriminatorHolder(unionSchema, branches);
            if (holderOpt.isEmpty()) {
                return false;
            }
            DiscriminatorHolder holder = holderOpt.get();
            String propName = holder.discriminator().getPropertyName();
            JsonNode discNode = node.get(propName);
            if (discNode == null || !discNode.isTextual() || discNode.asText().isBlank()) {
                problems.add("%smissing or non-string discriminator property '%s'".formatted(at(state.path()), propName));
                return true;
            }
            String discValue = discNode.asText();
            Optional<Schema> matchedBranch = selectBranchByDiscriminator(discValue, holder, branches);
            if (matchedBranch.isPresent()) {
                validateNode(node, matchedBranch.get(), state.nextBranch());
                return true;
            }
            if (hasExplicitDiscriminatorMapping(holder.discriminator()) || allNonNullBranchesAreNamedRefs(branches)) {
                problems.add("%sdiscriminator '%s' value '%s' does not match any variant"
                        .formatted(at(state.path()), propName, discValue));
                return true;
            }
            return false;
        }

        @SuppressWarnings("rawtypes")
        private void validateBranchesWithoutDiscriminator(JsonNode node, List<Schema> branches,
                                                          String keyword, ValidationState state) {
            List<List<String>> branchFailures = new ArrayList<>();
            int matchedCount = 0;
            for (Schema<?> branch : branches) {
                ValidationSession probe = new ValidationSession(direction);
                probe.validateNode(node, branch, state.nextBranch());
                if (probe.problems.isEmpty()) {
                    matchedCount++;
                    if (!strict || !"oneOf".equals(keyword)) {
                        return;
                    }
                    continue;
                }
                branchFailures.add(List.copyOf(new LinkedHashSet<>(probe.problems)));
            }
            if (matchedCount == 1) {
                return;
            }
            if (matchedCount > 1) {
                problems.add("%smatches %d %s variants (must match exactly 1)".formatted(at(state.path()), matchedCount, keyword));
                return;
            }
            List<String> closest = branchFailures.stream()
                    .min(Comparator.comparingInt(List::size))
                    .orElse(List.of());
            String detail = closest.isEmpty() ? "" : " (closest: %s)".formatted(String.join("; ", closest));
            problems.add("%sdoes not match any %s variant%s".formatted(at(state.path()), keyword, detail));
        }

        private void checkObject(JsonNode node, Schema<?> schema, ValidationState state) {
            Map<String, Schema<?>> declaredProperties = collectDeclaredProperties(schema, state.inheritedProperties());
            checkRequiredProperties(node, schema, declaredProperties, state.path());
            checkPropertyCountBounds(node, schema, state.path());
            checkDeclaredPropertyValues(node, schema, state);
            checkPatternPropertyValues(node, schema, state);
            Set<String> allowedNames = strict ? ownDeclaredPropertyNames(schema) : declaredProperties.keySet();
            checkAdditionalProperties(node, schema, allowedNames, state);
        }

        private void checkPatternPropertyValues(JsonNode node, Schema<?> schema, ValidationState state) {
            if (schema.getPatternProperties() == null || schema.getPatternProperties().isEmpty()) {
                return;
            }
            node.properties().forEach(entry -> {
                String key = entry.getKey();
                String propertyPath = state.path().isEmpty() ? key : state.path() + "." + key;
                schema.getPatternProperties().forEach((pattern, patternSchema) -> {
                    if (matchesPattern(pattern, key)) {
                        validateNode(entry.getValue(), patternSchema, state.child(propertyPath));
                    }
                });
            });
        }

        private static Set<String> ownDeclaredPropertyNames(Schema<?> schema) {
            return schema.getProperties() == null ? Set.of() : schema.getProperties().keySet();
        }

        private void checkRequiredProperties(JsonNode node, Schema<?> schema,
                                             Map<String, Schema<?>> declaredProperties, String path) {
            if (CatsUtil.isEmpty(schema.getRequired())) {
                return;
            }
            for (String requiredProp : schema.getRequired()) {
                if (node.has(requiredProp)) {
                    continue;
                }
                Schema<?> rawPropSchema = declaredProperties.get(requiredProp);
                Schema<?> propSchema = resolveSchema(rawPropSchema);
                if (!shouldIgnoreRequiredProperty(rawPropSchema, direction) && !shouldIgnoreRequiredProperty(propSchema, direction)) {
                    problems.add("%smissing required property '%s'".formatted(at(path), requiredProp));
                }
            }
        }

        private void checkPropertyCountBounds(JsonNode node, Schema<?> schema, String path) {
            if (schema.getMinProperties() != null && node.size() < schema.getMinProperties()) {
                problems.add("%shas %d properties, less than minProperties %d"
                        .formatted(at(path), node.size(), schema.getMinProperties()));
            }
            if (schema.getMaxProperties() != null && node.size() > schema.getMaxProperties()) {
                problems.add("%shas %d properties, more than maxProperties %d"
                        .formatted(at(path), node.size(), schema.getMaxProperties()));
            }
        }

        private void checkDeclaredPropertyValues(JsonNode node, Schema<?> schema, ValidationState state) {
            if (schema.getProperties() == null) {
                return;
            }
            schema.getProperties().forEach((propertyName, propertySchema) -> {
                if (node.has(propertyName)) {
                    String propertyPath = state.path().isEmpty() ? propertyName : state.path() + "." + propertyName;
                    validateNode(node.get(propertyName), propertySchema, state.child(propertyPath));
                }
            });
        }

        private void checkAdditionalProperties(JsonNode node, Schema<?> schema,
                                               Set<String> declaredNames, ValidationState state) {
            Object additional = schema.getAdditionalProperties();
            if (additional == null || isAdditionalPropertiesTrue(additional)) {
                return;
            }
            boolean forbidden = isAdditionalPropertiesFalse(additional);
            node.properties().forEach(entry -> {
                String key = entry.getKey();
                if (declaredNames.contains(key) || matchesPatternProperties(key, schema)) {
                    return;
                }
                if (forbidden) {
                    problems.add("%sproperty '%s' is not allowed (additionalProperties is false)"
                            .formatted(at(state.path()), key));
                } else if (additional instanceof Schema<?> additionalSchema) {
                    String propertyPath = state.path().isEmpty() ? key : state.path() + "." + key;
                    validateNode(entry.getValue(), additionalSchema, state.child(propertyPath));
                }
            });
        }

        private static boolean matchesPatternProperties(String key, Schema<?> schema) {
            return schema.getPatternProperties() != null && schema.getPatternProperties().keySet().stream()
                    .anyMatch(pattern -> matchesPattern(pattern, key));
        }

        private void checkArray(JsonNode node, Schema<?> schema, ValidationState state) {
            if (schema.getMinItems() != null && node.size() < schema.getMinItems()) {
                problems.add("%shas %d items, less than minItems %d".formatted(at(state.path()), node.size(), schema.getMinItems()));
            }
            if (schema.getMaxItems() != null && node.size() > schema.getMaxItems()) {
                problems.add("%shas %d items, more than maxItems %d".formatted(at(state.path()), node.size(), schema.getMaxItems()));
            }
            if (Boolean.TRUE.equals(schema.getUniqueItems())) {
                checkArrayUniqueness(node, state.path());
            }
            if (schema.getItems() != null) {
                for (int i = 0; i < node.size(); i++) {
                    validateNode(node.get(i), schema.getItems(), state.child("%s[%d]".formatted(state.path(), i)));
                }
            }
        }

        private void checkArrayUniqueness(JsonNode node, String path) {
            Set<JsonNode> seen = new HashSet<>();
            for (JsonNode item : node) {
                if (!seen.add(item)) {
                    problems.add("%scontains duplicate items but uniqueItems is true".formatted(at(path)));
                    return;
                }
            }
        }

        private void checkString(String value, Schema<?> schema, String path) {
            int length = value.codePointCount(0, value.length());
            if (schema.getMinLength() != null && length < schema.getMinLength()) {
                problems.add("%slength %d is less than minLength %d".formatted(at(path), length, schema.getMinLength()));
            }
            if (schema.getMaxLength() != null && length > schema.getMaxLength()) {
                problems.add("%slength %d is greater than maxLength %d".formatted(at(path), length, schema.getMaxLength()));
            }
            if (StringUtils.isNotBlank(schema.getPattern()) && !matchesPattern(schema.getPattern(), value)) {
                problems.add("%sdoes not match pattern '%s'".formatted(at(path), schema.getPattern()));
            }
            if (!CatsModelUtils.isValueMatchingSchemaFormat(schema, value)) {
                problems.add("%sis not a valid '%s'".formatted(at(path), schema.getFormat()));
            }
        }

        private void checkNumber(BigDecimal value, Schema<?> schema, String path) {
            checkMinimum(value, schema, path);
            checkMaximum(value, schema, path);
            if (schema.getMultipleOf() != null && schema.getMultipleOf().signum() > 0
                    && value.remainder(schema.getMultipleOf()).signum() != 0) {
                problems.add("%s%s is not a multiple of %s".formatted(at(path), value, schema.getMultipleOf()));
            }
        }

        private void checkMinimum(BigDecimal value, Schema<?> schema, String path) {
            BigDecimal minimum = schema.getMinimum();
            if (minimum != null) {
                boolean exclusive = Boolean.TRUE.equals(schema.getExclusiveMinimum());
                if (value.compareTo(minimum) < 0 || (exclusive && value.compareTo(minimum) == 0)) {
                    problems.add("%s%s is less than %sminimum %s".formatted(at(path), value, exclusive ? "exclusive " : "", minimum));
                }
            }
            if (schema.getExclusiveMinimumValue() != null && value.compareTo(schema.getExclusiveMinimumValue()) <= 0) {
                problems.add("%s%s is not greater than exclusiveMinimum %s".formatted(at(path), value, schema.getExclusiveMinimumValue()));
            }
        }

        private void checkMaximum(BigDecimal value, Schema<?> schema, String path) {
            BigDecimal maximum = schema.getMaximum();
            if (maximum != null) {
                boolean exclusive = Boolean.TRUE.equals(schema.getExclusiveMaximum());
                if (value.compareTo(maximum) > 0 || (exclusive && value.compareTo(maximum) == 0)) {
                    problems.add("%s%s is greater than %smaximum %s".formatted(at(path), value, exclusive ? "exclusive " : "", maximum));
                }
            }
            if (schema.getExclusiveMaximumValue() != null && value.compareTo(schema.getExclusiveMaximumValue()) >= 0) {
                problems.add("%s%s is not less than exclusiveMaximum %s".formatted(at(path), value, schema.getExclusiveMaximumValue()));
            }
        }

        private void checkConst(JsonNode node, Schema<?> schema, String path) {
            if (schema.getConst() == null) {
                return;
            }
            if (!isSameValue(node, schema.getConst())) {
                String expectedLabel = schema.getConst() instanceof JsonNode c && c.isNull()
                        ? "null" : String.valueOf(schema.getConst());
                problems.add("%s%s does not match const '%s'".formatted(at(path), node, expectedLabel));
            }
        }

        private void checkEnum(JsonNode node, Schema<?> schema, String path) {
            if (CatsUtil.isEmpty(schema.getEnum())) {
                return;
            }
            boolean allowed = schema.getEnum().stream().anyMatch(enumValue -> isSameValue(node, enumValue));
            if (!allowed) {
                problems.add("%s%s is not one of %s".formatted(at(path), node, schema.getEnum().stream()
                        .map(String::valueOf).toList()));
            }
        }

        @SuppressWarnings("rawtypes")
        private Optional<DiscriminatorHolder> findDiscriminatorHolder(Schema<?> unionSchema, List<Schema> branches) {
            if (unionSchema.getDiscriminator() != null && StringUtils.isNotBlank(unionSchema.getDiscriminator().getPropertyName())) {
                return Optional.of(new DiscriminatorHolder(unionSchema.getDiscriminator(), unionSchema));
            }
            Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Schema<?> branch : branches) {
                Optional<DiscriminatorHolder> found = findDiscriminatorInAllOf(branch, visited);
                if (found.isPresent()) {
                    return found;
                }
            }
            return Optional.empty();
        }

        private Optional<DiscriminatorHolder> findDiscriminatorInAllOf(Schema<?> schema, Set<Schema<?>> visited) {
            Schema<?> resolved = resolveSchema(schema);
            if (resolved == null || !visited.add(resolved)) {
                return Optional.empty();
            }
            if (resolved.getDiscriminator() != null && StringUtils.isNotBlank(resolved.getDiscriminator().getPropertyName())) {
                return Optional.of(new DiscriminatorHolder(resolved.getDiscriminator(), resolved));
            }
            if (resolved.getAllOf() == null) {
                return Optional.empty();
            }
            for (Object item : resolved.getAllOf()) {
                if (item instanceof Schema<?> sub) {
                    Optional<DiscriminatorHolder> found = findDiscriminatorInAllOf(sub, visited);
                    if (found.isPresent()) {
                        return found;
                    }
                }
            }
            return Optional.empty();
        }

        @SuppressWarnings("rawtypes")
        private Optional<Schema> selectBranchByDiscriminator(String discValue, DiscriminatorHolder holder, List<Schema> branches) {
            Discriminator discriminator = holder.discriminator();
            if (hasExplicitDiscriminatorMapping(discriminator)) {
                String mappedRef = discriminator.getMapping().get(discValue);
                if (mappedRef != null) {
                    String targetName = CatsModelUtils.getSimpleRef(mappedRef);
                    return findBranchByName(branches, targetName)
                            .or(() -> Optional.ofNullable(resolveSchemaByRef(mappedRef)));
                }
                return Optional.empty();
            }
            List<String> siblingNames = branches.stream()
                    .map(Schema::get$ref)
                    .filter(StringUtils::isNotBlank)
                    .map(CatsModelUtils::getSimpleRef)
                    .toList();
            DiscriminatorContext inferCtx = new DiscriminatorContext(
                    holder.ownerSchema(), null, discriminator.getPropertyName(), siblingNames);
            List<Schema> matches = branches.stream()
                    .filter(branch -> branchMatchesDiscriminatorValue(branch, discValue, discriminator.getPropertyName(), inferCtx))
                    .toList();
            return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
        }

        private boolean branchMatchesDiscriminatorValue(Schema<?> branch, String discValue,
                                                        String propName, DiscriminatorContext inferCtx) {
            Schema<?> resolved = resolveSchema(branch);
            if (resolved != null && propertyAllowsLiteral(resolved, propName, discValue)) {
                return true;
            }
            if (StringUtils.isBlank(branch.get$ref())) {
                return false;
            }
            String simpleName = CatsModelUtils.getSimpleRef(branch.get$ref());
            Optional<String> inferred = discriminatorInference().inferValue(simpleName, inferCtx);
            if (inferred.isPresent() && inferred.get().equals(discValue)) {
                return true;
            }
            return DISCRIMINATOR_CASINGS.stream()
                    .map(casing -> WordUtils.convertToDetectedCasing(simpleName, casing))
                    .anyMatch(discValue::equals);
        }

        private boolean propertyAllowsLiteral(Schema<?> schema, String propName, String literal) {
            Map<String, Schema<?>> props = new LinkedHashMap<>();
            collectAllOfProperties(schema, props, Collections.newSetFromMap(new IdentityHashMap<>()));
            Schema<?> resolved = resolveSchema(props.get(propName));
            if (resolved == null) {
                return false;
            }
            if (resolved.getConst() != null) {
                return literal.equals(String.valueOf(resolved.getConst()));
            }
            return !CatsUtil.isEmpty(resolved.getEnum())
                    && resolved.getEnum().stream().anyMatch(item -> item != null && literal.equals(String.valueOf(item)));
        }

        @SuppressWarnings("rawtypes")
        private Optional<Schema> findBranchByName(List<Schema> branches, String targetSimpleName) {
            return branches.stream()
                    .filter(branch -> branch.get$ref() != null
                            && CatsModelUtils.getSimpleRef(branch.get$ref()).equalsIgnoreCase(targetSimpleName))
                    .findFirst();
        }

        @SuppressWarnings("rawtypes")
        private void collectAllOfProperties(Schema<?> schema, Map<String, Schema<?>> target, Set<Schema<?>> visited) {
            Schema<?> resolved = resolveSchema(schema);
            if (resolved == null || !visited.add(resolved)) {
                return;
            }
            if (resolved.getProperties() != null) {
                resolved.getProperties().forEach((name, prop) -> {
                    if (prop != null) {
                        target.putIfAbsent(name, prop);
                    }
                });
            }
            if (resolved.getAllOf() != null) {
                for (Object branch : resolved.getAllOf()) {
                    if (branch instanceof Schema<?> branchSchema) {
                        collectAllOfProperties(branchSchema, target, visited);
                    }
                }
            }
        }

        private boolean isNullOnlySchema(Schema<?> rawSchema) {
            Schema<?> resolved = resolveSchema(rawSchema);
            if (resolved == null) {
                return false;
            }
            if ("null".equals(resolved.getType())) {
                return true;
            }
            return !CatsUtil.isEmpty(resolved.getTypes())
                    && resolved.getTypes().size() == 1
                    && resolved.getTypes().contains("null");
        }

        @SuppressWarnings("rawtypes")
        private boolean allNonNullBranchesAreNamedRefs(List<Schema> branches) {
            List<Schema> nonNull = branches.stream().filter(branch -> !isNullOnlySchema(branch)).toList();
            return !nonNull.isEmpty() && nonNull.stream().allMatch(branch -> StringUtils.isNotBlank(branch.get$ref()));
        }
    }

    @SuppressWarnings("rawtypes")
    private Schema resolveSchemaByRef(String ref) {
        if (ref == null) {
            return null;
        }
        Schema direct = componentSchemas.get(ref);
        if (direct != null) {
            return direct;
        }
        Schema simple = componentSchemas.get(CatsModelUtils.getSimpleRef(ref));
        return simple != null || referenceResolver == null ? simple : referenceResolver.apply(ref);
    }

    @SuppressWarnings("rawtypes")
    private static Map<String, Schema<?>> collectDeclaredProperties(Schema<?> schema, Map<String, Schema<?>> inherited) {
        Map<String, Schema<?>> combined = new LinkedHashMap<>(inherited);
        if (schema.getProperties() != null) {
            schema.getProperties().forEach((name, prop) -> {
                if (prop != null) {
                    combined.put(name, prop);
                }
            });
        }
        return combined;
    }

    private boolean isNullableSchema(Schema<?> schema, Set<Schema<?>> visited) {
        Schema<?> resolved = resolveSchema(schema);
        if (resolved == null || !visited.add(resolved)) {
            return true;
        }
        if (Boolean.TRUE.equals(resolved.getNullable()) || "null".equals(resolved.getType())) {
            return true;
        }
        if (!CatsUtil.isEmpty(resolved.getTypes()) && resolved.getTypes().contains("null")) {
            return true;
        }
        if (resolved.getEnum() != null && resolved.getEnum().stream().anyMatch(Objects::isNull)) {
            return true;
        }
        if (CatsModelUtils.hasOneOf(resolved) || CatsModelUtils.hasAnyOf(resolved)) {
            return CatsModelUtils.getInterfaces(resolved).stream()
                    .anyMatch(branch -> isNullableSchema(branch, visited));
        }
        if (CatsModelUtils.isAllOf(resolved)) {
            return resolved.getAllOf().stream().allMatch(branch -> isNullableSchema(branch, visited));
        }
        return declaredTypes(resolved).isEmpty();
    }

    private static boolean shouldIgnoreRequiredProperty(Schema<?> propSchema, Direction direction) {
        if (propSchema == null) {
            return false;
        }
        return switch (direction) {
            case REQUEST -> Boolean.TRUE.equals(propSchema.getReadOnly());
            case RESPONSE -> Boolean.TRUE.equals(propSchema.getWriteOnly());
            case SCHEMA -> Boolean.TRUE.equals(propSchema.getReadOnly()) || Boolean.TRUE.equals(propSchema.getWriteOnly());
        };
    }

    private static boolean isAdditionalPropertiesFalse(Object additional) {
        return Boolean.FALSE.equals(additional)
                || (additional instanceof Schema<?> schema && Boolean.FALSE.equals(schema.getBooleanSchemaValue()));
    }

    private static boolean isAdditionalPropertiesTrue(Object additional) {
        return Boolean.TRUE.equals(additional)
                || (additional instanceof Schema<?> schema && Boolean.TRUE.equals(schema.getBooleanSchemaValue()));
    }

    private static boolean hasDirectNullConstraints(Schema<?> schema) {
        return !declaredTypes(schema).isEmpty()
                || schema.getConst() != null
                || !CatsUtil.isEmpty(schema.getEnum());
    }

    private static boolean isDirectlyNullable(Schema<?> schema) {
        if (Boolean.TRUE.equals(schema.getNullable()) || "null".equals(schema.getType())) {
            return true;
        }
        if (!CatsUtil.isEmpty(schema.getTypes()) && schema.getTypes().contains("null")) {
            return true;
        }
        return declaredTypes(schema).isEmpty();
    }

    private static boolean isSameValue(JsonNode node, Object expected) {
        if (expected == null || (expected instanceof JsonNode expectedNode && expectedNode.isNull())) {
            return node.isNull();
        }
        if (expected instanceof JsonNode expectedNode) {
            return isSameJsonNode(node, expectedNode);
        }
        if (expected instanceof Number number) {
            return node.isNumber() && node.decimalValue().compareTo(new BigDecimal(number.toString())) == 0;
        }
        if (expected instanceof Boolean bool) {
            return node.isBoolean() && node.asBoolean() == bool;
        }
        return node.isTextual() && node.asText().equals(String.valueOf(expected));
    }

    private static boolean isSameJsonNode(JsonNode actual, JsonNode expected) {
        if (actual.isNumber() && expected.isNumber()) {
            return actual.decimalValue().compareTo(expected.decimalValue()) == 0;
        }
        return actual.equals(expected);
    }

    private static boolean matchesPattern(String pattern, String value) {
        try {
            return Pattern.compile(pattern).matcher(value).find();
        } catch (PatternSyntaxException _) {
            return true;
        }
    }

    private static boolean hasDirectConstraints(Schema<?> schema) {
        return !declaredTypes(schema).isEmpty()
                || schema.getProperties() != null
                || !CatsUtil.isEmpty(schema.getRequired())
                || schema.getAdditionalProperties() != null
                || schema.getMinProperties() != null
                || schema.getMaxProperties() != null
                || schema.getConst() != null
                || !CatsUtil.isEmpty(schema.getEnum())
                || hasDirectScalarOrArrayConstraints(schema);
    }

    private static boolean hasDirectScalarOrArrayConstraints(Schema<?> schema) {
        return schema.getMinLength() != null
                || schema.getMaxLength() != null
                || StringUtils.isNotBlank(schema.getPattern())
                || StringUtils.isNotBlank(schema.getFormat())
                || schema.getMinimum() != null
                || schema.getMaximum() != null
                || schema.getExclusiveMinimumValue() != null
                || schema.getExclusiveMaximumValue() != null
                || schema.getMultipleOf() != null
                || schema.getItems() != null
                || schema.getMinItems() != null
                || schema.getMaxItems() != null
                || Boolean.TRUE.equals(schema.getUniqueItems());
    }

    private static boolean expectsContainer(Schema<?> schema, Set<String> types) {
        return types.contains(OBJECT) || types.contains(ARRAY)
                || schema.getProperties() != null
                || !CatsUtil.isEmpty(schema.getRequired())
                || schema.getItems() != null;
    }

    private static JsonNode parseEmbeddedJson(JsonNode value) {
        if (!value.isTextual()) {
            return value;
        }
        try {
            JsonNode parsed = Json.mapper().readTree(value.asText());
            return parsed != null && parsed.isContainerNode() ? parsed : value;
        } catch (JsonProcessingException _) {
            return value;
        }
    }

    private static Set<String> declaredTypes(Schema<?> schema) {
        return CatsUtil.isEmpty(schema.getTypes())
                ? (schema.getType() != null ? Set.of(schema.getType()) : Set.of())
                : Set.copyOf(schema.getTypes());
    }

    private static boolean isCoercibleScalar(JsonNode node, Set<String> types) {
        return types.contains(STRING) && (node.isNumber() || node.isBoolean());
    }

    private static String jsonType(JsonNode node) {
        if (node.isTextual() || node.isBinary()) {
            return STRING;
        }
        if (node.isNumber()) {
            return node.isIntegralNumber() || node.decimalValue().stripTrailingZeros().scale() <= 0 ? INTEGER : NUMBER;
        }
        if (node.isBoolean()) {
            return "boolean";
        }
        return node.isArray() ? ARRAY : OBJECT;
    }

    private static boolean isTypeAccepted(String actualType, Set<String> types) {
        return types.contains(actualType) || (INTEGER.equals(actualType) && types.contains(NUMBER));
    }

    private static boolean hasExplicitDiscriminatorMapping(Discriminator discriminator) {
        return discriminator != null && !CatsUtil.isEmpty(discriminator.getMapping());
    }

    private static String at(String path) {
        return path.isEmpty() ? "value " : "'%s' ".formatted(path);
    }
}
