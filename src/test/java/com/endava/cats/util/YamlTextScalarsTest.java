package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@QuarkusTest
class YamlTextScalarsTest {
    private static final String OPENAPI_3 = """
            openapi: %s
            info: {title: words, version: 1.0.0}
            paths:
              /items:
                post:
                  deprecated: yes
                  parameters:
                    - {name: verbose, in: query, required: yes, schema: {type: string, enum: [yes, no]}}
                  requestBody:
                    content:
                      application/json:
                        schema:
                          $ref: '#/components/schemas/Item'
                  responses: {'200': {description: ok}}
            components:
              schemas:
                Item:
                  type: object
                  required: [mode, on]
                  properties:
                    mode: {type: string, enum: [OFF, ON]}
                    start: {type: string, enum: [4:00, 12:30], default: 4:00}
                    active: {type: boolean, default: yes}
                    on: {type: string, example: no}
            """;
    private static final String SWAGGER_2 = """
            swagger: "2.0"
            info: {title: words, version: 1.0.0}
            paths:
              /items:
                post:
                  consumes: [application/json]
                  parameters:
                    - {name: verbose, in: query, required: yes, type: string, enum: [yes, no]}
                    - {name: body, in: body, schema: {$ref: '#/definitions/Item'}}
                  responses: {'200': {description: ok}}
            definitions:
              Item:
                type: object
                required: [mode, on]
                properties:
                  mode: {type: string, enum: [OFF, ON]}
                  start: {type: string, enum: ['yes', off], default: 'yes'}
                  active: {type: boolean, default: yes}
                  on: {type: string, example: no}
            """;

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{a: 1}|{a: 1}",
            "type: string, enum: [OFF, ON]|type: string, enum: [\"OFF\", \"ON\"]",
            "enum: [no, maybe]|enum: [\"no\", maybe]",
            "type: [string, 'null'], enum: [no, null]|type: [string, 'null'], enum: [\"no\", null]",
            "type: string, enum: [true, false, 10, 1.5]|type: string, enum: [true, false, 10, 1.5]",
            "type: string, enum: ['OFF', \"ON\"]|type: string, enum: ['OFF', \"ON\"]",
            "type: string, enum: [12:30, 1:02:03.5]|type: string, enum: [\"12:30\", \"1:02:03.5\"]",
            "type: string, default: no|type: string, default: \"no\"",
            "type: boolean, default: no|type: boolean, default: no",
            "type: boolean, enum: [yes]|type: boolean, enum: [yes]",
            "default: no|default: no",
            "required: yes|required: yes",
            "required: [on, id], properties: {on: {type: string}, id: {nullable: yes}}|required: [\"on\", id], properties: {\"on\": {type: string}, id: {nullable: yes}}",
            "description: turn it on, enum: [off]|description: turn it on, enum: [\"off\"]"
    })
    void shouldQuoteOnlyTextInTextPositions(String schema, String expected) {
        Assertions.assertThat(YamlTextScalars.quote("schema: {" + schema + "}")).isEqualTo("schema: {" + expected + "}");
    }

    @Test
    void shouldKeepPositionsAfterEmojisCommentsAndWindowsLineEnds() {
        String contents = "# \uD83D\uDE80 on\r\ntitle: \uD83D\uDE80\r\nenum:\r\n  - OFF # off\r\n  - \"\uD83D\uDE80\"\r\n  - ON\r\n";

        Assertions.assertThat(YamlTextScalars.quote(contents))
                .isEqualTo("# \uD83D\uDE80 on\r\ntitle: \uD83D\uDE80\r\nenum:\r\n  - \"OFF\" # off\r\n  - \"\uD83D\uDE80\"\r\n  - \"ON\"\r\n");
    }

    @Test
    void shouldQuoteAliasedValuesOnceAndSupportCycles() {
        Assertions.assertThat(YamlTextScalars.quote("a: &a {enum: &e [ON], self: *a}\nb: {enum: *e}\n"))
                .isEqualTo("a: &a {enum: &e [\"ON\"], self: *a}\nb: {enum: *e}\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"enum\": [\"ON\"]}", "enum: [ON", "enum:\n\t- ON\n", "", "just text\non\n"})
    void shouldReturnJsonInvalidAndEmptyContentsUnchanged(String contents) {
        Assertions.assertThat(YamlTextScalars.quote(contents)).isEqualTo(contents);
    }

    @Test
    void shouldAcceptNull() {
        Assertions.assertThat(YamlTextScalars.quote(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0.3", "3.1.0", "2.0"})
    void shouldReadTextAsDeclaredFromFileAndContents(String version) throws IOException {
        String contents = "2.0".equals(version) ? SWAGGER_2 : OPENAPI_3.formatted(version);
        Path contract = Files.writeString(directory.resolve("contract.yaml"), contents);

        String[] starts = "2.0".equals(version) ? new String[]{"yes", "off"} : new String[]{"4:00", "12:30"};

        assertReadAsDeclared(OpenApiUtils.readOpenApi(contract.toString()), starts);
        assertReadAsDeclared(OpenApiUtils.readOpenApiFromContents(contents), starts);
    }

    @Test
    void shouldStillResolveOtherFilesOfSwagger2Contracts() throws IOException {
        Files.writeString(directory.resolve("item.yaml"), "Item: {type: object, properties: {id: {type: integer}}}\n");
        Path contract = Files.writeString(directory.resolve("contract.yaml"),
                SWAGGER_2.replace("'#/definitions/Item'", "'item.yaml#/Item'"));

        OpenAPI openAPI = OpenApiUtils.readOpenApi(contract.toString());

        Assertions.assertThat(openAPI.getComponents().getSchemas().values())
                .anySatisfy(schema -> Assertions.assertThat(schema.getProperties()).containsOnlyKeys("id"));
    }

    private static void assertReadAsDeclared(OpenAPI openAPI, String... starts) {
        Operation post = openAPI.getPaths().get("/items").getPost();
        Assertions.assertThat(post.getParameters().getFirst().getRequired()).isTrue();
        Assertions.assertThat(enumOf(post.getParameters().getFirst().getSchema())).containsExactly("yes", "no");
        Schema<?> item = openAPI.getComponents().getSchemas().get("Item");
        Map<String, Schema> properties = item.getProperties();
        Assertions.assertThat(item.getRequired()).containsExactlyInAnyOrder("mode", "on");
        Assertions.assertThat(properties).containsOnlyKeys("mode", "start", "active", "on");
        Assertions.assertThat(enumOf(properties.get("mode"))).containsExactly("OFF", "ON");
        Assertions.assertThat(enumOf(properties.get("start"))).containsExactly((Object[]) starts);
        Assertions.assertThat(properties.get("start").getDefault()).isEqualTo(starts[0]);
        Assertions.assertThat(properties.get("active").getDefault()).isEqualTo(true);
        Assertions.assertThat(properties.get("on").getExample()).isEqualTo("no");
    }

    private static List<Object> enumOf(Schema<?> schema) {
        return List.copyOf(schema.getEnum());
    }
}
