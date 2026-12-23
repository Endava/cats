package com.endava.cats.util;

import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.AuthorizationValue;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

import java.util.List;

/**
 * Reads OpenAPI 3.x contracts keeping text such as {@code OFF} or {@code no} as declared.
 */
final class Yaml12OpenApiParser extends OpenAPIV3Parser {

    @Override
    public SwaggerParseResult readContents(String contents, List<AuthorizationValue> auth, ParseOptions options, String location) {
        return super.readContents(YamlTextScalars.quote(contents), auth, options, location);
    }
}
