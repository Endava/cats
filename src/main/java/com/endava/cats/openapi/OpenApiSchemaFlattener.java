package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import io.swagger.v3.oas.models.media.Schema;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Cycle-safe {@code allOf} and {@code $ref} schema flattener shared across portfolio linters
 * and the declarative custom lint rule projector.
 */
public final class OpenApiSchemaFlattener {

    private OpenApiSchemaFlattener() {
    }

    public record FlattenedObjectSchema(
            Map<String, Schema<?>> properties,
            Set<String> required,
            String additionalPropertiesPosture) {

        public boolean isClosed() {
            return "false".equals(additionalPropertiesPosture);
        }

        public boolean isTypedMap() {
            return "schema".equals(additionalPropertiesPosture);
        }
    }

    @SuppressWarnings("rawtypes")
    public static FlattenedObjectSchema flatten(Schema<?> root, Map<String, Schema> components) {
        Accumulator acc = new Accumulator();
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(root, components, visited, acc);
        return new FlattenedObjectSchema(
                Collections.unmodifiableMap(acc.properties),
                Collections.unmodifiableSet(acc.required),
                acc.additionalPropertiesPosture);
    }

    @SuppressWarnings("rawtypes")
    private static void collect(Schema<?> rawSchema, Map<String, Schema> components,
                                Set<Schema<?>> visited, Accumulator acc) {
        Schema<?> schema = CatsModelUtils.resolveSchema(rawSchema, components);
        if (schema == null || !visited.add(schema)) {
            return;
        }
        String localPosture = describeAdditionalProperties(schema.getAdditionalProperties());
        if ("false".equals(localPosture)
                || ("schema".equals(localPosture) && "true".equals(acc.additionalPropertiesPosture))) {
            acc.additionalPropertiesPosture = localPosture;
        }
        if (CatsUtil.isNotEmpty(schema.getAllOf())) {
            for (Schema<?> branch : schema.getAllOf()) {
                collect(branch, components, visited, acc);
            }
        }
        if (CatsUtil.isNotEmpty(schema.getRequired())) {
            acc.required.addAll(schema.getRequired());
        }
        if (schema.getProperties() != null) {
            schema.getProperties().forEach((nameObj, propSchema) -> {
                if (propSchema != null) {
                    acc.properties.put(String.valueOf(nameObj), (Schema<?>) propSchema);
                }
            });
        }
    }

    private static String describeAdditionalProperties(Object additional) {
        if (additional instanceof Schema<?>) {
            return "schema";
        }
        return Boolean.FALSE.equals(additional) ? "false" : "true";
    }

    private static final class Accumulator {
        private final Map<String, Schema<?>> properties = new TreeMap<>();
        private final Set<String> required = new TreeSet<>();
        private String additionalPropertiesPosture = "true";
    }
}
