package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.swagger.models.Operation;
import io.swagger.models.Path;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.Parameter;
import io.swagger.models.parameters.RefParameter;
import io.swagger.models.parameters.SerializableParameter;
import io.swagger.parser.SwaggerParser;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.converter.SwaggerConverter;
import io.swagger.v3.parser.core.models.AuthorizationValue;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import io.swagger.v3.parser.util.OpenAPIDeserializer;
import io.swagger.v3.parser.util.ResolverFully;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class FormAwareSwaggerConverter extends SwaggerConverter {
    private static final String FORM_URLENCODED = "application/x-www-form-urlencoded";

    static {
        DeserializationUtils.getOptions().setMaxYamlCodePoints(OpenApiUtils.MAX_YAML_CODE_POINTS);
    }

    @Override
    public SwaggerParseResult readLocation(String url, List<AuthorizationValue> auth, ParseOptions options) {
        String contents = readLocalContents(url);
        if (contents != null) {
            return readLocalLocation(contents, url, auth, options);
        }
        return flatten(super.readLocation(url, auth, withoutFlattening(options)), auth, options);
    }

    private SwaggerParseResult readLocalLocation(String contents, String url, List<AuthorizationValue> auth, ParseOptions options) {
        String prepared = Yaml12OpenApiParser.normalizeSwagger2MismatchedStructures(YamlTextScalars.quote(contents));
        SwaggerDeserializationResult parsed = new SwaggerParser().readWithInfo(prepared, false);
        if (parsed != null && parsed.getSwagger() != null && "2.0".equals(parsed.getSwagger().getSwagger())
                && options != null && options.isResolve()) {
            try {
                parsed.setSwagger(Yaml12Swagger2Resolver.resolve(parsed.getSwagger(), convert(auth), url));
            } catch (RuntimeException e) {
                parsed.message(e.getMessage());
            }
        }
        return finalizeConverted(convert(parsed), prepared, auth, options);
    }

    private static String readLocalContents(String url) {
        if (url == null || url.startsWith("http")) {
            return null;
        }
        try {
            var path = url.startsWith("file:") ? Paths.get(URI.create(url)) : Paths.get(url);
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException | IllegalArgumentException _) {
            return null;
        }
    }

    @Override
    public SwaggerParseResult readContents(String swaggerAsString, List<AuthorizationValue> auth, ParseOptions options) {
        String prepared = Yaml12OpenApiParser.normalizeSwagger2MismatchedStructures(YamlTextScalars.quote(swaggerAsString));
        SwaggerParseResult converted = super.readContents(prepared, auth, withoutFlattening(options));
        return finalizeConverted(converted, prepared, auth, options);
    }

    private static SwaggerParseResult finalizeConverted(SwaggerParseResult converted, String rawContent,
                                                        List<AuthorizationValue> auth, ParseOptions options) {
        if (converted != null && converted.getOpenAPI() != null && options != null && options.isResolveFully()) {
            new ResolverFully(options).resolveFully(converted.getOpenAPI());
        }
        SwaggerParseResult result = flatten(converted, auth, options);
        if (result != null && result.getOpenAPI() != null && rawContent != null) {
            restoreAllOfRequired(rawContent, result);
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
        return converted.messages(Stream.of(converted.getMessages(), flattened.getMessages())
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
        return super.convert(parseResult);
    }

    private static void restoreAllOfRequired(String rawContent, SwaggerParseResult result) {
        if (result.getOpenAPI().getComponents() == null || result.getOpenAPI().getComponents().getSchemas() == null) {
            return;
        }
        JsonNode definitions = parseDefinitionsNode(rawContent);
        if (definitions == null || !definitions.isObject()) {
            return;
        }
        Map<String, Schema> schemas = result.getOpenAPI().getComponents().getSchemas();
        for (Map.Entry<String, JsonNode> entry : definitions.properties()) {
            JsonNode defNode = entry.getValue();
            Schema<?> targetSchema = schemas.get(entry.getKey());
            if (defNode != null && defNode.has("allOf") && defNode.has("required") && defNode.get("required").isArray()) {
                mergeRequiredIntoSchema(targetSchema, defNode.get("required"));
            }
            if (defNode != null && targetSchema != null) {
                restoreMissingIntegerEnums(defNode, targetSchema);
            }
        }
    }

    private static void restoreMissingIntegerEnums(JsonNode rawSchemaNode, Schema<?> convertedSchema) {
        if (rawSchemaNode == null || !rawSchemaNode.isObject() || convertedSchema == null) {
            return;
        }
        restoreIntegerEnumOnNode(rawSchemaNode, convertedSchema);
        restoreHybridMapProperties(rawSchemaNode, convertedSchema);
        JsonNode rawProps = rawSchemaNode.get("properties");
        if (rawProps != null && rawProps.isObject() && convertedSchema.getProperties() != null) {
            rawProps.properties().forEach(prop ->
                    restoreMissingIntegerEnums(prop.getValue(), convertedSchema.getProperties().get(prop.getKey())));
        }
        restoreMissingIntegerEnums(rawSchemaNode.get("items"), convertedSchema.getItems());
        if (convertedSchema.getAdditionalProperties() instanceof Schema<?> additionalSchema) {
            restoreMissingIntegerEnums(rawSchemaNode.get("additionalProperties"), additionalSchema);
        }
        JsonNode rawAllOf = rawSchemaNode.get("allOf");
        if (rawAllOf != null && rawAllOf.isArray() && convertedSchema.getAllOf() != null) {
            int count = Math.min(rawAllOf.size(), convertedSchema.getAllOf().size());
            for (int i = 0; i < count; i++) {
                restoreMissingIntegerEnums(rawAllOf.get(i), convertedSchema.getAllOf().get(i));
            }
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

    private static JsonNode parseDefinitionsNode(String rawContent) {
        try {
            JsonNode root = OpenApiUtils.parseJsonOrYamlTree(rawContent);
            return root != null ? root.get("definitions") : null;
        } catch (IOException _) {
            return null;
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
                .filter(op -> hasOnlyNonFileFormData(op, pathParams, globalParams))
                .forEach(op -> op.setConsumes(new ArrayList<>(List.of(FORM_URLENCODED))));
    }

    private static boolean hasOnlyNonFileFormData(Operation op, List<Parameter> pathParams,
                                                  Map<String, Parameter> globalParams) {
        List<Parameter> opParams = Optional.ofNullable(op.getParameters()).orElseGet(Collections::emptyList);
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
