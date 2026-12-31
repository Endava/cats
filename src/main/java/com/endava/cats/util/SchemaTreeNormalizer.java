package com.endava.cats.util;

import com.endava.cats.openapi.DeclaredSchemas;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.links.Link;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.security.SecurityScheme;

import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Tolerates schemas which contracts commonly declare although their OpenAPI version does not support them, before Swagger Parser
 * drops them: {@code const}, lists of types and constraints next to {@code $ref} in OpenAPI 3.0, keywords of other types, and enums
 * which do not match a date format. It works on parsed trees, so it does not depend on how the contract is written.
 */
final class SchemaTreeNormalizer {
    private static final String X_CATS_CONST = "x-cats-const";
    private static final String X_CATS_EXCLUSIVE_MINIMUM = "x-cats-exclusive-minimum";
    private static final String X_CATS_EXCLUSIVE_MAXIMUM = "x-cats-exclusive-maximum";
    private static final String X_CATS_IF = "x-cats-if";
    private static final String X_CATS_THEN = "x-cats-then";
    private static final String X_CATS_ELSE = "x-cats-else";
    private static final String X_CATS_FORMAT = "x-cats-format";
    private static final String X_CATS_TYPES = "x-cats-types";
    private static final int MAX_REFERENCE_HOPS = 10;
    private static final String NULL_CONST_SENTINEL = "__cats_const_null__";
    private static final Pattern NON_SCHEMA_COMPONENT_REF = Pattern.compile(
            "^#/components/(?:parameters|responses|requestBodies|headers|examples|links|callbacks|securitySchemes)/");
    /** Formats whose enum values are converted to dates, bytes or lower case by Swagger Parser, which loses the ones it cannot convert. */
    private static final Set<String> CONVERTED_FORMATS = Set.of("date", "date-time", "uuid", "byte");
    private static final List<String> OBJECT_KEYWORDS = List.of("properties", "required", "additionalProperties", "minProperties", "maxProperties");
    private static final Set<String> JSON_SCHEMA_TYPES = Set.of("string", "integer", "number", "boolean", "array", "object", "null");
    private static final Set<Class<?>> TYPES_WITHOUT_SCHEMAS = Set.of(Example.class, Link.class, SecurityScheme.class);
    private static final Set<String> NAMED_MAP_KEYS = Set.of(
            "properties", "patternProperties", "schemas", "$defs", "definitions",
            "parameters", "responses", "requestBodies", "headers",
            "links", "callbacks", "paths", "content", "encoding", "mapping");
    private static final Set<String> NON_SCHEMA_KEYS = Set.of(
            "example", "examples", "default", "const", "enum",
            "info", "servers", "tags", "security", "securitySchemes", "externalDocs", "xml");

    private SchemaTreeNormalizer() {
    }

    /**
     * Normalizes a node of an OpenAPI 3.0 contract in place. Nodes of other versions are not changed.
     *
     * @param node      the root document, or a node resolved from another file
     * @param type      the model the node is read as
     * @param openapi31 whether the root document uses OpenAPI 3.1
     * @return the same node
     */
    static JsonNode normalizeOpenApi30(JsonNode node, Class<?> type, boolean openapi31) {
        boolean openApi30 = OpenAPI.class.equals(type) ? OpenApiUtils.isOpenApi30(node.path("openapi").asText()) : !openapi31;
        if (openApi30 && !TYPES_WITHOUT_SCHEMAS.contains(type)) {
            visitObjects(node, SchemaTreeNormalizer::normalizeOpenApi30Schema);
        }
        return node;
    }

    /**
     * Normalizes a Swagger 2.0 contract, or a file referenced by one, in place.
     *
     * @param node the parsed file
     * @return the same node
     */
    static JsonNode normalizeSwagger2(JsonNode node) {
        inlineParametersOfOtherOperations(node);
        moveReferencedOperationSchemas(node);
        visitObjects(node, SchemaTreeNormalizer::normalizeSwagger2Schema);
        return node;
    }

    /**
     * References such as {@code #/paths/~1pets/get/parameters/0} use the declared positions, but the conversion to OpenAPI 3.0 removes
     * body parameters and adds the ones of the path to each operation.
     */
    private static void inlineParametersOfOtherOperations(JsonNode root) {
        if (root.get("parameters") instanceof ObjectNode shared) {
            shared.properties().forEach(parameter -> parameter.setValue(followOperationReferences(root, parameter.getValue())));
        }
        root.path("paths").valueStream().forEach(path -> Stream.concat(Stream.of(path), path.valueStream())
                .map(owner -> owner.path("parameters")).filter(ArrayNode.class::isInstance).map(ArrayNode.class::cast)
                .forEach(parameters -> inlineParametersOfOtherOperations(root, parameters)));
    }

    private static void inlineParametersOfOtherOperations(JsonNode root, ArrayNode parameters) {
        for (int i = 0; i < parameters.size(); i++) {
            parameters.set(i, followOperationReferences(root, parameters.get(i)));
        }
    }

    private static JsonNode followOperationReferences(JsonNode root, JsonNode declared) {
        JsonNode target = declared;
        for (int hop = 0; hop < MAX_REFERENCE_HOPS && isOperationReference(target); hop++) {
            target = resolveReference(root, target.path("$ref").asText());
        }
        return target.isObject() && target != declared ? target.deepCopy() : declared;
    }

    private static boolean isOperationReference(JsonNode node) {
        return node.path("$ref").asText().startsWith("#/paths/");
    }

    /** Swagger Parser only resolves references to definitions, so the referenced schemas of operations are copied there. */
    private static void moveReferencedOperationSchemas(JsonNode root) {
        Map<String, JsonNode> moved = new LinkedHashMap<>();
        visitObjects(root, object -> {
            JsonNode target = isOperationReference(object) ? resolveReference(root, object.path("$ref").asText()) : null;
            if (target instanceof ObjectNode && mightBeSchema(target) && !target.has("schema")) {
                String name = definitionName(root, moved, object.path("$ref").asText(), target);
                moved.put(name, target);
                object.put("$ref", "#/definitions/" + name);
            }
        });
        if (!moved.isEmpty()) {
            ObjectNode definitions = root.get("definitions") instanceof ObjectNode declared ? declared : ((ObjectNode) root).putObject("definitions");
            moved.forEach((name, target) -> definitions.set(name, target.deepCopy()));
        }
    }

    private static String definitionName(JsonNode root, Map<String, JsonNode> moved, String ref, JsonNode target) {
        String base = ref.replaceAll("[^A-Za-z0-9]+", "_");
        return IntStream.iterate(1, i -> i + 1).mapToObj(i -> i == 1 ? base : base + "_" + i)
                .filter(name -> moved.containsKey(name) ? moved.get(name) == target : !root.path("definitions").has(name))
                .findFirst().orElse(base);
    }

    /**
     * Swagger Parser resolves references of other files relative to the root contract when they are inside {@code allOf}.
     *
     * @param node the normalized file
     * @param file the location of the file
     * @return the same node
     */
    static JsonNode qualifyAllOfReferences(JsonNode node, String file) {
        String prefix = "./" + file.substring(Math.max(file.lastIndexOf('/'), file.lastIndexOf('\\')) + 1);
        visitObjects(node, object -> object.path("allOf").valueStream()
                .filter(branch -> branch.path("$ref").asText().startsWith("#/"))
                .forEach(branch -> ((ObjectNode) branch).put("$ref", prefix + branch.path("$ref").asText())));
        return node;
    }

    private static JsonNode resolveReference(JsonNode root, String ref) {
        try {
            return root.at(JsonPointer.compile(URLDecoder.decode(ref.substring(1).replace("+", "%2B"), StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException _) {
            return MissingNode.getInstance();
        }
    }

    /**
     * Keeps the declared text of enums and defaults which are converted when a tree is read as a schema.
     *
     * @param schema the tree of a schema
     * @return the same tree, whose schemas have to be passed to {@link #restoreFormat(Schema)} after they are read
     */
    static JsonNode keepConvertedValues(JsonNode schema) {
        visitObjects(schema, SchemaTreeNormalizer::keepFormatOfConvertedValues);
        return schema;
    }

    /**
     * Moves the keywords kept as extensions by {@link #normalizeOpenApi30(JsonNode, Class, boolean)} to the parsed schemas.
     *
     * @param openAPI the parsed contract
     */
    static void restoreKeywords(OpenAPI openAPI) {
        DeclaredSchemas.forEach(openAPI, SchemaTreeNormalizer::restoreKeywords);
    }

    private static void visitObjects(JsonNode node, Consumer<ObjectNode> visitor) {
        if (node instanceof ObjectNode object) {
            visitor.accept(object);
            object.properties().forEach(entry -> visitEntry(entry, visitor));
        } else if (node instanceof ArrayNode array) {
            array.forEach(item -> visitObjects(item, visitor));
        }
    }

    private static void visitEntry(Map.Entry<String, JsonNode> entry, Consumer<ObjectNode> visitor) {
        String key = entry.getKey();
        if (NON_SCHEMA_KEYS.contains(key) || key.startsWith("x-")) {
            return;
        }
        if (NAMED_MAP_KEYS.contains(key) && entry.getValue() instanceof ObjectNode namedValues) {
            namedValues.forEach(value -> visitObjects(value, visitor));
        } else {
            visitObjects(entry.getValue(), visitor);
        }
    }

    private static void normalizeOpenApi30Schema(ObjectNode object) {
        if (mightBeSchema(object) && !object.has("in")) {
            keepConst(object);
            keepNumericExclusiveBounds(object);
            keepConditionalSchemas(object);
            replaceTypeList(object);
            moveConstrainedRefIntoAllOf(object);
            removeKeywordsOfOtherTypes(object);
            filterEnumToDeclaredType(object);
            keepFormatOfConvertedValues(object);
        }
    }

    private static void normalizeSwagger2Schema(ObjectNode object) {
        if (!mightBeSchema(object)) {
            return;
        }
        if (!object.has("in")) {
            removeKeywordsOfOtherTypes(object);
            moveRequiredNextToRefIntoAllOf(object);
            nestedSchemas(object).forEach(SchemaTreeNormalizer::moveObjectKeywordsIntoAllOf);
            Swagger2Keywords.keep(object);
        }
        filterEnumToDeclaredType(object);
        keepFormatOfConvertedValues(object);
    }

    private static Stream<JsonNode> nestedSchemas(ObjectNode schema) {
        Stream<JsonNode> properties = schema.get("properties") instanceof ObjectNode declared ? declared.valueStream() : Stream.empty();
        return Stream.concat(properties, Stream.of("items", "additionalProperties").map(schema::path));
    }

    /**
     * Swagger Parser reads either the {@code allOf} or the {@code properties} of a nested schema, so both have to be in {@code allOf}.
     */
    private static void moveObjectKeywordsIntoAllOf(JsonNode schema) {
        if (!(schema instanceof ObjectNode object) || !(object.get("allOf") instanceof ArrayNode allOf) || allOf.isEmpty()) {
            return;
        }
        allOf.forEach(SchemaTreeNormalizer::moveObjectKeywordsIntoAllOf);
        if (object.path("properties").isObject() || isListOfText(object.get("required"))) {
            ObjectNode own = allOf.addObject().put("type", "object");
            OBJECT_KEYWORDS.stream().filter(object::has).forEach(keyword -> own.set(keyword, object.remove(keyword)));
        }
    }

    /** Like in OpenAPI 3.0, contracts use {@code required} next to {@code $ref} to require fields only in some requests. */
    private static void moveRequiredNextToRefIntoAllOf(ObjectNode schema) {
        if (schema.path("$ref").isTextual() && isListOfText(schema.get("required"))) {
            JsonNode ref = schema.remove("$ref");
            ArrayNode allOf = schema.putArray("allOf");
            allOf.addObject().set("$ref", ref);
            allOf.addObject().put("type", "object").set("required", schema.remove("required"));
        }
    }

    private static boolean mightBeSchema(JsonNode object) {
        return Stream.of("openapi", "swagger", "paths", "responses").noneMatch(object::has);
    }

    private static void keepConst(ObjectNode schema) {
        JsonNode constant = schema.get("const");
        if (constant != null && !schema.has(X_CATS_CONST)) {
            schema.set(X_CATS_CONST, constant.isNull() ? TextNode.valueOf(NULL_CONST_SENTINEL) : constant.deepCopy());
        }
    }

    private static void keepNumericExclusiveBounds(ObjectNode schema) {
        keepNumericExclusiveBound(schema, "exclusiveMinimum", X_CATS_EXCLUSIVE_MINIMUM);
        keepNumericExclusiveBound(schema, "exclusiveMaximum", X_CATS_EXCLUSIVE_MAXIMUM);
    }

    private static void keepNumericExclusiveBound(ObjectNode schema, String keyword, String extension) {
        JsonNode value = schema.get(keyword);
        if (value != null && value.isNumber() && !schema.has(extension)) {
            schema.put(extension, value.decimalValue().toString());
            schema.remove(keyword);
        }
    }

    private static void keepConditionalSchemas(ObjectNode schema) {
        if (!(schema.get("if") instanceof ObjectNode)
                || (!(schema.get("then") instanceof ObjectNode) && !(schema.get("else") instanceof ObjectNode))) {
            return;
        }
        keepConditionalBranch(schema, "if", X_CATS_IF);
        keepConditionalBranch(schema, "then", X_CATS_THEN);
        keepConditionalBranch(schema, "else", X_CATS_ELSE);
    }

    private static void keepConditionalBranch(ObjectNode schema, String keyword, String extension) {
        if (schema.get(keyword) instanceof ObjectNode branch && !schema.has(extension)) {
            visitObjects(branch, SchemaTreeNormalizer::normalizeOpenApi30Schema);
            schema.set(extension, branch.deepCopy());
            schema.remove(keyword);
        }
    }

    private static void replaceTypeList(ObjectNode schema) {
        List<String> types = declaredTypes(schema.get("type"));
        if (types.isEmpty()) {
            return;
        }
        List<String> nonNullTypes = types.stream().filter(type -> !"null".equals(type)).toList();
        if (types.size() > nonNullTypes.size() && !schema.has("nullable")) {
            schema.put("nullable", true);
        }
        if (nonNullTypes.isEmpty()) {
            acceptOnlyNull(schema);
            return;
        }
        schema.put("type", selectPrimaryType(schema, nonNullTypes));
        if (nonNullTypes.size() > 1 && !schema.has(X_CATS_TYPES)) {
            types.forEach(schema.putArray(X_CATS_TYPES)::add);
        }
    }

    /**
     * Returns the distinct types of a list, or an empty list when the node is not a list or contains anything else.
     */
    private static List<String> declaredTypes(JsonNode type) {
        if (!(type instanceof ArrayNode array)) {
            return List.of();
        }
        List<String> types = StreamSupport.stream(array.spliterator(), false)
                .map(item -> item.isNull() ? "null" : item.asText()).distinct().toList();
        return JSON_SCHEMA_TYPES.containsAll(types) ? types : List.of();
    }

    private static void acceptOnlyNull(ObjectNode schema) {
        schema.remove("type");
        if (!schema.has("const") && !schema.has(X_CATS_CONST)) {
            schema.put(X_CATS_CONST, NULL_CONST_SENTINEL);
        }
    }

    private static String selectPrimaryType(ObjectNode schema, List<String> types) {
        if (schema.has("properties") && types.contains("object")) {
            return "object";
        }
        return schema.has("items") && types.contains("array") ? "array" : types.getFirst();
    }

    private static void moveConstrainedRefIntoAllOf(ObjectNode schema) {
        JsonNode ref = schema.get("$ref");
        if (ref == null || !ref.isTextual() || schema.has("content") || !hasConstraintNextToRef(schema)
                || NON_SCHEMA_COMPONENT_REF.matcher(ref.asText()).find()) {
            return;
        }
        schema.remove("$ref");
        ArrayNode allOf = schema.get("allOf") instanceof ArrayNode existing ? existing : schema.putArray("allOf");
        allOf.addObject().set("$ref", ref);
    }

    private static boolean hasConstraintNextToRef(ObjectNode schema) {
        return isListOfText(schema.get("required"))
                || (schema.get("enum") instanceof ArrayNode values && !values.isEmpty())
                || schema.path("pattern").isTextual();
    }

    private static boolean isListOfText(JsonNode node) {
        return node instanceof ArrayNode array && !array.isEmpty()
                && StreamSupport.stream(array.spliterator(), false).allMatch(JsonNode::isTextual);
    }

    private static void removeKeywordsOfOtherTypes(ObjectNode schema) {
        String type = schema.path("type").asText();
        if ("array".equals(type)) {
            removeObject(schema, "properties");
        } else if (JSON_SCHEMA_TYPES.contains(type) && !"null".equals(type)) {
            removeObject(schema, "items");
            if (!"object".equals(type) && schema.path("properties").isEmpty()) {
                removeObject(schema, "properties");
            }
        } else if (type.isEmpty() && hasSubstantiveChoiceBranches(schema)) {
            propagateSiblingItemsToUntypedArrayBranches(schema);
            removeObject(schema, "items");
        }
    }

    private static void propagateSiblingItemsToUntypedArrayBranches(ObjectNode schema) {
        if (!(schema.get("items") instanceof ObjectNode siblingItems) || siblingItems.isEmpty()) {
            return;
        }
        Stream.of("oneOf", "anyOf")
                .map(schema::get)
                .filter(ArrayNode.class::isInstance)
                .map(ArrayNode.class::cast)
                .flatMap(branches -> StreamSupport.stream(branches.spliterator(), false))
                .filter(ObjectNode.class::isInstance)
                .map(ObjectNode.class::cast)
                .filter(branch -> "array".equals(branch.path("type").asText())
                        && (!branch.has("items") || branch.path("items").isEmpty()))
                .forEach(branch -> branch.set("items", siblingItems.deepCopy()));
    }

    private static boolean hasSubstantiveChoiceBranches(ObjectNode schema) {
        return Stream.of("oneOf", "anyOf")
                .map(schema::get)
                .filter(ArrayNode.class::isInstance)
                .map(ArrayNode.class::cast)
                .anyMatch(branches -> StreamSupport.stream(branches.spliterator(), false)
                        .filter(ObjectNode.class::isInstance)
                        .anyMatch(SchemaTreeNormalizer::isSubstantiveChoiceBranch));
    }

    private static boolean isSubstantiveChoiceBranch(JsonNode branch) {
        return Stream.of("$ref", "type", "items", "properties", "allOf", "oneOf", "anyOf", "enum", "const")
                .anyMatch(branch::has);
    }

    private static void filterEnumToDeclaredType(ObjectNode schema) {
        if (!(schema.get("enum") instanceof ArrayNode enumNode) || enumNode.isEmpty() || schema.has(X_CATS_TYPES)) {
            return;
        }
        String type = schema.path("type").asText();
        if (!JSON_SCHEMA_TYPES.contains(type)) {
            return;
        }
        boolean nullable = schema.path("nullable").asBoolean(false);
        List<JsonNode> matching = StreamSupport.stream(enumNode.spliterator(), false)
                .filter(value -> matchesDeclaredJsonType(value, type, nullable))
                .toList();
        if (!matching.isEmpty() && matching.size() < enumNode.size()) {
            ArrayNode filtered = schema.putArray("enum");
            matching.forEach(filtered::add);
        }
    }

    private static boolean matchesDeclaredJsonType(JsonNode value, String type, boolean nullable) {
        if (value.isNull()) {
            return nullable || "null".equals(type);
        }
        return switch (type) {
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            default -> false;
        };
    }

    private static void removeObject(ObjectNode schema, String keyword) {
        if (schema.get(keyword) instanceof ObjectNode) {
            schema.remove(keyword);
        }
    }

    private static void keepFormatOfConvertedValues(ObjectNode schema) {
        String format = schema.path("format").asText();
        if (!CONVERTED_FORMATS.contains(format)) {
            return;
        }
        Stream<JsonNode> values = Stream.concat(schema.path("enum").valueStream(), Stream.ofNullable(schema.get("default")));
        boolean formatted = values.allMatch(value -> isNullOrFormatted(value, format));
        if (schema.path("enum").isArray() || (formatted && schema.path("default").isTextual())) {
            schema.remove("format");
            if (formatted) {
                schema.put(X_CATS_FORMAT, format);
            }
        }
    }

    private static boolean isNullOrFormatted(JsonNode value, String format) {
        return value.isNull() || (value.isTextual() && isFormatted(value.asText(), format));
    }

    private static boolean isFormatted(String value, String format) {
        try {
            switch (format) {
                case "date" -> LocalDate.parse(value);
                case "date-time" -> OffsetDateTime.parse(value);
                case "uuid" -> UUID.fromString(value);
                default -> Base64.getDecoder().decode(value);
            }
            return true;
        } catch (DateTimeParseException | IllegalArgumentException _) {
            return false;
        }
    }

    /**
     * Parameters of Swagger 2.0 declare the keywords of their schema next to their name.
     *
     * @param parameter the converted parameter
     * @return the same parameter
     */
    static Parameter restoreFormat(Parameter parameter) {
        Map<String, Object> extensions = parameter.getExtensions();
        if (extensions != null && parameter.getSchema() != null && extensions.remove(X_CATS_FORMAT) instanceof String format) {
            parameter.getSchema().setFormat(format);
            parameter.setExtensions(extensions.isEmpty() ? null : extensions);
        }
        return parameter;
    }

    static void restoreFormat(Schema<?> schema) {
        if (schema.getExtensions() != null && schema.getExtensions().remove(X_CATS_FORMAT) instanceof String format) {
            schema.setFormat(format);
            if (schema.getExtensions().isEmpty()) {
                schema.setExtensions(null);
            }
        }
    }

    private static void restoreKeywords(Schema<?> schema) {
        restoreFormat(schema);
        Map<String, Object> extensions = schema.getExtensions();
        if (extensions == null) {
            return;
        }
        Object constant = extensions.remove(X_CATS_CONST);
        if (constant != null && schema.getConst() == null) {
            schema.setConst(NULL_CONST_SENTINEL.equals(constant) ? NullNode.getInstance() : constant);
        }
        restoreExclusiveBound(extensions.remove(X_CATS_EXCLUSIVE_MINIMUM),
                schema.getExclusiveMinimumValue(), schema::setExclusiveMinimumValue);
        restoreExclusiveBound(extensions.remove(X_CATS_EXCLUSIVE_MAXIMUM),
                schema.getExclusiveMaximumValue(), schema::setExclusiveMaximumValue);
        restoreConditionalBranch(extensions.remove(X_CATS_IF), schema.getIf(), schema::setIf);
        restoreConditionalBranch(extensions.remove(X_CATS_THEN), schema.getThen(), schema::setThen);
        restoreConditionalBranch(extensions.remove(X_CATS_ELSE), schema.getElse(), schema::setElse);
        if (extensions.remove(X_CATS_TYPES) instanceof List<?> types && !types.isEmpty()) {
            schema.setTypes(types.stream().map(String::valueOf).collect(LinkedHashSet::new, Set::add, Set::addAll));
        }
        if (extensions.isEmpty()) {
            schema.setExtensions(null);
        }
    }

    private static void restoreExclusiveBound(Object kept, BigDecimal existing, Consumer<BigDecimal> setter) {
        if (kept != null && existing == null) {
            parseDecimal(kept).ifPresent(setter);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void restoreConditionalBranch(Object kept, Schema<?> existing, Consumer<Schema> setter) {
        if (kept == null || existing != null) {
            return;
        }
        try {
            Schema<?> restored = Json31.mapper().convertValue(kept, Schema.class);
            if (restored != null) {
                setter.accept(restored);
            }
        } catch (IllegalArgumentException _) {
            // Malformed conditional extension; ignore safely.
        }
    }

    private static Optional<BigDecimal> parseDecimal(Object raw) {
        if (raw instanceof BigDecimal decimal) {
            return Optional.of(decimal);
        }
        try {
            return Optional.of(new BigDecimal(String.valueOf(raw).trim()));
        } catch (NumberFormatException _) {
            return Optional.empty();
        }
    }
}
