package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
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
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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
            "type: string, x-example: 18:20:00|type: string, x-example: \"18:20:00\"",
            "type: boolean, default: no|type: boolean, default: no",
            "type: boolean, enum: [yes]|type: boolean, enum: [yes]",
            "default: no|default: no",
            "required: yes|required: yes",
            "required: [on, id], properties: {on: {type: string}, id: {nullable: yes}}|required: [\"on\", id], properties: {\"on\": {type: string}, id: {nullable: yes}}",
            "description: turn it on, enum: [off]|description: turn it on, enum: [\"off\"]",
            "discriminator: {propertyName: on, mapping: {NO: a, SE: b, 'OFF': c}}|discriminator: {propertyName: on, mapping: {\"NO\": a, SE: b, 'OFF': c}}",
            "mapping: {NO: a}|mapping: {NO: a}",
            "name: on, in: query, required: yes|name: \"on\", in: query, required: yes",
            "in: path, name: 'on'|in: path, name: 'on'",
            "name: true, in: query|name: true, in: query",
            "name: on, description: not a parameter|name: on, description: not a parameter"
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
    void shouldQuoteTextOfContractsWithManyAliasesAndDeepNesting() {
        String aliases = "a: &a {enum: [ON]}\n" + IntStream.range(0, 200).mapToObj("k%d: *a\n"::formatted).collect(Collectors.joining());
        String nested = "{x: ".repeat(120) + "{enum: [ON]}" + "}".repeat(120);

        Assertions.assertThat(YamlTextScalars.quote(aliases)).isEqualTo(aliases.replace("[ON]", "[\"ON\"]"));
        Assertions.assertThat(YamlTextScalars.quote("root: " + nested)).isEqualTo("root: " + nested.replace("[ON]", "[\"ON\"]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[12:30, 13:45]", "['12:30', '13:45']"})
    void shouldKeepTimesOfSwagger2Contracts(String times) throws IOException {
        String contents = SWAGGER_2.replace("['yes', off], default: 'yes'", times);
        Path contract = Files.writeString(directory.resolve("times.yaml"), contents);

        for (OpenAPI openAPI : List.of(OpenApiUtils.readOpenApi(contract.toString()), OpenApiUtils.readOpenApiFromContents(contents))) {
            Map<String, Schema> properties = openAPI.getComponents().getSchemas().get("Item").getProperties();
            Assertions.assertThat(enumOf(properties.get("start"))).containsExactly("12:30", "13:45");
        }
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

    @ParameterizedTest
    @ValueSource(strings = {
            "openapi: 3.0.3\ninfo: {title: t, version: '1'}\npaths:\n  /items/{on}:\n    get:\n      parameters:\n        - {name: on, in: path, required: true, schema: {type: string}}\n        - {name: no, in: query, schema: {type: string}}\n      responses: {'200': {description: ok}}\n",
            "swagger: '2.0'\ninfo: {title: t, version: '1'}\npaths:\n  /items/{on}:\n    get:\n      parameters:\n        - {name: on, in: path, required: true, type: string}\n        - {name: no, in: query, type: string}\n      responses: {'200': {description: ok}}\n"
    })
    void shouldKeepParameterNamesAsWritten(String contents) throws IOException {
        Path contract = Files.writeString(directory.resolve("parameters.yaml"), contents);

        for (OpenAPI openAPI : List.of(OpenApiUtils.readOpenApi(contract.toString()), OpenApiUtils.readOpenApiFromContents(contents))) {
            Assertions.assertThat(openAPI.getPaths().get("/items/{on}").getGet().getParameters())
                    .extracting(Parameter::getName).containsExactly("on", "no");
        }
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

    @Test
    void shouldPreserveConstKeywordOnOpenApi30SchemasWithoutTouchingPropertiesNamedConst() throws IOException {
        String spec = """
                openapi: 3.0.3
                info: {title: consts, version: 1.0.0}
                paths:
                  /tokens:
                    get:
                      parameters:
                        - name: user_types
                          in: query
                          schema:
                            type: array
                            items:
                              const: end_user
                      responses: {'200': {description: ok}}
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/TokenRequest'
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    TokenRequest:
                      type: object
                      required: [user_type, const]
                      example:
                        user_type: end_user
                        const: sample
                      properties:
                        user_type:
                          const: end_user
                        null_marker:
                          const: null
                        const:
                          type: string
                """;
        Path contract = Files.writeString(directory.resolve("const-30.yaml"), spec);

        for (OpenAPI openAPI : List.of(OpenApiUtils.readOpenApi(contract.toString()), OpenApiUtils.readOpenApiFromContents(spec))) {
            Schema<?> tokenReq = openAPI.getComponents().getSchemas().get("TokenRequest");
            Schema<?> userType = (Schema<?>) tokenReq.getProperties().get("user_type");
            Schema<?> nullMarker = (Schema<?>) tokenReq.getProperties().get("null_marker");
            Schema<?> constProp = (Schema<?>) tokenReq.getProperties().get("const");
            Assertions.assertThat(userType.getConst()).isEqualTo("end_user");
            Assertions.assertThat(userType.getExtensions()).isNull();
            Assertions.assertThat(nullMarker.getConst()).isNotNull();
            Assertions.assertThat(constProp.getConst()).isNull();
            Assertions.assertThat(constProp.getType()).isEqualTo("string");
            Assertions.assertThat(String.valueOf(tokenReq.getExample())).doesNotContain("x-cats-const");
            Schema<?> queryItems = openAPI.getPaths().get("/tokens").getGet().getParameters().getFirst().getSchema().getItems();
            Assertions.assertThat(queryItems.getConst()).isEqualTo("end_user");
        }
    }

    @Test
    void shouldNormalizeJsonSchemaArrayTypesInOpenApi30WithoutMutatingExamples() throws IOException {
        String spec = """
                openapi: 3.0.3
                info: {title: array-types, version: 1.0.0}
                paths:
                  /views:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/Divide'
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    Divide:
                      type: object
                      required: [collapsed]
                      example:
                        type: [string, boolean]
                        collapsed: []
                      x-examples:
                        - type: [boolean]
                      properties:
                        collapsed:
                          type:
                            - boolean
                        weight:
                          type: [number, null]
                        dir:
                          type: ['null']
                        flexible:
                          type: [string, integer, 'null']
                """;
        Path contract = Files.writeString(directory.resolve("array-type-30.yaml"), spec);

        for (OpenAPI openAPI : List.of(OpenApiUtils.readOpenApi(contract.toString()), OpenApiUtils.readOpenApiFromContents(spec))) {
            Schema<?> divide = openAPI.getComponents().getSchemas().get("Divide");
            Schema<?> collapsed = (Schema<?>) divide.getProperties().get("collapsed");
            Schema<?> weight = (Schema<?>) divide.getProperties().get("weight");
            Schema<?> dir = (Schema<?>) divide.getProperties().get("dir");
            Schema<?> flexible = (Schema<?>) divide.getProperties().get("flexible");

            Assertions.assertThat(collapsed.getType()).isEqualTo("boolean");
            Assertions.assertThat(collapsed.getNullable()).isNull();
            Assertions.assertThat(weight.getType()).isEqualTo("number");
            Assertions.assertThat(weight.getNullable()).isTrue();
            Assertions.assertThat(dir.getNullable()).isTrue();
            Assertions.assertThat(dir.getConst()).isNotNull();
            Assertions.assertThat(flexible.getType()).isEqualTo("string");
            Assertions.assertThat(flexible.getNullable()).isTrue();
            Assertions.assertThat(flexible.getTypes()).containsExactlyInAnyOrder("string", "integer", "null");
            Assertions.assertThat(flexible.getExtensions()).isNull();
            Assertions.assertThat(String.valueOf(divide.getExample())).contains("string");
        }
    }

    @Test
    void shouldPreserveSiblingRequiredAlongsideRefInOpenApi30Schemas() throws IOException {
        String spec = """
                openapi: 3.0.0
                info: {title: front-ref-req, version: 1.0.0}
                paths:
                  /accounts:
                    post:
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/Account'
                              required:
                                - name
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    Account:
                      type: object
                      properties:
                        name: {type: string}
                        description: {type: string}
                """;
        Path contract = Files.writeString(directory.resolve("ref-sibling-req.yaml"), spec);

        for (OpenAPI openAPI : List.of(OpenApiUtils.readOpenApi(contract.toString()), OpenApiUtils.readOpenApiFromContents(spec))) {
            Schema<?> reqSchema = openAPI.getPaths().get("/accounts").getPost()
                    .getRequestBody().getContent().get("application/json").getSchema();
            Schema<?> resolved = reqSchema.get$ref() != null
                    ? openAPI.getComponents().getSchemas().get(reqSchema.get$ref().substring(reqSchema.get$ref().lastIndexOf('/') + 1))
                    : reqSchema;
            Assertions.assertThat(resolved.getRequired()).containsExactly("name");
            Assertions.assertThat(resolved.getAllOf()).hasSize(1);
            Assertions.assertThat(resolved.getAllOf().getFirst().get$ref()).isEqualTo("#/components/schemas/Account");
        }
    }

    @Test
    void shouldPreserveSiblingEnumAndPatternAlongsideRefInOpenApi30Schemas() throws Exception {
        String spec = """
                openapi: 3.0.3
                info:
                  title: Sibling Constraints
                  version: '1.0'
                paths: {}
                components:
                  schemas:
                    When:
                      type: string
                    ScheduleKind:
                      type: string
                    ConditionInput:
                      type: object
                      properties:
                        scheduleKind:
                          enum: [absolute, relative]
                          $ref: '#/components/schemas/ScheduleKind'
                        startDate:
                          type: string
                          pattern: '\\d{4}-\\d{2}-\\d{2}'
                          $ref: '#/components/schemas/When'
                """;

        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(spec);
        Map<String, Schema> props = openAPI.getComponents().getSchemas().get("ConditionInput").getProperties();
        Schema<?> scheduleKind = props.get("scheduleKind");
        Schema<?> startDate = props.get("startDate");

        Assertions.assertThat(enumOf(scheduleKind)).containsExactly("absolute", "relative");
        Assertions.assertThat(scheduleKind.getAllOf()).hasSize(1);
        Assertions.assertThat(startDate.getPattern()).isEqualTo("\\d{4}-\\d{2}-\\d{2}");
        Assertions.assertThat(startDate.getAllOf()).hasSize(1);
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
