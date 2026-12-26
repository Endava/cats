package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.AuthorizationValue;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import io.swagger.v3.parser.util.DeserializationUtils;
import org.apache.commons.lang3.StringUtils;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads OpenAPI 3.x contracts keeping text such as {@code OFF} or {@code no} as declared,
 * and preserving JSON Schema {@code const} and array {@code type} keywords on OpenAPI 3.0.x schemas that Swagger Parser drops.
 */
final class Yaml12OpenApiParser extends OpenAPIV3Parser {
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final String X_CATS_CONST = "x-cats-const";
    private static final String X_CATS_TYPES = "x-cats-types";
    private static final String NULL_CONST_SENTINEL = "__cats_const_null__";
    private static final int MAX_NESTING_DEPTH = 1_000;
    private static final Pattern MAY_CONTAIN_CONST = Pattern.compile("(?m)(?:^|[\\s{,])[\"']?const[\"']?\\s*:");
    private static final Pattern MAY_CONTAIN_ARRAY_TYPE = Pattern.compile("(?m)(?:^|[\\s{,])[\"']?type[\"']?\\s*:\\s*(?:\\[|\\R\\s*-\\s)");
    private static final Pattern OPENAPI_30_VERSION = Pattern.compile("(?m)[\"']?openapi[\"']?\\s*:\\s*[\"']?3\\.0\\.");
    private static final Pattern REF_LINE = Pattern.compile("^([ \\t]*)(?:-\\s+)?[\"']?\\$ref[\"']?\\s*:");
    private static final Pattern SIBLING_CONSTRAINT_LINE = Pattern.compile(
            "^([ \\t]*)(?:-\\s+)?[\"']?(?:required|enum|pattern)[\"']?\\s*:");
    private static final Pattern INLINE_SIBLING_CONSTRAINT = Pattern.compile(
            "[\"']?(?:required|enum|pattern)[\"']?\\s*:");
    private static final Pattern NON_SCHEMA_COMPONENT_REF = Pattern.compile(
            "^#/components/(?:parameters|responses|requestBodies|headers|examples|links|callbacks|securitySchemes)/");
    private static final Set<String> JSON_SCHEMA_TYPES = Set.of(
            "string", "integer", "number", "boolean", "array", "object", "null");
    private static final Set<String> NON_ARRAY_JSON_TYPES = Set.of(
            "string", "integer", "number", "boolean", "object");
    private static final Pattern ITEMS_KEY_LINE = Pattern.compile("^([ \\t]*)(?:-\\s+)?[\"']?items[\"']?\\s*:");
    private static final Pattern TYPE_KEY_LINE = Pattern.compile("^([ \\t]*)(?:-\\s+)?[\"']?type[\"']?\\s*:\\s*[\"']?(object|string|integer|number|boolean|array)[\"']?\\s*(?:,|}|#|$)");
    private static final Pattern INLINE_NON_ARRAY_ITEMS = Pattern.compile("[\"']?type[\"']?\\s*:\\s*[\"']?(?:object|string|integer|number|boolean)[\"']?[^}\\r\\n]{0,500}[\"']?items[\"']?\\s*:|[\"']?items[\"']?\\s*:[^}\\r\\n]{0,500}[\"']?type[\"']?\\s*:\\s*[\"']?(?:object|string|integer|number|boolean)[\"']?");
    private static final Pattern INLINE_ARRAY_PROPERTIES = Pattern.compile("[\"']?type[\"']?\\s*:\\s*[\"']?array[\"']?[^}\\r\\n]{0,500}[\"']?properties[\"']?\\s*:|[\"']?properties[\"']?\\s*:[^}\\r\\n]{0,500}[\"']?type[\"']?\\s*:\\s*[\"']?array[\"']?");
    private static final Pattern PROPERTIES_KEY_LINE = Pattern.compile("^([ \\t]*)(?:-\\s+)?[\"']?properties[\"']?\\s*:");
    private static final Pattern DATE_FORMAT_LINE = Pattern.compile("^([ \\t]*(?:-\\s+)?)[\"']?format[\"']?\\s*:\\s*[\"']?date(?:-time)?[\"']?\\s*(?:,|}|#|$)");
    private static final Pattern ENUM_KEY_LINE = Pattern.compile("^([ \\t]*(?:-\\s+)?)[\"']?enum[\"']?\\s*:");
    private static final Pattern INLINE_DATE_FORMAT_ENUM = Pattern.compile("[\"']?format[\"']?\\s*:\\s*[\"']?date(?:-time)?[\"']?[^}\\r\\n]{0,500}[\"']?enum[\"']?\\s*:|[\"']?enum[\"']?\\s*:[^}\\r\\n]{0,500}[\"']?format[\"']?\\s*:\\s*[\"']?date(?:-time)?[\"']?");
    private static final Set<String> NAMED_MAP_KEYS = Set.of(
            "properties", "patternProperties", "schemas", "$defs", "definitions",
            "parameters", "responses", "requestBodies", "headers",
            "links", "callbacks", "paths", "content", "encoding", "mapping");
    private static final Set<String> NON_SCHEMA_KEYS = Set.of(
            "example", "examples", "default", "const", "enum",
            "info", "servers", "tags", "security", "securitySchemes", "externalDocs", "xml");

    static {
        DeserializationUtils.getOptions().setYamlPreprocessor(YamlTextScalars::quote);
    }

    @Override
    public SwaggerParseResult readContents(String contents, List<AuthorizationValue> auth, ParseOptions options, String location) {
        String quoted = YamlTextScalars.quote(contents);
        boolean normalizeOpenApi30 = shouldNormalizeOpenApi30Schemas(quoted);
        String prepared = normalizeOpenApi30 ? normalizeOpenApi30Schemas(quoted) : quoted;
        SwaggerParseResult result = super.readContents(prepared, auth, options, location);
        if (normalizeOpenApi30 && result != null && result.getOpenAPI() != null) {
            restoreFromExtensions(result.getOpenAPI());
        }
        return result;
    }

    private static boolean shouldNormalizeOpenApi30Schemas(String contents) {
        return StringUtils.isNotBlank(contents)
                && OPENAPI_30_VERSION.matcher(contents).find()
                && (MAY_CONTAIN_CONST.matcher(contents).find()
                        || MAY_CONTAIN_ARRAY_TYPE.matcher(contents).find()
                        || hasPossibleRefWithSiblingConstraints(contents)
                        || hasPossibleMismatchedTypeAndStructure(contents)
                        || hasPossibleTemporalEnumConflict(contents));
    }

    static String normalizeSwagger2Schemas(String contents) {
        if (StringUtils.isBlank(contents)
                || (!hasPossibleMismatchedTypeAndStructure(contents) && !hasPossibleTemporalEnumConflict(contents))) {
            return contents;
        }
        try {
            JsonNode tree = createReader(contents).readTree(contents);
            if (!(tree instanceof ObjectNode root) || !normalizeSwagger2Nodes(root)) {
                return contents;
            }
            return JSON_MAPPER.writeValueAsString(root);
        } catch (IOException | YAMLException _) {
            return contents;
        }
    }

    private static boolean hasPossibleMismatchedTypeAndStructure(String contents) {
        boolean hasItems = contents.contains("items");
        boolean hasProps = contents.contains("properties");
        if (!hasItems && !hasProps) {
            return false;
        }
        String[] lines = contents.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (hasItems && isLinePossibleNonArrayWithItems(lines, i, line)) {
                return true;
            }
            if (hasProps && isLinePossibleArrayWithProperties(lines, i, line)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLinePossibleNonArrayWithItems(String[] lines, int index, String line) {
        if (!line.contains("items")) {
            return false;
        }
        if (INLINE_NON_ARRAY_ITEMS.matcher(line).find()) {
            return true;
        }
        var matcher = ITEMS_KEY_LINE.matcher(line);
        return matcher.find() && hasSiblingTypeLine(lines, index, matcher.group(1).length(), false);
    }

    private static boolean isLinePossibleArrayWithProperties(String[] lines, int index, String line) {
        if (!line.contains("properties")) {
            return false;
        }
        if (INLINE_ARRAY_PROPERTIES.matcher(line).find()) {
            return true;
        }
        var matcher = PROPERTIES_KEY_LINE.matcher(line);
        return matcher.find() && hasSiblingTypeLine(lines, index, matcher.group(1).length(), true);
    }

    private static boolean hasSiblingTypeLine(String[] lines, int keyIndex, int indent, boolean expectArray) {
        return scanForSiblingType(lines, keyIndex - 1, -1, indent, expectArray)
                || scanForSiblingType(lines, keyIndex + 1, 1, indent, expectArray);
    }

    private static boolean scanForSiblingType(String[] lines, int start, int step, int indent, boolean expectArray) {
        for (int i = start, steps = 0; i >= 0 && i < lines.length && steps < 200; i += step, steps++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int lineIndent = line.length() - line.stripLeading().length();
            if (lineIndent < indent) {
                return false;
            }
            if (lineIndent == indent) {
                var matcher = TYPE_KEY_LINE.matcher(line);
                if (matcher.find()) {
                    boolean isArray = "array".equals(matcher.group(2));
                    return expectArray == isArray;
                }
            }
        }
        return false;
    }

    private static boolean hasPossibleRefWithSiblingConstraints(String contents) {
        if (!contents.contains("$ref")) {
            return false;
        }
        String[] lines = contents.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!line.contains("$ref")) {
                continue;
            }
            if (INLINE_SIBLING_CONSTRAINT.matcher(line).find()) {
                return true;
            }
            var refMatcher = REF_LINE.matcher(line);
            if (refMatcher.find() && hasSiblingConstraintLine(lines, i, refMatcher.group(1).length())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSiblingConstraintLine(String[] lines, int refIndex, int indent) {
        return scanForSiblingConstraint(lines, refIndex - 1, -1, indent)
                || scanForSiblingConstraint(lines, refIndex + 1, 1, indent);
    }

    private static boolean scanForSiblingConstraint(String[] lines, int start, int step, int indent) {
        for (int i = start, steps = 0; i >= 0 && i < lines.length && steps < 40; i += step, steps++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int lineIndent = line.length() - line.stripLeading().length();
            if (lineIndent < indent) {
                return false;
            }
            if (lineIndent == indent && SIBLING_CONSTRAINT_LINE.matcher(line).find()) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeOpenApi30Schemas(String contents) {
        try {
            ObjectMapper reader = createReader(contents);
            JsonNode tree = reader.readTree(contents);
            if (!(tree instanceof ObjectNode root) || !isOpenApi30Root(root)) {
                return contents;
            }
            if (!normalizeSchemaNodes(root)) {
                return contents;
            }
            return JSON_MAPPER.writeValueAsString(root);
        } catch (IOException | YAMLException _) {
            return contents;
        }
    }

    private static ObjectMapper createReader(String contents) {
        if (contents.stripLeading().startsWith("{")) {
            return new ObjectMapper();
        }
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setCodePointLimit(OpenApiUtils.MAX_YAML_CODE_POINTS);
        loaderOptions.setMaxAliasesForCollections(Integer.MAX_VALUE);
        loaderOptions.setNestingDepthLimit(MAX_NESTING_DEPTH);
        return new ObjectMapper(YAMLFactory.builder().loaderOptions(loaderOptions).build());
    }

    private static boolean isOpenApi30Root(ObjectNode root) {
        JsonNode version = root.get("openapi");
        return version != null && version.isTextual() && version.asText().startsWith("3.0.");
    }

    private static boolean normalizeSchemaNodes(JsonNode node) {
        if (node == null) {
            return false;
        }
        boolean modified = false;
        if (node instanceof ObjectNode obj) {
            if (isSchemaLikeObject(obj)) {
                modified |= markSchemaConst(obj);
                modified |= normalizeArrayType(obj);
                modified |= normalizeRefWithSiblingConstraints(obj);
                modified |= stripMismatchedStructureKeywords(obj);
                modified |= stripIncompatibleTemporalFormat(obj);
            }
            for (Map.Entry<String, JsonNode> entry : obj.properties()) {
                String key = entry.getKey();
                if (NON_SCHEMA_KEYS.contains(key) || key.startsWith("x-")) {
                    continue;
                }
                if (NAMED_MAP_KEYS.contains(key) && entry.getValue() instanceof ObjectNode mapNode) {
                    modified |= normalizeNamedMapValues(mapNode);
                } else {
                    modified |= normalizeSchemaNodes(entry.getValue());
                }
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                modified |= normalizeSchemaNodes(item);
            }
        }
        return modified;
    }

    private static boolean markSchemaConst(ObjectNode obj) {
        if (!obj.has("const") || obj.has(X_CATS_CONST)) {
            return false;
        }
        JsonNode constValue = obj.get("const");
        obj.set(X_CATS_CONST, constValue.isNull() ? TextNode.valueOf(NULL_CONST_SENTINEL) : constValue.deepCopy());
        return true;
    }

    private static boolean normalizeRefWithSiblingConstraints(ObjectNode obj) {
        JsonNode refNode = obj.get("$ref");
        if (refNode == null || !refNode.isTextual() || obj.has("content")) {
            return false;
        }
        String ref = refNode.asText();
        if (NON_SCHEMA_COMPONENT_REF.matcher(ref).find() || !hasSiblingSchemaConstraint(obj)) {
            return false;
        }
        obj.remove("$ref");
        ArrayNode allOf = obj.get("allOf") instanceof ArrayNode existing ? existing : obj.putArray("allOf");
        ObjectNode refEntry = allOf.addObject();
        refEntry.put("$ref", ref);
        return true;
    }

    private static boolean hasSiblingSchemaConstraint(ObjectNode obj) {
        return hasTextArrayNode(obj.get("required"))
                || (obj.get("enum") instanceof ArrayNode enumArray && !enumArray.isEmpty())
                || (obj.get("pattern") != null && obj.get("pattern").isTextual());
    }

    private static boolean hasTextArrayNode(JsonNode node) {
        if (!(node instanceof ArrayNode array) || array.isEmpty()) {
            return false;
        }
        for (JsonNode item : array) {
            if (!item.isTextual()) {
                return false;
            }
        }
        return true;
    }

    private static boolean normalizeArrayType(ObjectNode obj) {
        JsonNode typeNode = obj.get("type");
        if (typeNode == null || !typeNode.isArray() || typeNode.isEmpty()) {
            return false;
        }
        List<String> validTypes = extractValidJsonSchemaTypes(typeNode);
        if (validTypes.isEmpty()) {
            return false;
        }
        boolean hasNull = validTypes.contains("null");
        List<String> nonNullTypes = validTypes.stream().filter(type -> !"null".equals(type)).distinct().toList();
        if (nonNullTypes.isEmpty()) {
            applyNullOnlyType(obj);
            return true;
        }
        obj.put("type", selectPrimaryType(obj, nonNullTypes));
        if (hasNull && !obj.has("nullable")) {
            obj.put("nullable", true);
        }
        if (nonNullTypes.size() > 1 && !obj.has(X_CATS_TYPES)) {
            ArrayNode typesArray = obj.putArray(X_CATS_TYPES);
            validTypes.stream().distinct().forEach(typesArray::add);
        }
        return true;
    }

    private static List<String> extractValidJsonSchemaTypes(JsonNode typeNode) {
        List<String> validTypes = new ArrayList<>();
        for (JsonNode item : typeNode) {
            if (item.isNull()) {
                validTypes.add("null");
                continue;
            }
            if (!item.isTextual() || !JSON_SCHEMA_TYPES.contains(item.asText())) {
                return List.of();
            }
            validTypes.add(item.asText());
        }
        return validTypes;
    }

    private static void applyNullOnlyType(ObjectNode obj) {
        obj.remove("type");
        if (!obj.has("nullable")) {
            obj.put("nullable", true);
        }
        if (!obj.has("const") && !obj.has(X_CATS_CONST)) {
            obj.set(X_CATS_CONST, TextNode.valueOf(NULL_CONST_SENTINEL));
        }
    }

    private static String selectPrimaryType(ObjectNode obj, List<String> nonNullTypes) {
        if (obj.has("properties") && nonNullTypes.contains("object")) {
            return "object";
        }
        if (obj.has("items") && nonNullTypes.contains("array")) {
            return "array";
        }
        return nonNullTypes.getFirst();
    }

    private static boolean normalizeNamedMapValues(ObjectNode mapNode) {
        boolean modified = false;
        for (Map.Entry<String, JsonNode> child : mapNode.properties()) {
            modified |= normalizeSchemaNodes(child.getValue());
        }
        return modified;
    }

    private static boolean normalizeSwagger2Nodes(JsonNode node) {
        if (node == null) {
            return false;
        }
        boolean modified = false;
        if (node instanceof ObjectNode obj) {
            if (isSchemaLikeObject(obj)) {
                modified |= stripMismatchedStructureKeywords(obj);
                modified |= stripIncompatibleTemporalFormat(obj);
            } else if (isSwagger2ParameterObject(obj)) {
                modified |= stripIncompatibleTemporalFormat(obj);
            }
            for (Map.Entry<String, JsonNode> entry : obj.properties()) {
                String key = entry.getKey();
                if (NON_SCHEMA_KEYS.contains(key) || key.startsWith("x-")) {
                    continue;
                }
                if (NAMED_MAP_KEYS.contains(key) && entry.getValue() instanceof ObjectNode mapNode) {
                    modified |= normalizeSwagger2NamedMapValues(mapNode);
                } else {
                    modified |= normalizeSwagger2Nodes(entry.getValue());
                }
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                modified |= normalizeSwagger2Nodes(item);
            }
        }
        return modified;
    }

    private static boolean normalizeSwagger2NamedMapValues(ObjectNode mapNode) {
        boolean modified = false;
        for (Map.Entry<String, JsonNode> child : mapNode.properties()) {
            modified |= normalizeSwagger2Nodes(child.getValue());
        }
        return modified;
    }

    private static boolean stripMismatchedStructureKeywords(ObjectNode obj) {
        JsonNode typeNode = obj.get("type");
        if (typeNode == null || !typeNode.isTextual()) {
            return false;
        }
        String type = typeNode.asText();
        if (NON_ARRAY_JSON_TYPES.contains(type) && obj.get("items") instanceof ObjectNode) {
            obj.remove("items");
            return true;
        }
        if ("array".equals(type) && obj.get("properties") instanceof ObjectNode) {
            obj.remove("properties");
            return true;
        }
        return false;
    }

    private static boolean hasPossibleTemporalEnumConflict(String contents) {
        if (!contents.contains("enum") || !contents.contains("date")) {
            return false;
        }
        String[] lines = contents.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!line.contains("date")) {
                continue;
            }
            if (INLINE_DATE_FORMAT_ENUM.matcher(line).find()) {
                return true;
            }
            var matcher = DATE_FORMAT_LINE.matcher(line);
            if (matcher.find() && hasSiblingKeyLine(lines, i, matcher.group(1).length(), ENUM_KEY_LINE)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSiblingKeyLine(String[] lines, int keyIndex, int indent, Pattern siblingPattern) {
        return scanForSiblingKey(lines, keyIndex - 1, -1, indent, siblingPattern)
                || scanForSiblingKey(lines, keyIndex + 1, 1, indent, siblingPattern);
    }

    private static boolean scanForSiblingKey(String[] lines, int start, int step, int indent, Pattern siblingPattern) {
        for (int i = start, steps = 0; i >= 0 && i < lines.length && steps < 2000; i += step, steps++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int lineIndent = line.length() - line.stripLeading().length();
            var siblingMatcher = siblingPattern.matcher(line);
            if (siblingMatcher.find() && siblingMatcher.group(1).length() == indent) {
                return true;
            }
            if (lineIndent < indent) {
                return false;
            }
        }
        return false;
    }

    private static boolean stripIncompatibleTemporalFormat(ObjectNode obj) {
        String format = obj.path("format").asText(null);
        if (!"date".equals(format) && !"date-time".equals(format)) {
            return false;
        }
        if (!(obj.get("enum") instanceof ArrayNode enumArray) || enumArray.isEmpty()) {
            return false;
        }
        for (JsonNode entry : enumArray) {
            if (entry.isNull()) {
                continue;
            }
            if (!entry.isTextual() || !isValidIsoTemporal(format, entry.asText())) {
                obj.remove("format");
                return true;
            }
        }
        return false;
    }

    private static boolean isValidIsoTemporal(String format, String value) {
        try {
            if ("date".equals(format)) {
                LocalDate.parse(value);
            } else {
                OffsetDateTime.parse(value);
            }
            return true;
        } catch (DateTimeParseException _) {
            return false;
        }
    }

    private static boolean isSchemaLikeObject(ObjectNode obj) {
        return !obj.has("openapi") && !obj.has("swagger") && !obj.has("paths") && !obj.has("responses") && !obj.has("in");
    }

    private static boolean isSwagger2ParameterObject(ObjectNode obj) {
        return obj.has("in") && !obj.has("swagger") && !obj.has("openapi") && !obj.has("paths");
    }

    private static void restoreFromExtensions(OpenAPI openAPI) {
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Components components = openAPI.getComponents();
        if (components != null) {
            restoreComponentSchemas(components, visited);
        }
        if (openAPI.getPaths() != null) {
            openAPI.getPaths().values().forEach(pathItem -> restorePathItem(pathItem, visited));
        }
    }

    private static void restoreComponentSchemas(Components components, Set<Schema<?>> visited) {
        if (components.getSchemas() != null) {
            components.getSchemas().values().forEach(schema -> restoreSchema(schema, visited));
        }
        if (components.getParameters() != null) {
            components.getParameters().values().forEach(param -> restoreParameter(param, visited));
        }
        if (components.getRequestBodies() != null) {
            components.getRequestBodies().values().forEach(body -> restoreRequestBody(body, visited));
        }
        if (components.getResponses() != null) {
            components.getResponses().values().forEach(response -> restoreResponse(response, visited));
        }
        if (components.getHeaders() != null) {
            components.getHeaders().values().forEach(header -> restoreHeader(header, visited));
        }
    }

    private static void restorePathItem(PathItem pathItem, Set<Schema<?>> visited) {
        if (pathItem == null) {
            return;
        }
        if (pathItem.getParameters() != null) {
            pathItem.getParameters().forEach(param -> restoreParameter(param, visited));
        }
        if (pathItem.readOperations() != null) {
            pathItem.readOperations().forEach(op -> restoreOperation(op, visited));
        }
    }

    private static void restoreOperation(Operation operation, Set<Schema<?>> visited) {
        if (operation == null) {
            return;
        }
        if (operation.getParameters() != null) {
            operation.getParameters().forEach(param -> restoreParameter(param, visited));
        }
        restoreRequestBody(operation.getRequestBody(), visited);
        if (operation.getResponses() != null) {
            operation.getResponses().values().forEach(response -> restoreResponse(response, visited));
        }
    }

    private static void restoreParameter(Parameter parameter, Set<Schema<?>> visited) {
        if (parameter != null) {
            restoreSchema(parameter.getSchema(), visited);
            restoreContent(parameter.getContent(), visited);
        }
    }

    private static void restoreHeader(Header header, Set<Schema<?>> visited) {
        if (header != null) {
            restoreSchema(header.getSchema(), visited);
            restoreContent(header.getContent(), visited);
        }
    }

    private static void restoreRequestBody(RequestBody body, Set<Schema<?>> visited) {
        if (body != null) {
            restoreContent(body.getContent(), visited);
        }
    }

    private static void restoreResponse(ApiResponse response, Set<Schema<?>> visited) {
        if (response != null) {
            restoreContent(response.getContent(), visited);
            if (response.getHeaders() != null) {
                response.getHeaders().values().forEach(header -> restoreHeader(header, visited));
            }
        }
    }

    private static void restoreContent(Content content, Set<Schema<?>> visited) {
        if (content != null) {
            content.values().stream()
                    .filter(mediaType -> mediaType != null && mediaType.getSchema() != null)
                    .map(MediaType::getSchema)
                    .forEach(schema -> restoreSchema(schema, visited));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void restoreSchema(Schema<?> schema, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return;
        }
        applyCatsExtensions(schema);
        if (schema.getProperties() != null) {
            schema.getProperties().values().forEach(prop -> restoreSchema((Schema<?>) prop, visited));
        }
        if (schema.getPatternProperties() != null) {
            schema.getPatternProperties().values().forEach(prop -> restoreSchema((Schema<?>) prop, visited));
        }
        restoreSchema(schema.getItems(), visited);
        if (schema.getAdditionalProperties() instanceof Schema<?> addProps) {
            restoreSchema(addProps, visited);
        }
        restoreSchemaList(schema.getAllOf(), visited);
        restoreSchemaList(schema.getOneOf(), visited);
        restoreSchemaList(schema.getAnyOf(), visited);
        restoreSchema(schema.getNot(), visited);
    }

    @SuppressWarnings("rawtypes")
    private static void restoreSchemaList(List<Schema> schemas, Set<Schema<?>> visited) {
        if (schemas != null) {
            schemas.forEach(sub -> restoreSchema(sub, visited));
        }
    }

    private static void applyCatsExtensions(Schema<?> schema) {
        Map<String, Object> extensions = schema.getExtensions();
        if (extensions == null) {
            return;
        }
        if (extensions.containsKey(X_CATS_CONST)) {
            Object raw = extensions.remove(X_CATS_CONST);
            if (schema.getConst() == null) {
                schema.setConst(NULL_CONST_SENTINEL.equals(raw) ? NullNode.getInstance() : raw);
            }
        }
        if (extensions.containsKey(X_CATS_TYPES)) {
            Object rawTypes = extensions.remove(X_CATS_TYPES);
            if (rawTypes instanceof List<?> list) {
                Set<String> restored = new LinkedHashSet<>();
                list.stream().filter(String.class::isInstance).map(String.class::cast).forEach(restored::add);
                if (!restored.isEmpty()) {
                    schema.setTypes(restored);
                }
            }
        }
        if (extensions.isEmpty()) {
            schema.setExtensions(null);
        }
    }
}
