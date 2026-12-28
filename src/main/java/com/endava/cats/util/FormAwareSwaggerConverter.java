package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.swagger.models.Model;
import io.swagger.models.ModelImpl;
import io.swagger.models.Path;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.Parameter;
import io.swagger.models.parameters.RefParameter;
import io.swagger.models.parameters.SerializableParameter;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.parser.util.RemoteUrl;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.parser.util.SwaggerDeserializer;
import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.parser.converter.SwaggerConverter;
import io.swagger.v3.parser.core.models.AuthorizationValue;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import io.swagger.v3.parser.util.OpenAPIDeserializer;
import io.swagger.v3.parser.util.ResolverFully;

import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class FormAwareSwaggerConverter extends SwaggerConverter {
    private static final String FORM_URLENCODED = "application/x-www-form-urlencoded";

    private final Swagger2EnumValues enumValues = new Swagger2EnumValues();

    static {
        DeserializationUtils.getOptions().setMaxYamlCodePoints(OpenApiUtils.MAX_YAML_CODE_POINTS);
    }

    @Override
    public SwaggerParseResult readLocation(String url, List<AuthorizationValue> auth, ParseOptions options) {
        String contents = readLocationContents(url, auth);
        if (contents != null) {
            return read(contents, url, auth, options);
        }
        return flatten(super.readLocation(url, auth, withoutFlattening(options)), auth, options);
    }

    private SwaggerParseResult read(String contents, String url, List<AuthorizationValue> auth, ParseOptions options) {
        JsonNode root = parseTree(contents, url);
        SwaggerDeserializationResult parsed = deserialize(root);
        if (parsed.getSwagger() != null && "2.0".equals(parsed.getSwagger().getSwagger()) && options != null && options.isResolve()) {
            try {
                parsed.setSwagger(Yaml12Swagger2Resolver.resolve(parsed.getSwagger(), convert(auth), url));
            } catch (RuntimeException e) {
                parsed.message(e.getMessage());
            }
        }
        return finalizeConverted(convert(parsed), root, auth, options);
    }

    private static SwaggerDeserializationResult deserialize(JsonNode root) {
        SwaggerDeserializationResult malformed = new SwaggerDeserializationResult().message("malformed or unreadable swagger supplied");
        if (root == null) {
            return malformed;
        }
        try {
            return new SwaggerDeserializer().deserialize(root);
        } catch (RuntimeException _) {
            return malformed;
        }
    }

    private static JsonNode parseTree(String contents, String url) {
        try {
            JsonNode root = DeserializationUtils.deserializeIntoTree(YamlTextScalars.quote(contents), url);
            return root != null && root.isObject() ? SchemaTreeNormalizer.normalizeSwagger2(root) : null;
        } catch (RuntimeException _) {
            return null;
        }
    }

    private String readLocationContents(String url, List<AuthorizationValue> auth) {
        if (url == null) {
            return null;
        }
        if (isRemoteHttpUrl(url)) {
            return readRemoteContents(url, auth);
        }
        try {
            var path = url.startsWith("file:") ? Paths.get(URI.create(url)) : Paths.get(url);
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException | IllegalArgumentException _) {
            return null;
        }
    }

    static boolean isRemoteHttpUrl(String url) {
        return url != null
                && (url.regionMatches(true, 0, "http://", 0, 7)
                        || url.regionMatches(true, 0, "https://", 0, 8));
    }

    private String readRemoteContents(String url, List<AuthorizationValue> auth) {
        try {
            return RemoteUrl.urlToString(url, convert(auth));
        } catch (Exception _) {
            return null;
        }
    }

    @Override
    public SwaggerParseResult readContents(String swaggerAsString, List<AuthorizationValue> auth, ParseOptions options) {
        return StringUtils.isBlank(swaggerAsString)
                ? super.readContents(swaggerAsString, auth, withoutFlattening(options))
                : read(swaggerAsString, null, auth, options);
    }

    private static SwaggerParseResult finalizeConverted(SwaggerParseResult converted, JsonNode root,
                                                        List<AuthorizationValue> auth, ParseOptions options) {
        if (converted != null && converted.getOpenAPI() != null && options != null && options.isResolveFully()) {
            new ResolverFully(options).resolveFully(converted.getOpenAPI());
        }
        SwaggerParseResult result = flatten(converted, auth, options);
        if (result != null && result.getOpenAPI() != null) {
            restoreAllOfRequired(root, result);
        }
        return result;
    }

    private static ParseOptions withoutFlattening(ParseOptions options) {
        if (options == null) {
            return null;
        }
        ParseOptions conversion = new ParseOptions();
        conversion.setResolve(options.isResolve());
        conversion.setResolveFully(options.isResolveFully());
        conversion.setResolveCombinators(options.isResolveCombinators());
        return conversion;
    }

    /**
     * The library flattens by writing the converted contract as YAML and reading it again, which turns text such as
     * {@code 12:30} into a number. Reading it here keeps the text. Like in the library, a failure keeps the converted contract.
     */
    private static SwaggerParseResult flatten(SwaggerParseResult converted, List<AuthorizationValue> auth, ParseOptions options) {
        if (converted == null || converted.getOpenAPI() == null || options == null || !options.isFlatten()) {
            return converted;
        }
        try {
            return merge(converted, new Yaml12OpenApiParser().readContents(Yaml.pretty(converted.getOpenAPI()), auth, options));
        } catch (RuntimeException _) {
            return converted;
        }
    }

    private static SwaggerParseResult merge(SwaggerParseResult converted, SwaggerParseResult flattened) {
        converted.setOpenAPI(flattened.getOpenAPI());
        return withMessages(converted, flattened.getMessages());
    }

    private static SwaggerParseResult withMessages(SwaggerParseResult result, List<String> added) {
        return result.messages(Stream.of(result.getMessages(), added)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new)));
    }

    @Override
    public SwaggerParseResult convert(SwaggerDeserializationResult parseResult) {
        if (parseResult != null && parseResult.getSwagger() != null) {
            defaultPlainFormDataConsumes(parseResult.getSwagger());
        }
        SwaggerParseResult converted = super.convert(parseResult);
        return enumValues.messages().isEmpty() ? converted : withMessages(converted, enumValues.messages());
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public Schema convert(Model model) {
        if (!(model instanceof ModelImpl declared) || !Swagger2EnumValues.needsConversion(declared.getType(), declared.getEnum())) {
            return super.convert(model);
        }
        List<String> values = declared.getEnum();
        declared.setEnum(null);
        try {
            Schema converted = super.convert(model);
            converted.setEnum(enumValues.convert(declared.getType(), values));
            return converted;
        } finally {
            declared.setEnum(values);
        }
    }

    /** The fully qualified type is needed because the parameters of both versions have the same name. */
    @Override
    @SuppressWarnings("unchecked")
    public io.swagger.v3.oas.models.parameters.Parameter convert(Parameter parameter) {
        if (!(parameter instanceof SerializableParameter declared) || !Swagger2EnumValues.needsConversion(declared.getType(), declared.getEnum())) {
            return super.convert(parameter);
        }
        List<String> values = declared.getEnum();
        declared.setEnum(null);
        try {
            var converted = super.convert(parameter);
            List<Object> typedValues = enumValues.convert(declared.getType(), values);
            if (converted.getSchema() != null && typedValues != null) {
                converted.getSchema().setEnum(typedValues.stream().filter(Objects::nonNull).collect(Collectors.toCollection(ArrayList::new)));
            }
            return converted;
        } finally {
            declared.setEnum(values);
        }
    }

    private static void restoreAllOfRequired(JsonNode root, SwaggerParseResult result) {
        OpenAPI openAPI = result.getOpenAPI();
        restoreDefinitionsSchemas(root.get("definitions"), openAPI);
        restoreGlobalParameterSchemas(root.get("parameters"), openAPI);
        restorePathParameterSchemas(root.get("paths"), openAPI);
    }

    private static void restoreDefinitionsSchemas(JsonNode definitions, OpenAPI openAPI) {
        if (definitions == null || !definitions.isObject()
                || openAPI.getComponents() == null || openAPI.getComponents().getSchemas() == null) {
            return;
        }
        Map<String, Schema> schemas = openAPI.getComponents().getSchemas();
        for (Map.Entry<String, JsonNode> entry : definitions.properties()) {
            JsonNode defNode = entry.getValue();
            Schema<?> targetSchema = schemas.get(entry.getKey());
            if (defNode != null && defNode.has("allOf") && defNode.has("required") && defNode.get("required").isArray()) {
                mergeRequiredIntoSchema(targetSchema, defNode.get("required"));
            }
            if (defNode != null && targetSchema != null) {
                restoreDroppedKeywords(defNode, targetSchema, openAPI);
            }
        }
    }

    private static void restoreGlobalParameterSchemas(JsonNode rawParameters, OpenAPI openAPI) {
        if (rawParameters == null || !rawParameters.isObject() || openAPI.getComponents() == null) {
            return;
        }
        for (Map.Entry<String, JsonNode> entry : rawParameters.properties()) {
            JsonNode paramNode = entry.getValue();
            if ("body".equals(paramNode.path("in").asText(null)) && openAPI.getComponents().getRequestBodies() != null) {
                restoreRequestBodySchema(paramNode.get("schema"), openAPI.getComponents().getRequestBodies().get(entry.getKey()), openAPI);
            } else if (openAPI.getComponents().getParameters() != null) {
                var param = openAPI.getComponents().getParameters().get(entry.getKey());
                if (param != null) {
                    restoreDroppedKeywords(paramNode, param.getSchema(), openAPI);
                }
            }
        }
    }

    private static void restorePathParameterSchemas(JsonNode rawPaths, OpenAPI openAPI) {
        if (rawPaths == null || !rawPaths.isObject() || openAPI.getPaths() == null) {
            return;
        }
        for (Map.Entry<String, JsonNode> pathEntry : rawPaths.properties()) {
            PathItem pathItem = openAPI.getPaths().get(pathEntry.getKey());
            JsonNode rawPathNode = pathEntry.getValue();
            if (pathItem == null || rawPathNode == null || !rawPathNode.isObject()) {
                continue;
            }
            if (rawPathNode.get("parameters") instanceof ArrayNode pathParams && pathItem.getParameters() != null) {
                for (var param : pathItem.getParameters()) {
                    restoreMatchingNonBodyParam(pathParams, new NonBodyParam(param.getName(), param.getIn(), param.getSchema()), openAPI);
                }
            }
            pathItem.readOperationsMap().forEach((method, operation) -> {
                JsonNode rawOp = rawPathNode.get(method.name().toLowerCase(Locale.ROOT));
                if (rawOp != null && rawOp.get("parameters") instanceof ArrayNode rawParams) {
                    restoreOperationParameterSchemas(rawParams, operation, openAPI);
                }
            });
        }
    }

    private record NonBodyParam(String name, String in, Schema<?> schema) {
    }

    private static void restoreOperationParameterSchemas(ArrayNode rawParams, Operation operation, OpenAPI openAPI) {
        for (JsonNode rawParam : rawParams) {
            if ("body".equals(rawParam.path("in").asText(null))) {
                restoreRequestBodySchema(rawParam.get("schema"), operation.getRequestBody(), openAPI);
            }
        }
        if (operation.getParameters() != null) {
            for (var param : operation.getParameters()) {
                restoreMatchingNonBodyParam(rawParams, new NonBodyParam(param.getName(), param.getIn(), param.getSchema()), openAPI);
            }
        }
    }

    private static void restoreMatchingNonBodyParam(ArrayNode rawParams, NonBodyParam target, OpenAPI openAPI) {
        if (target.name() == null || target.in() == null || target.schema() == null) {
            return;
        }
        for (JsonNode rawParam : rawParams) {
            if (target.name().equals(rawParam.path("name").asText(null)) && target.in().equals(rawParam.path("in").asText(null))) {
                restoreDroppedKeywords(rawParam, target.schema(), openAPI);
            }
        }
    }

    private static void restoreRequestBodySchema(JsonNode rawSchema, RequestBody requestBody, OpenAPI openAPI) {
        if (rawSchema == null || !rawSchema.isObject() || requestBody == null) {
            return;
        }
        RequestBody resolvedBody = requestBody;
        if (requestBody.get$ref() != null && openAPI.getComponents() != null && openAPI.getComponents().getRequestBodies() != null) {
            resolvedBody = openAPI.getComponents().getRequestBodies().get(CatsModelUtils.getSimpleRef(requestBody.get$ref()));
        }
        if (resolvedBody == null || resolvedBody.getContent() == null) {
            return;
        }
        resolvedBody.getContent().values().forEach(mediaType ->
                restoreDroppedKeywords(rawSchema, mediaType.getSchema(), openAPI));
    }

    private static Schema<?> resolveConvertedSchema(Schema<?> schema, OpenAPI openAPI) {
        if (schema == null || schema.get$ref() == null
                || openAPI.getComponents() == null || openAPI.getComponents().getSchemas() == null) {
            return schema;
        }
        Schema<?> target = openAPI.getComponents().getSchemas().get(CatsModelUtils.getSimpleRef(schema.get$ref()));
        return target != null ? target : schema;
    }

    /**
     * Follows the contract and the converted schema together. Inline objects might have been moved to the components of the converted
     * contract, unlike the ones which are already references in the original one.
     */
    private static void restoreDroppedKeywords(JsonNode rawSchemaNode, Schema<?> converted, OpenAPI openAPI) {
        if (rawSchemaNode == null || !rawSchemaNode.isObject() || rawSchemaNode.has("$ref") || converted == null) {
            return;
        }
        Schema<?> convertedSchema = resolveConvertedSchema(converted, openAPI);
        restoreIntegerEnumOnNode(rawSchemaNode, convertedSchema);
        restorePropertyLimits(rawSchemaNode, convertedSchema);
        restoreHybridMapProperties(rawSchemaNode, convertedSchema);
        if (rawSchemaNode.get("properties") instanceof ObjectNode rawProps && convertedSchema.getProperties() != null) {
            rawProps.properties().forEach(prop ->
                    restoreDroppedKeywords(prop.getValue(), convertedSchema.getProperties().get(prop.getKey()), openAPI));
        }
        restoreDroppedKeywords(rawSchemaNode.get("items"), convertedSchema.getItems(), openAPI);
        if (convertedSchema.getAdditionalProperties() instanceof Schema<?> additionalSchema) {
            restoreDroppedKeywords(rawSchemaNode.get("additionalProperties"), additionalSchema, openAPI);
        }
        if (rawSchemaNode.get("allOf") instanceof ArrayNode rawAllOf && convertedSchema.getAllOf() != null) {
            int count = Math.min(rawAllOf.size(), convertedSchema.getAllOf().size());
            for (int i = 0; i < count; i++) {
                restoreDroppedKeywords(rawAllOf.get(i), convertedSchema.getAllOf().get(i), openAPI);
            }
        }
    }

    private static void restorePropertyLimits(JsonNode rawSchemaNode, Schema<?> convertedSchema) {
        if (rawSchemaNode.path("minProperties").isInt() && convertedSchema.getMinProperties() == null) {
            convertedSchema.setMinProperties(rawSchemaNode.get("minProperties").intValue());
        }
        if (rawSchemaNode.path("maxProperties").isInt() && convertedSchema.getMaxProperties() == null) {
            convertedSchema.setMaxProperties(rawSchemaNode.get("maxProperties").intValue());
        }
    }

    @SuppressWarnings("rawtypes")
    private static void restoreHybridMapProperties(JsonNode rawSchemaNode, Schema<?> convertedSchema) {
        if (convertedSchema.getAdditionalProperties() == null
                || !CatsUtil.isEmpty(convertedSchema.getProperties())
                || !(rawSchemaNode.get("properties") instanceof ObjectNode rawProps)
                || rawProps.isEmpty()) {
            return;
        }
        ObjectNode normalized = rewriteSwagger2SchemaForOas3((ObjectNode) rawSchemaNode.deepCopy());
        Schema<?> parsed = new OpenAPIDeserializer().getSchema(normalized, "", new OpenAPIDeserializer.ParseResult());
        if (parsed == null || CatsUtil.isEmpty(parsed.getProperties())) {
            return;
        }
        convertedSchema.setProperties((Map<String, Schema>) parsed.getProperties());
        if (!CatsUtil.isEmpty(parsed.getRequired()) && CatsUtil.isEmpty(convertedSchema.getRequired())) {
            convertedSchema.setRequired(new ArrayList<>(parsed.getRequired()));
        }
        if (convertedSchema.getDiscriminator() == null && rawSchemaNode.path("discriminator").isTextual()) {
            convertedSchema.setDiscriminator(new Discriminator().propertyName(rawSchemaNode.get("discriminator").asText()));
        }
    }

    private static ObjectNode rewriteSwagger2SchemaForOas3(ObjectNode schemaNode) {
        rewriteSwagger2NodeForOas3(schemaNode);
        return schemaNode;
    }

    private static void rewriteSwagger2NodeForOas3(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            if (obj.has("discriminator") && obj.get("discriminator").isTextual()) {
                obj.remove("discriminator");
            }
            JsonNode refNode = obj.get("$ref");
            if (refNode != null && refNode.isTextual() && refNode.asText().startsWith("#/definitions/")) {
                obj.set("$ref", TextNode.valueOf("#/components/schemas/" + refNode.asText().substring("#/definitions/".length())));
            }
            obj.properties().forEach(entry -> rewriteSwagger2NodeForOas3(entry.getValue()));
        } else if (node instanceof ArrayNode array) {
            array.forEach(FormAwareSwaggerConverter::rewriteSwagger2NodeForOas3);
        }
    }

    @SuppressWarnings("unchecked")
    private static void restoreIntegerEnumOnNode(JsonNode rawSchemaNode, Schema<?> convertedSchema) {
        if (!"integer".equals(rawSchemaNode.path("type").asText(null))
                || !rawSchemaNode.path("enum").isArray()
                || !CatsUtil.isEmpty(convertedSchema.getEnum())) {
            return;
        }
        List<Object> restored = new ArrayList<>();
        for (JsonNode enumNode : rawSchemaNode.get("enum")) {
            if (enumNode.isIntegralNumber()) {
                restored.add(enumNode.numberValue());
            }
        }
        if (!restored.isEmpty()) {
            ((Schema<Object>) convertedSchema).setEnum(restored);
        }
    }

    private static void mergeRequiredIntoSchema(Schema<?> schema, JsonNode requiredArray) {
        if (schema == null) {
            return;
        }
        for (JsonNode reqNode : requiredArray) {
            String reqName = reqNode.asText(null);
            if (reqName != null) {
                schema.addRequiredItem(reqName);
            }
        }
    }

    private static void defaultPlainFormDataConsumes(Swagger swagger) {
        if (!CatsUtil.isEmpty(swagger.getConsumes()) || swagger.getPaths() == null) {
            return;
        }
        Map<String, Parameter> globalParams =
                Optional.ofNullable(swagger.getParameters()).orElseGet(Collections::emptyMap);
        swagger.getPaths().values().stream()
                .filter(Objects::nonNull)
                .forEach(path -> applyDefaultFormConsumes(path, globalParams));
    }

    private static void applyDefaultFormConsumes(Path path, Map<String, Parameter> globalParams) {
        List<Parameter> pathParams = Optional.ofNullable(path.getParameters()).orElseGet(Collections::emptyList);
        Optional.ofNullable(path.getOperations()).orElseGet(Collections::emptyList).stream()
                .filter(op -> op != null && CatsUtil.isEmpty(op.getConsumes()))
                .filter(op -> hasOnlyNonFileFormData(op.getParameters(), pathParams, globalParams))
                .forEach(op -> op.setConsumes(new ArrayList<>(List.of(FORM_URLENCODED))));
    }

    private static boolean hasOnlyNonFileFormData(List<Parameter> rawOpParams, List<Parameter> pathParams,
                                                  Map<String, Parameter> globalParams) {
        List<Parameter> opParams = Optional.ofNullable(rawOpParams).orElseGet(Collections::emptyList);
        List<Parameter> formParams = Stream.concat(pathParams.stream(), opParams.stream())
                .filter(Objects::nonNull)
                .map(param -> resolveV2Parameter(param, globalParams))
                .filter(param -> param != null && "formData".equals(param.getIn()))
                .toList();
        return !formParams.isEmpty() && formParams.stream().noneMatch(FormAwareSwaggerConverter::isFileParameter);
    }

    private static Parameter resolveV2Parameter(Parameter param, Map<String, Parameter> globalParams) {
        return param instanceof RefParameter ref ? globalParams.get(ref.getSimpleRef()) : param;
    }

    private static boolean isFileParameter(Parameter param) {
        return param instanceof SerializableParameter serializable && "file".equalsIgnoreCase(serializable.getType());
    }
}
