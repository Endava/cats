package com.endava.cats.util;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Revalidates Swagger 2 conversions without exposing internal Java model fields as OpenAPI keywords. */
final class Swagger2Validation {
    private static final Set<String> MODEL_FIELDS = Set.of("exampleSetFlag", "extensions", "jsonSchema", "types");
    private static final String MODEL_PACKAGE = OpenAPI.class.getPackageName();
    private static final ObjectMapper MAPPER = createMapper();

    private Swagger2Validation() {
    }

    static SwaggerParseResult reparse(SwaggerParseResult converted, ParseOptions options) {
        if (converted.getOpenAPI() == null) {
            return converted;
        }
        String source = serialize(converted.getOpenAPI()).toString();
        SwaggerParseResult parsed = new OpenAPIV3Parser().readContents(source, null, options);
        List<String> diagnostics = Stream.concat(messages(converted), messages(parsed)).distinct().toList();
        return parsed.messages(diagnostics);
    }

    static JsonNode serialize(OpenAPI model) {
        return MAPPER.valueToTree(model);
    }

    private static Stream<String> messages(SwaggerParseResult result) {
        return Optional.ofNullable(result.getMessages()).stream().flatMap(List::stream);
    }

    private static ObjectMapper createMapper() {
        SimpleModule module = new SimpleModule().setSerializerModifier(new BeanSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription bean,
                                                             List<BeanPropertyWriter> properties) {
                if (bean.getBeanClass().getPackageName().startsWith(MODEL_PACKAGE)) {
                    properties.removeIf(property -> MODEL_FIELDS.contains(property.getName()));
                }
                return properties;
            }
        });
        return Json.mapper().copy().registerModule(module);
    }
}
