package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.media.Schema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.PatternSyntaxException;

/**
 * Removes optional generated keys that a schema, or any of its {@code allOf} branches, disallows through
 * {@code additionalProperties}. Each branch only declares its own {@code properties}/{@code patternProperties},
 * so {@code additionalProperties: false} on one branch rejects keys contributed by the others.
 */
final class AdditionalPropertiesPruner {
    private final Function<String, Schema<?>> refResolver;
    private final ExampleValueValidator validator;
    private final ExampleValueValidator.Direction direction;

    AdditionalPropertiesPruner(Function<String, Schema<?>> refResolver, ExampleValueValidator validator,
                               ExampleValueValidator.Direction direction) {
        this.refResolver = refResolver;
        this.validator = validator;
        this.direction = direction;
    }

    private record Rule(Set<String> declaredKeys, Set<String> patterns, Schema<?> valueSchema) {
        boolean declares(String key) {
            return declaredKeys.contains(key) || patterns.stream().anyMatch(pattern -> matchesPattern(pattern, key));
        }

        private static boolean matchesPattern(String pattern, String key) {
            try {
                return CatsModelUtils.compilePattern(pattern).matcher(key).find();
            } catch (PatternSyntaxException _) {
                return true;
            }
        }
    }

    /**
     * Prunes disallowed optional keys from an object example.
     *
     * @param schema       the object schema the example was generated for
     * @param example      the generated example
     * @param requiredKeys local names of required keys which are never removed
     * @return a pruned copy, or the same instance when nothing is disallowed
     */
    <K, V> Map<K, V> prune(Schema<?> schema, Map<K, V> example, Set<String> requiredKeys) {
        List<Rule> rules = new ArrayList<>();
        collectRules(schema, rules, Collections.newSetFromMap(new IdentityHashMap<>()));
        List<K> disallowed = example.entrySet().stream()
                .filter(entry -> entry.getKey() instanceof String key && !requiredKeys.contains(key)
                        && rules.stream().anyMatch(rule -> isDisallowed(rule, key, entry.getValue())))
                .map(Map.Entry::getKey)
                .toList();
        if (disallowed.isEmpty()) {
            return example;
        }
        Map<K, V> pruned = new LinkedHashMap<>(example);
        disallowed.forEach(pruned::remove);
        return pruned;
    }

    private void collectRules(Schema<?> schema, List<Rule> rules, Set<Schema<?>> visited) {
        Schema<?> resolved = schema != null && schema.get$ref() != null ? refResolver.apply(schema.get$ref()) : schema;
        if (resolved == null || !visited.add(resolved)) {
            return;
        }
        toRule(resolved).ifPresent(rules::add);
        if (!CatsUtil.isEmpty(resolved.getAllOf())) {
            resolved.getAllOf().forEach(branch -> collectRules(branch, rules, visited));
        }
    }

    private static Optional<Rule> toRule(Schema<?> schema) {
        Object additional = schema.getAdditionalProperties();
        boolean closed = Boolean.FALSE.equals(additional) || (additional instanceof Schema<?> s && Boolean.FALSE.equals(s.getBooleanSchemaValue()));
        Schema<?> valueSchema = !closed && additional instanceof Schema<?> s && s.getBooleanSchemaValue() == null ? s : null;
        if (!closed && valueSchema == null) {
            return Optional.empty();
        }
        return Optional.of(new Rule(keys(schema.getProperties()), keys(schema.getPatternProperties()), valueSchema));
    }

    private boolean isDisallowed(Rule rule, String key, Object value) {
        if (rule.declares(key)) {
            return false;
        }
        if (rule.valueSchema() == null) {
            return true;
        }
        try {
            JsonNode node = value == null ? NullNode.getInstance() : Json.mapper().valueToTree(value);
            return !validator.validate(node, rule.valueSchema(), direction, true).isEmpty();
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static Set<String> keys(Map<String, ?> map) {
        return map == null ? Set.of() : map.keySet();
    }
}
