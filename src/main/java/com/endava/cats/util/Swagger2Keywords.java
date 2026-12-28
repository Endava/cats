package com.endava.cats.util;

import com.endava.cats.openapi.DeclaredSchemas;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.StreamSupport;

/**
 * Keeps the keywords of Swagger 2.0 schemas which are lost when the contract is converted to OpenAPI 3.0. They are copied to an
 * extension, which is converted for all schemas, including the ones from other files.
 */
final class Swagger2Keywords {
    private static final String EXTENSION = "x-cats-swagger2-keywords";
    private static final String MISSING_TYPE = "missingType";
    private static final List<String> LIMITS = List.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf",
            "minLength", "maxLength", "pattern", "minItems", "maxItems", "uniqueItems", "minProperties", "maxProperties");
    private static final List<String> STRUCTURE = List.of("type", "$ref", "properties", "additionalProperties", "items");

    private Swagger2Keywords() {
    }

    static void keep(ObjectNode schema) {
        ObjectNode kept = schema.objectNode();
        LIMITS.stream().filter(schema::has).forEach(keyword -> kept.set(keyword, schema.get(keyword).deepCopy()));
        if ("integer".equals(schema.path("type").asText()) && schema.path("enum").isArray()) {
            kept.set("enum", schema.get("enum").deepCopy());
        }
        if (schema.path("required").isArray() && !schema.has("properties")) {
            kept.set("required", schema.get("required").deepCopy());
        }
        if ((schema.has("allOf") || !kept.isEmpty()) && STRUCTURE.stream().noneMatch(schema::has)) {
            kept.put(MISSING_TYPE, true);
        }
        if (!kept.isEmpty() && !schema.has("$ref")) {
            schema.set(EXTENSION, kept);
        }
    }

    static void restore(OpenAPI openAPI) {
        DeclaredSchemas.forEach(openAPI, Swagger2Keywords::restore);
    }

    private static void restore(Schema<?> schema) {
        if (schema.getExtensions() == null || !schema.getExtensions().containsKey(EXTENSION)) {
            return;
        }
        JsonNode kept = JsonUtils.getSimpleObjectMapper().valueToTree(schema.getExtensions().remove(EXTENSION));
        if (schema.getExtensions().isEmpty()) {
            schema.setExtensions(null);
        }
        restoreLimits(schema, kept);
        restoreIntegerEnum(schema, kept.path("enum"));
        if (CatsUtil.isEmpty(schema.getRequired())) {
            kept.path("required").valueStream().filter(JsonNode::isTextual).map(JsonNode::textValue).forEach(schema::addRequiredItem);
        }
        if (kept.path(MISSING_TYPE).asBoolean() && "object".equals(schema.getType())) {
            schema.setType(null);
        }
    }

    private static void restoreLimits(Schema<?> schema, JsonNode kept) {
        restore(schema.getMinimum(), kept.path("minimum"), Swagger2Keywords::number, schema::setMinimum);
        restore(schema.getMaximum(), kept.path("maximum"), Swagger2Keywords::number, schema::setMaximum);
        restore(schema.getMultipleOf(), kept.path("multipleOf"), Swagger2Keywords::number, schema::setMultipleOf);
        restore(schema.getExclusiveMinimum(), kept.path("exclusiveMinimum"), Swagger2Keywords::bool, schema::setExclusiveMinimum);
        restore(schema.getExclusiveMaximum(), kept.path("exclusiveMaximum"), Swagger2Keywords::bool, schema::setExclusiveMaximum);
        restore(schema.getUniqueItems(), kept.path("uniqueItems"), Swagger2Keywords::bool, schema::setUniqueItems);
        restore(schema.getPattern(), kept.path("pattern"), node -> Optional.ofNullable(node.textValue()), schema::setPattern);
        restore(schema.getMinLength(), kept.path("minLength"), Swagger2Keywords::integer, schema::setMinLength);
        restore(schema.getMaxLength(), kept.path("maxLength"), Swagger2Keywords::integer, schema::setMaxLength);
        restore(schema.getMinItems(), kept.path("minItems"), Swagger2Keywords::integer, schema::setMinItems);
        restore(schema.getMaxItems(), kept.path("maxItems"), Swagger2Keywords::integer, schema::setMaxItems);
        restore(schema.getMinProperties(), kept.path("minProperties"), Swagger2Keywords::integer, schema::setMinProperties);
        restore(schema.getMaxProperties(), kept.path("maxProperties"), Swagger2Keywords::integer, schema::setMaxProperties);
    }

    private static <T> void restore(T converted, JsonNode kept, Function<JsonNode, Optional<T>> reader, Consumer<T> setter) {
        if (converted == null) {
            reader.apply(kept).ifPresent(setter);
        }
    }

    private static Optional<BigDecimal> number(JsonNode node) {
        return node.isNumber() ? Optional.of(node.decimalValue()) : Optional.empty();
    }

    private static Optional<Integer> integer(JsonNode node) {
        return node.canConvertToInt() && node.isIntegralNumber() ? Optional.of(node.intValue()) : Optional.empty();
    }

    private static Optional<Boolean> bool(JsonNode node) {
        return node.isBoolean() ? Optional.of(node.booleanValue()) : Optional.empty();
    }

    @SuppressWarnings("unchecked")
    private static void restoreIntegerEnum(Schema<?> schema, JsonNode kept) {
        List<Object> values = StreamSupport.stream(kept.spliterator(), false).filter(JsonNode::isIntegralNumber).<Object>map(JsonNode::numberValue).toList();
        if (CatsUtil.isEmpty(schema.getEnum()) && !values.isEmpty()) {
            ((Schema<Object>) schema).setEnum(values);
        }
    }
}
