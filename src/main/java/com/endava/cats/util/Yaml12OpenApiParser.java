package com.endava.cats.util;

import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.AuthorizationValue;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import io.swagger.v3.parser.util.DeserializationUtils;

import java.util.List;

/**
 * Reads OpenAPI 3.x contracts, including the files they reference, keeping text such as {@code OFF} or {@code no} as declared and
 * the schema keywords described by {@link SchemaTreeNormalizer}.
 */
final class Yaml12OpenApiParser extends OpenAPIV3Parser {

    static {
        DeserializationUtils.getOptions().setMaxYamlCodePoints(OpenApiUtils.MAX_YAML_CODE_POINTS);
        DeserializationUtils.getOptions().setYamlPreprocessor(YamlTextScalars::quote);
        DeserializationUtils.getOptions().setNodePreprocessor(SchemaTreeNormalizer::normalizeOpenApi30);
    }

    @Override
    public SwaggerParseResult readContents(String contents, List<AuthorizationValue> auth, ParseOptions options, String location) {
        SwaggerParseResult result = super.readContents(contents, auth, options, location);
        if (result != null && result.getOpenAPI() != null) {
            SchemaTreeNormalizer.restoreKeywords(result.getOpenAPI());
        }
        return result;
    }
}
