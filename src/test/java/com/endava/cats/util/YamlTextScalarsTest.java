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
    void shouldPreserveTextScalarsAcrossMultiFileSwagger2Contract() throws IOException {
        Path subDir = Files.createDirectories(directory.resolve("sub"));
        Files.writeString(directory.resolve("leaf.yaml"), """
                Leaf:
                  type: object
                  required: [yes, no]
                  properties:
                    t: {type: string, enum: [12:30], default: 12:30}
                    m: {type: string, enum: [OFF], example: OFF}
                    yes: {type: string, enum: [ON]}
                    no: {type: string, enum: [no]}
                """);
        Files.writeString(directory.resolve("extra.json"), """
                {"Extra": {"type": "object", "properties": {"code": {"type": "string", "enum": ["OK"]}}}}
                """);
        Files.writeString(subDir.resolve("middle.yaml"), """
                Middle:
                  type: object
                  required: [on, off]
                  properties:
                    t: {type: string, enum: [12:30]}
                    m: {type: string, enum: [OFF]}
                    on: {type: string}
                    off: {type: string}
                    leaf: {$ref: '../leaf.yaml#/Leaf'}
                    extra: {$ref: '../extra.json#/Extra'}
                OffParam:
                  name: off
                  in: query
                  type: string
                  enum: [OFF, 12:30]
                """);
        Files.writeString(directory.resolve("whole.yaml"), """
                type: object
                properties:
                  t: {type: string, enum: [12:30]}
                  m: {type: string, enum: [OFF]}
                """);
        Path contract = Files.writeString(directory.resolve("swagger2-multi.yaml"), """
                swagger: "2.0"
                info: {title: split-v2, version: 1.0.0}
                paths:
                  /items/{on}:
                    post:
                      consumes: [application/json]
                      parameters:
                        - {name: on, in: path, required: true, type: string, enum: [ON, 12:30]}
                        - {$ref: 'sub/middle.yaml#/OffParam'}
                        - {name: yes, in: query, type: string, enum: [yes, no]}
                        - {name: no, in: query, type: string}
                        - {name: body, in: body, schema: {$ref: '#/definitions/Root'}}
                      responses: {'200': {description: ok}}
                definitions:
                  Root:
                    type: object
                    required: [on, off]
                    properties:
                      t: {type: string, enum: [12:30]}
                      m: {type: string, enum: [OFF]}
                      on: {type: string}
                      off: {type: string}
                      middle: {$ref: 'sub/middle.yaml#/Middle'}
                      whole: {$ref: 'whole.yaml'}
                """);

        OpenAPI openAPI = OpenApiUtils.readOpenApi(contract.toString());

        Operation post = openAPI.getPaths().get("/items/{on}").getPost();
        Assertions.assertThat(post.getParameters())
                .extracting(Parameter::getName)
                .containsExactlyInAnyOrder("on", "off", "yes", "no");
        Parameter offParam = post.getParameters().stream()
                .filter(p -> "off".equals(p.getName())).findFirst().orElseThrow();
        Assertions.assertThat(enumOf(offParam.getSchema())).containsExactly("OFF", "12:30");

        Map<String, Schema> schemas = openAPI.getComponents().getSchemas();
        assertTimeAndMode(schemas.get("Root"));
        Assertions.assertThat(schemas.get("Root").getRequired()).containsExactlyInAnyOrder("on", "off");
        assertTimeAndMode(findSchemaWithProperty(schemas, "leaf"));
        assertTimeAndMode(findSchemaWithProperty(schemas, "yes"));
        Schema<?> leafSchema = findSchemaWithProperty(schemas, "yes");
        Assertions.assertThat(leafSchema.getRequired()).containsExactlyInAnyOrder("yes", "no");
        Assertions.assertThat(leafSchema.getProperties()).containsKeys("t", "m", "yes", "no");
        Schema<?> extraSchema = findSchemaWithProperty(schemas, "code");
        Assertions.assertThat(enumOf((Schema<?>) extraSchema.getProperties().get("code"))).containsExactly("OK");
        Schema<?> wholeSchema = schemas.get("whole") != null ? schemas.get("whole")
                : (Schema<?>) schemas.get("Root").getProperties().get("whole");
        assertTimeAndMode(resolveIfRef(wholeSchema, schemas));
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0.3", "3.1.0"})
    void shouldPreserveTextScalarsAcrossMultiFileOpenApi3Contracts(String version) throws IOException {
        Path subDir = Files.createDirectories(directory.resolve("sub-" + version));
        Files.writeString(directory.resolve("leaf-" + version + ".yaml"), """
                Leaf:
                  type: object
                  required: [yes, no]
                  properties:
                    t: {type: string, enum: [12:30], default: 12:30}
                    m: {type: string, enum: [OFF], example: OFF}
                    yes: {type: string, enum: [ON]}
                    no: {type: string, enum: [no]}
                """);
        Files.writeString(directory.resolve("extra-" + version + ".json"), """
                {"Extra": {"type": "object", "properties": {"code": {"type": "string", "enum": ["OK"]}}}}
                """);
        Files.writeString(subDir.resolve("middle.yaml"), """
                Middle:
                  type: object
                  required: [on, off]
                  properties:
                    t: {type: string, enum: [12:30]}
                    m: {type: string, enum: [OFF]}
                    on: {type: string}
                    off: {type: string}
                    leaf: {$ref: '../leaf-%s.yaml#/Leaf'}
                    extra: {$ref: '../extra-%s.json#/Extra'}
                OffParam:
                  name: off
                  in: query
                  schema:
                    type: string
                    enum: [OFF, 12:30]
                """.formatted(version, version));
        Files.writeString(directory.resolve("whole-" + version + ".yaml"), """
                type: object
                properties:
                  t: {type: string, enum: [12:30]}
                  m: {type: string, enum: [OFF]}
                """);
        Path contract = Files.writeString(directory.resolve("openapi-" + version + "-multi.yaml"), """
                openapi: %s
                info: {title: split-v3, version: 1.0.0}
                paths:
                  /items/{on}:
                    post:
                      parameters:
                        - {name: on, in: path, required: true, schema: {type: string, enum: [ON, 12:30]}}
                        - {$ref: 'sub-%s/middle.yaml#/OffParam'}
                        - {name: yes, in: query, schema: {type: string, enum: [yes, no]}}
                        - {name: no, in: query, schema: {type: string}}
                      requestBody:
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/Root'
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    Root:
                      type: object
                      required: [on, off]
                      properties:
                        t: {type: string, enum: [12:30]}
                        m: {type: string, enum: [OFF]}
                        on: {type: string}
                        off: {type: string}
                        middle: {$ref: 'sub-%s/middle.yaml#/Middle'}
                        whole: {$ref: 'whole-%s.yaml'}
                """.formatted(version, version, version, version));

        OpenAPI openAPI = OpenApiUtils.readOpenApi(contract.toString());

        Operation post = openAPI.getPaths().get("/items/{on}").getPost();
        Assertions.assertThat(post.getParameters())
                .extracting(Parameter::getName)
                .containsExactlyInAnyOrder("on", "off", "yes", "no");
        Parameter offParam = post.getParameters().stream()
                .filter(p -> "off".equals(p.getName())).findFirst().orElseThrow();
        Assertions.assertThat(enumOf(offParam.getSchema())).containsExactly("OFF", "12:30");

        Map<String, Schema> schemas = openAPI.getComponents().getSchemas();
        Schema<?> root = schemas.get("Root");
        assertTimeAndMode(root);
        Assertions.assertThat(root.getRequired()).containsExactlyInAnyOrder("on", "off");

        Schema<?> middle = resolveIfRef((Schema<?>) root.getProperties().get("middle"), schemas);
        assertTimeAndMode(middle);
        Assertions.assertThat(middle.getRequired()).containsExactlyInAnyOrder("on", "off");
        Assertions.assertThat(middle.getProperties()).containsKeys("t", "m", "on", "off", "leaf", "extra");

        Schema<?> leaf = resolveIfRef((Schema<?>) middle.getProperties().get("leaf"), schemas);
        assertTimeAndMode(leaf);
        Assertions.assertThat(leaf.getRequired()).containsExactlyInAnyOrder("yes", "no");
        Assertions.assertThat(leaf.getProperties()).containsKeys("t", "m", "yes", "no");

        Schema<?> extra = resolveIfRef((Schema<?>) middle.getProperties().get("extra"), schemas);
        Assertions.assertThat(enumOf((Schema<?>) extra.getProperties().get("code"))).containsExactly("OK");

        Schema<?> whole = resolveIfRef((Schema<?>) root.getProperties().get("whole"), schemas);
        assertTimeAndMode(whole);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0.3", "3.1.0"})
    void shouldPreserveTextScalarsWhenJsonRootReferencesExternalYaml(String version) throws IOException {
        Files.writeString(directory.resolve("shared-" + version + ".yaml"), """
                Shared:
                  type: object
                  properties:
                    t: {type: string, enum: [12:30]}
                    m: {type: string, enum: [OFF]}
                """);
        Path jsonRoot = Files.writeString(directory.resolve("root-" + version + ".json"), """
                {
                  "openapi": "%s",
                  "info": {"title": "json-root", "version": "1.0.0"},
                  "paths": {
                    "/items": {
                      "post": {
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {"$ref": "shared-%s.yaml#/Shared"}
                            }
                          }
                        },
                        "responses": {"200": {"description": "ok"}}
                      }
                    }
                  }
                }
                """.formatted(version, version));

        OpenAPI openAPI = OpenApiUtils.readOpenApi(jsonRoot.toString());
        Schema<?> bodySchema = openAPI.getPaths().get("/items").getPost()
                .getRequestBody().getContent().get("application/json").getSchema();
        assertTimeAndMode(resolveIfRef(bodySchema, openAPI.getComponents().getSchemas()));
    }

    private static void assertTimeAndMode(Schema<?> schema) {
        Assertions.assertThat(schema).isNotNull();
        Map<String, Schema> props = schema.getProperties();
        Assertions.assertThat(props).containsKeys("t", "m");
        Assertions.assertThat(enumOf(props.get("t"))).containsExactly("12:30");
        Assertions.assertThat(enumOf(props.get("m"))).containsExactly("OFF");
    }

    private static Schema<?> findSchemaWithProperty(Map<String, Schema> schemas, String propName) {
        return schemas.values().stream()
                .filter(s -> s.getProperties() != null && s.getProperties().containsKey(propName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No schema with property " + propName + " in " + schemas.keySet()));
    }

    private static Schema<?> resolveIfRef(Schema<?> schema, Map<String, Schema> schemas) {
        if (schema != null && schema.get$ref() != null) {
            String name = schema.get$ref().substring(schema.get$ref().lastIndexOf('/') + 1);
            return schemas.get(name);
        }
        return schema;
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
    void shouldPreserveSiblingEnumAndPatternAlongsideRefInOpenApi30Schemas() {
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

    @Test
    void shouldQuoteCompactFlowMappingKeysAndHandleLongTimeScalars() {
        String compact = """
                openapi: 3.0.3
                info: {title: Compact, version: '1.0'}
                paths: {}
                components:
                  schemas:
                    Flags:
                      type: object
                      properties: {no: {type: string}, yes: {type: string}}
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(compact);
        Assertions.assertThat(openAPI.getComponents().getSchemas().get("Flags").getProperties())
                .containsKeys("no", "yes");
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

    @Test
    void shouldTolerateMissingExternalRefInSwagger2ContractWhilePreservingYamlScalars() throws IOException {
        Path contract = Files.writeString(directory.resolve("missing-ref-v2.yaml"), """
                swagger: '2.0'
                info:
                  title: Missing External Ref
                  version: '1.0'
                paths:
                  /routes:
                    get:
                      responses:
                        '200':
                          description: ok
                          schema:
                            $ref: '#/definitions/Route'
                definitions:
                  Route:
                    type: object
                    properties:
                      mode:
                        type: string
                        enum: [OFF, ON]
                      start:
                        type: string
                        enum: [12:30]
                      missing:
                        $ref: './doesNotExist.json#/definitions/Filter'
                """);

        OpenAPI openAPI = OpenApiUtils.readOpenApi(contract.toString());

        Assertions.assertThat(openAPI).isNotNull();
        Schema<?> route = openAPI.getComponents().getSchemas().get("Route");
        Map<String, Schema> properties = route.getProperties();
        Assertions.assertThat(enumOf(properties.get("mode"))).containsExactly("OFF", "ON");
        Assertions.assertThat(enumOf(properties.get("start"))).containsExactly("12:30");
    }

    @Test
    void shouldKeepTimesInsideStructuredExamplesAsText() throws IOException {
        String spec = """
                openapi: 3.0.3
                info: {title: times, version: '1.0'}
                paths:
                  /schedules:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema: {$ref: '#/components/schemas/Schedule'}
                            examples:
                              daily:
                                value: {start: 12:00, days: [{end: 13:30}], count: 3, ratio: 1.5, active: yes}
                      responses: {'200': {description: ok}}
                components:
                  schemas:
                    Schedule:
                      type: object
                      example: {start: 09:15, count: 2}
                      properties:
                        start: {type: string}
                        count: {type: integer}
                """;

        OpenAPI openAPI = OpenApiUtils.readOpenApi(Files.writeString(directory.resolve("times.yaml"), spec).toString());

        String mediaExample = String.valueOf(openAPI.getPaths().get("/schedules").getPost().getRequestBody().getContent()
                .get("application/json").getExamples().get("daily").getValue());
        Assertions.assertThat(mediaExample).contains("\"12:00\"", "\"13:30\"", "\"count\":3", "1.5", "true");
        Assertions.assertThat(String.valueOf(openAPI.getComponents().getSchemas().get("Schedule").getExample())).contains("09:15");
    }

    @ParameterizedTest
    @ValueSource(strings = {"properties", "headers", "schemas", "definitions", "examples", "encoding"})
    void shouldKeepNamesAsText(String map) {
        Assertions.assertThat(YamlTextScalars.quote(map + ":\n  no: {required: yes}\n  other: {}\n"))
                .isEqualTo(map + ":\n  \"no\": {required: yes}\n  other: {}\n");
    }

    @Test
    void shouldSupportRecursiveAnchorsInsideExamples() {
        String contents = "example: &loop\n  start: 12:00\n  next: *loop\n";

        Assertions.assertThat(YamlTextScalars.quote(contents)).isEqualTo("example: &loop\n  start: \"12:00\"\n  next: *loop\n");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{type: string}|m: NO|m: \"NO\"",
            "{type: string}|m: 1_3008|m: \"1_3008\"",
            "{type: string}|m: +01:00|m: \"+01:00\"",
            "{type: string}|m: 'NO'|m: 'NO'",
            "{type: string}|m: false|m: false",
            "{type: string}|m: 13|m: 13",
            "{type: [string, 'null']}|m: off|m: \"off\"",
            "{enum: [NO, DE]}|m: NO|m: \"NO\"",
            "{$ref: '#/s/Text'}|m: yes|m: \"yes\"",
            "{$ref: '#/s/a~1b'}|m: yes|m: \"yes\"",
            "{$ref: '#/s/a%20b'}|m: yes|m: \"yes\"",
            "{allOf: [{$ref: '#/s/Text'}, {description: d}]}|m: yes|m: \"yes\"",
            "{oneOf: [{type: string}, {type: number}]}|m: yes|m: \"yes\"",
            "{type: array, items: {type: string}}|m: [no, a]|m: [\"no\", a]",
            "{type: object, additionalProperties: {type: string}}|m: {a: no}|m: {a: \"no\"}",
            "{type: object, properties: {n: {type: array, items: {$ref: '#/s/Item'}}}}|m: {n: [{t: no, b: no}]}|m: {n: [{t: \"no\", b: no}]}",
            "{type: boolean}|m: yes|m: yes",
            "{type: integer}|m: 1_000|m: 1_000",
            "{type: number}|m: yes|m: yes",
            "{}|m: yes|m: yes",
            "{description: d}|m: yes|m: yes",
            "{type: any}|m: yes|m: yes",
            "{enum: [true, false]}|m: yes|m: yes",
            "{type: [string, boolean]}|m: yes|m: yes",
            "{type: [string, integer]}|m: 1_000|m: 1_000",
            "{oneOf: [{type: string}, {type: boolean}]}|m: yes|m: yes",
            "{anyOf: [{type: string}, {}]}|m: yes|m: yes",
            "{anyOf: [{type: string}, {$ref: 'other.yaml#/X'}]}|m: yes|m: yes",
            "{$ref: 'other.yaml#/X'}|m: yes|m: yes",
            "{$ref: '#/s/Missing'}|m: yes|m: yes",
            "{$ref: '#/s/Loop'}|m: yes|m: yes",
            "{type: object, additionalProperties: true}|m: {a: no}|m: {a: no}",
            "{type: object, additionalProperties: false}|m: {a: no}|m: {a: no}",
            "{type: object}|m: {a: no}|m: {a: no}"
    })
    void shouldQuoteExampleValuesOnlyWhenTheirSchemaRequiresText(String property, String value, String expected) {
        String contract = """
                s:
                  Text: {type: string}
                  a/b: {type: string}
                  a b: {type: string}
                  Item: {type: object, properties: {t: {type: string}, b: {type: boolean}}}
                  Loop: {allOf: [{$ref: '#/s/Loop'}]}
                media:
                  schema: {type: object, properties: {m: %s}}
                  example: {%s}
                """;

        Assertions.assertThat(YamlTextScalars.quote(contract.formatted(property, value))).isEqualTo(contract.formatted(property.replace("[NO, DE]", "[\"NO\", DE]"), expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "oneOf: [{properties: {m: {type: string}}}, {properties: {n: {type: string}}}]|\"no\"",
            "oneOf: [{properties: {m: {type: string}}}, {properties: {m: {type: boolean}}}]|no",
            "oneOf: [{properties: {m: {type: string}}}, {type: object, additionalProperties: true}]|no",
            "oneOf: [{properties: {m: {type: string}}}, {}]|no",
            "oneOf: [{properties: {m: {type: string}}}, {type: object}]|no",
            "oneOf: [{properties: {m: {type: string}}}, {type: string}]|\"no\"",
            "properties: {m: {type: string}}, anyOf: [{required: [m]}, {required: [n]}]|\"no\"",
            "allOf: [{properties: {m: {type: string}}}, {type: object}]|\"no\"",
            "allOf: [{properties: {m: {type: string}}}, {properties: {n: {type: string}}}]|\"no\"",
            "allOf: [{properties: {m: {description: d}}}], properties: {m: {type: string}}|\"no\"",
            "allOf: [{properties: {m: {type: [string, boolean]}}}], properties: {m: {type: string}}|\"no\"",
            "allOf: [{properties: {m: {type: boolean}}}], properties: {m: {type: string}}|no",
            "patternProperties: {'^m': {type: string}}|\"no\"",
            "patternProperties: {'^m': {type: string}, '^n': {type: boolean}}|no"
    })
    void shouldCombineAllSchemasOfAnExampleValue(String schema, String expected) {
        String contract = "schema: {%s}\nexamples: {one: {summary: no, value: {m: %s}}}\n";

        Assertions.assertThat(YamlTextScalars.quote(contract.formatted(schema, "no"))).isEqualTo(contract.formatted(schema, expected));
    }

    @Test
    void shouldFindTheSchemaOfEachKindOfExample() {
        String contract = """
                schema: {type: object, properties: {m: {type: string}}, example: {m: NO}, examples: [{m: NO}], x-examples: {a: {m: NO}}}
                parameter: {in: query, schema: {type: string}, example: 1_1, examples: {a: {value: 1_1}}}
                header: {schema: {type: string}, example: off}
                swagger2:
                  schema: {type: array, items: {$ref: '#/schema'}}
                  examples: {application/json: [{m: NO, value: NO}]}
                scalar: {schema: {type: string}, examples: {a: {$ref: '#/components/examples/word'}}}
                referenced:
                  schema: {$ref: '#/schema'}
                  examples: {a: {$ref: '#/components/examples/shared'}, b: {$ref: 'other.yaml'}}
                components:
                  examples:
                    shared: {value: {m: NO}}
                    word: {value: YES}
                    unused: {value: {m: NO}}
                """;

        Assertions.assertThat(YamlTextScalars.quote(contract)).isEqualTo(contract
                .replace("m: NO", "m: \"NO\"").replace("unused: {value: {m: \"NO\"", "unused: {value: {m: NO")
                .replace("1_1", "\"1_1\"").replace("example: off", "example: \"off\"").replace("value: YES", "value: \"YES\""));
    }

    @Test
    void shouldKeepSharedExampleValuesWhenOnlySomeSchemasRequireText() {
        String contract = """
                text: {schema: {type: string}, examples: {a: {$ref: '#/components/examples/shared'}}}
                flag: {schema: {type: boolean}, examples: {a: {$ref: '#/components/examples/shared'}}}
                aliased:
                  schema: {properties: {t: {properties: {v: {type: string}}}, b: {properties: {v: {type: boolean}}}}}
                  example: {t: &shared {v: no}, b: *shared}
                components: {examples: {shared: {value: yes}}}
                """;

        Assertions.assertThat(YamlTextScalars.quote(contract)).isEqualTo(contract);
    }

    @Test
    void shouldReadNamesInsideExamplesAsText() {
        Assertions.assertThat(YamlTextScalars.quote("example: {NO: Norway, a: [{on: true}]}\n"))
                .isEqualTo("example: {\"NO\": Norway, a: [{\"on\": true}]}\n");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"90|\"no\"", "900|no"})
    void shouldSupportDeepExamplesAndSchemas(int depth, String expected) {
        String contents = "schema: &s {type: object, properties: {n: *s, m: {type: string}}}\nexample: " + "{n: ".repeat(depth) + "{m: %s}" + "}".repeat(depth) + "\n";

        Assertions.assertThat(YamlTextScalars.quote(contents.formatted("no"))).isEqualTo(contents.formatted(expected));
    }

    @Test
    void shouldSupportManyAliasesInsideExamples() {
        String levels = IntStream.range(1, 60)
                .mapToObj(i -> "  l%d: &l%d [*l%d, *l%d]".formatted(i, i, i - 1, i - 1) + "\n")
                .collect(Collectors.joining());
        String contents = "schema: {additionalProperties: {type: string}}\nexample:\n  l0: &l0 [no]\n" + levels;

        Assertions.assertThat(YamlTextScalars.quote(contents)).isEqualTo(contents);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0.3", "3.1.0", "2.0"})
    void shouldReadExamplesAsDeclaredFromFileAndContents(String version) throws IOException {
        boolean swagger2 = "2.0".equals(version);
        String item = """
                Item:
                      type: object
                      example: {country: NO, active: yes, code: 1_1, size: 1_000, names: {on: ON}}
                      properties:
                        country: {type: string}
                        active: {type: boolean}
                        code: {type: string}
                        size: {type: integer}
                        names: {type: object, additionalProperties: {type: string}}
                """;
        String contents = (swagger2 ? "swagger: '2.0'\n" : "openapi: " + version + "\n") + """
                info: {title: t, version: '1'}
                paths:
                  /items:
                    get:
                      responses: {'200': {description: ok, %s}}
                """.formatted(swagger2 ? "schema: {$ref: '#/definitions/Item'}" : "content: {application/json: {schema: {$ref: '#/components/schemas/Item'}}}")
                + (swagger2 ? "definitions:\n    " : "components:\n  schemas:\n    ") + item;
        Path contract = Files.writeString(directory.resolve("examples-" + version + ".yaml"), contents);

        for (OpenAPI openAPI : List.of(OpenApiUtils.readOpenApi(contract.toString()), OpenApiUtils.readOpenApiFromContents(contents))) {
            Assertions.assertThat(JsonUtils.parseAsJsonElement(JsonUtils.serialize(openAPI.getComponents().getSchemas().get("Item").getExample())))
                    .isEqualTo(JsonUtils.parseAsJsonElement("{\"country\": \"NO\", \"active\": true, \"code\": \"1_1\", \"size\": 1000, \"names\": {\"on\": \"ON\"}}"));
        }
    }

    private static List<Object> enumOf(Schema<?> schema) {
        return List.copyOf(schema.getEnum());
    }
}
