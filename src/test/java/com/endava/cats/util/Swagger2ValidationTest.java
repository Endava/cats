package com.endava.cats.util;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class Swagger2ValidationTest {

    @Test
    void shouldReturnUnchangedResultWhenConvertedOpenApiIsNull() {
        SwaggerParseResult empty = new SwaggerParseResult();
        empty.setMessages(List.of("parse error"));

        SwaggerParseResult reparsed = Swagger2Validation.reparse(empty, new ParseOptions());
        Assertions.assertThat(reparsed).isSameAs(empty);
    }

    @Test
    void shouldStripInternalModelFieldsOnSerializeAndDeduplicateReparseMessages() {
        Schema<Object> schema = new Schema<>();
        schema.setType("string");
        schema.setExample("hello");
        schema.setTypes(Set.of("string"));
        schema.setExtensions(Map.of("x-custom", "kept"));

        OpenAPI api = new OpenAPI()
                .openapi("3.0.1")
                .info(new Info().title("Demo").version("1.0"))
                .components(new Components().schemas(Map.of("Item", schema)))
                .paths(new Paths().addPathItem("/items", new PathItem()
                        .get(new Operation().responses(new ApiResponses()
                                .addApiResponse("200", new ApiResponse().description("ok"))))));

        JsonNode tree = Swagger2Validation.serialize(api);
        JsonNode itemNode = tree.path("components").path("schemas").path("Item");
        Assertions.assertThat(itemNode.has("exampleSetFlag")).isFalse();
        Assertions.assertThat(itemNode.has("extensions")).isFalse();
        Assertions.assertThat(itemNode.has("jsonSchema")).isFalse();
        Assertions.assertThat(itemNode.has("types")).isFalse();
        Assertions.assertThat(itemNode.path("type").asText()).isEqualTo("string");

        SwaggerParseResult converted = new SwaggerParseResult();
        converted.setOpenAPI(api);
        converted.setMessages(List.of("dup-warning", "dup-warning"));

        SwaggerParseResult reparsed = Swagger2Validation.reparse(converted, new ParseOptions());
        Assertions.assertThat(reparsed.getOpenAPI()).isNotNull();
        Assertions.assertThat(reparsed.getMessages()).containsOnlyOnce("dup-warning");
    }
}
