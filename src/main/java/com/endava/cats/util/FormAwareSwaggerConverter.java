package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.models.Operation;
import io.swagger.models.Path;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.Parameter;
import io.swagger.models.parameters.RefParameter;
import io.swagger.models.parameters.SerializableParameter;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.converter.SwaggerConverter;
import io.swagger.v3.parser.core.models.AuthorizationValue;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

final class FormAwareSwaggerConverter extends SwaggerConverter {
    private static final String FORM_URLENCODED = "application/x-www-form-urlencoded";

    static {
        DeserializationUtils.getOptions().setMaxYamlCodePoints(OpenApiUtils.MAX_YAML_CODE_POINTS);
    }

    @Override
    public SwaggerParseResult readLocation(String url, List<AuthorizationValue> auth, ParseOptions options) {
        String contents = readLocalContents(url);
        if (canReadWithoutLocation(contents)) {
            return readContents(contents, auth, options);
        }
        SwaggerParseResult result = super.readLocation(url, auth, options);
        if (result != null && result.getOpenAPI() != null && contents != null) {
            restoreAllOfRequired(contents, result);
        }
        return result;
    }

    private static String readLocalContents(String url) {
        if (url == null || url.startsWith("http")) {
            return null;
        }
        try {
            return Files.readString(Paths.get(url), StandardCharsets.UTF_8);
        } catch (IOException _) {
            return null;
        }
    }

    /**
     * The converter reads the file again by itself, so quoted text only reaches it through the contents. Relative
     * references need the location, so contracts split across files are still read from it.
     */
    private static boolean canReadWithoutLocation(String contents) {
        try {
            return contents != null && !YamlTextScalars.quote(contents).equals(contents)
                    && !OpenApiUtils.hasExternalRef(OpenApiUtils.parseJsonOrYamlTree(contents));
        } catch (IOException _) {
            return false;
        }
    }

    @Override
    public SwaggerParseResult readContents(String swaggerAsString, List<AuthorizationValue> auth, ParseOptions options) {
        SwaggerParseResult result = super.readContents(YamlTextScalars.quote(swaggerAsString), auth, options);
        if (result != null && result.getOpenAPI() != null && swaggerAsString != null) {
            restoreAllOfRequired(swaggerAsString, result);
        }
        return result;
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
            if (defNode != null && defNode.has("allOf") && defNode.has("required") && defNode.get("required").isArray()) {
                mergeRequiredIntoSchema(schemas.get(entry.getKey()), defNode.get("required"));
            }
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
