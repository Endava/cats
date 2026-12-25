package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.apache.commons.lang3.StringUtils;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads OpenAPI 3.x contracts keeping text such as {@code OFF} or {@code no} as declared,
 * and preserving JSON Schema {@code const} keywords on OpenAPI 3.0.x schemas that Swagger Parser drops.
 */
final class Yaml12OpenApiParser extends OpenAPIV3Parser {
    private static final String X_CATS_CONST = "x-cats-const";
    private static final String NULL_CONST_SENTINEL = "__cats_const_null__";
    private static final int MAX_NESTING_DEPTH = 1_000;
    private static final Pattern MAY_CONTAIN_CONST = Pattern.compile("(?m)(?:^|[\\s{,])[\"']?const[\"']?\\s*:");
    private static final Pattern OPENAPI_30_VERSION = Pattern.compile("(?m)[\"']?openapi[\"']?\\s*:\\s*[\"']?3\\.0\\.");
    private static final Set<String> NAMED_MAP_KEYS = Set.of(
            "properties", "patternProperties", "schemas", "$defs", "definitions",
            "parameters", "responses", "requestBodies", "headers",
            "links", "callbacks", "securitySchemes", "paths", "content", "encoding", "mapping");
    private static final Set<String> NON_SCHEMA_KEYS = Set.of(
            "example", "examples", "default", "const", "enum",
            "info", "servers", "tags", "security", "externalDocs", "xml");

    @Override
    public SwaggerParseResult readContents(String contents, List<AuthorizationValue> auth, ParseOptions options, String location) {
        String quoted = YamlTextScalars.quote(contents);
        boolean preserveConst = shouldPreserveOpenApi30Const(quoted);
        String prepared = preserveConst ? injectOpenApi30ConstExtensions(quoted) : quoted;
        SwaggerParseResult result = super.readContents(prepared, auth, options, location);
        if (preserveConst && result != null && result.getOpenAPI() != null) {
            restoreConstFromExtensions(result.getOpenAPI());
        }
        return result;
    }

    private static boolean shouldPreserveOpenApi30Const(String contents) {
        return StringUtils.isNotBlank(contents)
                && MAY_CONTAIN_CONST.matcher(contents).find()
                && OPENAPI_30_VERSION.matcher(contents).find();
    }

    private static String injectOpenApi30ConstExtensions(String contents) {
        try {
            ObjectMapper reader = createReader(contents);
            JsonNode tree = reader.readTree(contents);
            if (!(tree instanceof ObjectNode root) || !isOpenApi30Root(root)) {
                return contents;
            }
            if (!markSchemaConstNodes(root)) {
                return contents;
            }
            return new ObjectMapper().writeValueAsString(root);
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

    private static boolean markSchemaConstNodes(JsonNode node) {
        if (node == null) {
            return false;
        }
        boolean modified = false;
        if (node instanceof ObjectNode obj) {
            if (obj.has("const") && !obj.has(X_CATS_CONST) && isSchemaLikeObject(obj)) {
                JsonNode constValue = obj.get("const");
                obj.set(X_CATS_CONST, constValue.isNull() ? TextNode.valueOf(NULL_CONST_SENTINEL) : constValue.deepCopy());
                modified = true;
            }
            for (Map.Entry<String, JsonNode> entry : obj.properties()) {
                if (NON_SCHEMA_KEYS.contains(entry.getKey())) {
                    continue;
                }
                if (NAMED_MAP_KEYS.contains(entry.getKey()) && entry.getValue() instanceof ObjectNode mapNode) {
                    modified |= markNamedMapValues(mapNode);
                } else {
                    modified |= markSchemaConstNodes(entry.getValue());
                }
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                modified |= markSchemaConstNodes(item);
            }
        }
        return modified;
    }

    private static boolean markNamedMapValues(ObjectNode mapNode) {
        boolean modified = false;
        for (Map.Entry<String, JsonNode> child : mapNode.properties()) {
            modified |= markSchemaConstNodes(child.getValue());
        }
        return modified;
    }

    private static boolean isSchemaLikeObject(ObjectNode obj) {
        return !obj.has("openapi") && !obj.has("paths") && !obj.has("responses") && !obj.has("in");
    }

    private static void restoreConstFromExtensions(OpenAPI openAPI) {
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
        applyConstExtension(schema);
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

    private static void applyConstExtension(Schema<?> schema) {
        Map<String, Object> extensions = schema.getExtensions();
        if (extensions == null || !extensions.containsKey(X_CATS_CONST)) {
            return;
        }
        Object raw = extensions.remove(X_CATS_CONST);
        if (extensions.isEmpty()) {
            schema.setExtensions(null);
        }
        if (schema.getConst() == null) {
            schema.setConst(NULL_CONST_SENTINEL.equals(raw) ? NullNode.getInstance() : raw);
        }
    }
}
