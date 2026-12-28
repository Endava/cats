package com.endava.cats.util;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.models.Swagger;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

@QuarkusTest
class FormAwareSwaggerConverterTest {
    private static final String SPEC_HEADER = """
            swagger: '2.0'
            info: { title: Form conversion, version: '1' }
            """;
    private static final String COMPOSED_SPEC = SPEC_HEADER + """
            paths: {}
            definitions:
              Base:
                type: object
                properties:
                  base: { type: string }
              Item:
                allOf:
                  - $ref: '#/definitions/Base'
                  - type: object
                    properties:
                      name: { type: string }
                required: [name, null]
              WithoutRequired:
                allOf:
                  - $ref: '#/definitions/Base'
              InvalidRequired:
                allOf:
                  - $ref: '#/definitions/Base'
                required: invalid
            """;

    @Test
    void shouldRestoreValidRequiredFieldsInComposedSchemasReadFromContents() {
        SwaggerParseResult result = readContents(COMPOSED_SPEC);
        var schemas = result.getOpenAPI().getComponents().getSchemas();
        Schema<?> item = schemas.get("Item");

        Assertions.assertThat(item.getRequired()).containsExactly("name");
        Assertions.assertThat(item.getAllOf()).hasSize(2);
        Assertions.assertThat(schemas.get("WithoutRequired").getRequired()).isNullOrEmpty();
        Assertions.assertThat(schemas.get("InvalidRequired").getRequired()).isNullOrEmpty();
    }

    @Test
    void shouldKeepConvertedSchemasForAClasspathOnlyDocument() {
        SwaggerParseResult result = new FormAwareSwaggerConverter().readLocation("issue127.json", null, new ParseOptions());

        Assertions.assertThat(result.getOpenAPI().getComponents().getSchemas())
                .containsKeys("Parent", "Child", "Grandchild", "GrandGrandchild");
    }

    @Test
    void shouldReturnNoOpenApiWhenLocalDocumentDoesNotExist(@TempDir Path tempDir) {
        SwaggerParseResult result = new FormAwareSwaggerConverter()
                .readLocation(tempDir.resolve("missing.yaml").toString(), null, new ParseOptions());

        Assertions.assertThat(result.getOpenAPI()).isNull();
    }

    @Test
    void shouldConvertSwaggerServedOverHttp() {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        try {
            server.stubFor(WireMock.get("/swagger.yaml").willReturn(WireMock.ok(COMPOSED_SPEC)));
            SwaggerParseResult result = new FormAwareSwaggerConverter()
                    .readLocation(server.baseUrl() + "/swagger.yaml", null, new ParseOptions());

            Assertions.assertThat(result.getOpenAPI().getInfo().getTitle()).isEqualTo("Form conversion");
        } finally {
            server.stop();
        }
    }

    @Test
    void shouldSkipRequiredFieldRecoveryForASchemaMissingFromTheConvertedModel() {
        FormAwareSwaggerConverter converter = Mockito.spy(new FormAwareSwaggerConverter());
        Mockito.doAnswer(invocation -> {
            SwaggerParseResult converted = (SwaggerParseResult) invocation.callRealMethod();
            converted.getOpenAPI().getComponents().getSchemas().remove("Item");
            return converted;
        }).when(converter).convert(Mockito.any(SwaggerDeserializationResult.class));

        SwaggerParseResult result = converter.readContents(COMPOSED_SPEC, null, new ParseOptions());

        Assertions.assertThat(result.getOpenAPI().getComponents().getSchemas())
                .containsKeys("Base", "WithoutRequired", "InvalidRequired")
                .doesNotContainKey("Item");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "swagger: '2.0'\npaths: {/a: {get: {parameters: [null], responses: {'200': null}}}}",
            "swagger: '2.0'\npaths: {/a: {get: {parameters: [{in: body, name: b, schema: [1]}]}}}",
            "swagger: '2.0'\npaths: {/a: null}\ndefinitions: {A: null, B: {properties: {c: null, d: {items: null}}}}",
            "swagger: '2.0'\ndefinitions: {A: {allOf: [null, 1]}}",
            "swagger: '2.0'\ndefinitions: {A: {type: string, enum: [null]}, B: {type: integer, enum: [abc]}, C: {type: integer, enum: [{a: 1}]}}",
            "swagger: '2.0'\nsecurityDefinitions: {a: null}\ntags: [null, 1]",
            "swagger: '2.0'\npaths: {/a: {get: {responses: [1], security: [null]}}}",
            "- a", "a: [", "just text"})
    void shouldReportMalformedContractsInsteadOfFailing(String content) {
        Assertions.assertThatCode(() -> new FormAwareSwaggerConverter().readContents(content, null, new ParseOptions())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "integer | [abc]           | -              | abc",
            "integer | [1, abc, 2]     | [1, 2]         | abc",
            "integer | [1.5, 2]        | [2]            | 1.5",
            "integer | [1, 2.0]        | [1, 2]         | -",
            "integer | ['1', '2']      | [1, 2]         | -",
            "integer | [1, 3000000000] | [1, 3000000000] | -",
            "integer | [1, 99999999999999999999] | [1]  | 99999999999999999999",
            "integer | [9223372036854775807, -9223372036854775808] | [9223372036854775807, -9223372036854775808] | -",
            "integer | ['1e999999999'] | -             | 1e999999999",
            "integer | ['1e-999999999'] | -            | 1e-999999999",
            "number  | [abc, 1.5, 2]   | [1.5, 2]       | abc",
            "boolean | [abc, true]     | [true]         | abc",
            "boolean | [false, true]   | [false, true]  | -",
            "string  | [abc, 'true']   | [abc, true]    | -"})
    void shouldIgnoreAndReportEnumValuesOfOtherTypes(String type, String values, String expected, String reported) {
        String schema = "type: %s, enum: %s".formatted(type, values);
        SwaggerParseResult result = readContents("""
                swagger: '2.0'
                info: {title: enums, version: '1'}
                parameters:
                  Shared: {name: shared, in: query, %1$s}
                paths:
                  /items:
                    parameters: [{name: path, in: query, %1$s}]
                    post:
                      parameters:
                        - {name: operation, in: query, %1$s}
                        - {name: body, in: body, schema: {%1$s}}
                      responses: {'200': {description: ok}}
                definitions:
                  Code: {%1$s}
                  Composed: {allOf: [{%1$s}]}
                """.formatted(schema));

        OpenAPI openAPI = result.getOpenAPI();
        Operation post = openAPI.getPaths().get("/items").getPost();
        Stream<Schema<?>> schemas = Stream.of(
                openAPI.getComponents().getSchemas().get("Code"),
                (Schema<?>) openAPI.getComponents().getSchemas().get("Composed").getAllOf().getFirst(),
                openAPI.getComponents().getParameters().get("Shared").getSchema(),
                openAPI.getPaths().get("/items").getParameters().getFirst().getSchema(),
                post.getParameters().getFirst().getSchema(),
                post.getRequestBody().getContent().values().iterator().next().getSchema());
        Assertions.assertThat(schemas).allSatisfy(converted -> {
            Assertions.assertThat(converted.getType()).isEqualTo(type);
            Assertions.assertThat(converted.getEnum() == null ? null : String.valueOf(converted.getEnum())).isEqualTo(expected);
        });
        List<String> messages = Objects.requireNonNullElse(result.getMessages(), List.of());
        if (reported == null) {
            Assertions.assertThat(messages).isEmpty();
        } else {
            Assertions.assertThat(messages).contains("enum value `%s` cannot be read as `%s`".formatted(reported, type));
        }
    }

    @Test
    void shouldKeepNullEnumValuesOnlyInSchemas() {
        OpenAPI openAPI = readContents("""
                swagger: '2.0'
                info: {title: enums, version: '1'}
                paths:
                  /items:
                    get:
                      parameters: [{name: size, in: query, type: integer, enum: [1, null]}]
                      responses: {'200': {description: ok}}
                definitions:
                  Size: {type: integer, enum: [1, null]}
                  Invalid: {type: integer, enum: [abc, null]}
                """).getOpenAPI();

        Assertions.assertThat(openAPI.getComponents().getSchemas().get("Size").getEnum()).containsExactly(1, null);
        Assertions.assertThat(openAPI.getComponents().getSchemas().get("Invalid").getEnum()).isNull();
        Schema<?> parameter = openAPI.getPaths().get("/items").getGet().getParameters().getFirst().getSchema();
        Assertions.assertThat(String.valueOf(parameter.getEnum())).isEqualTo("[1]");
    }

    @Test
    void shouldReadExternalSchemasWithEnumValuesOfOtherTypes(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("codes.yaml"), "Code: {type: integer, enum: [abc, 7]}\n");
        Path contract = Files.writeString(tempDir.resolve("contract.yaml"), """
                swagger: '2.0'
                info: {title: enums, version: '1'}
                paths:
                  /items:
                    post:
                      parameters: [{name: body, in: body, schema: {$ref: 'codes.yaml#/Code'}}]
                      responses: {'200': {description: ok}}
                """);

        Schema<?> code = OpenApiUtils.readOpenApi(contract.toString()).getComponents().getSchemas().get("Code");

        Assertions.assertThat(String.valueOf(code.getEnum())).isEqualTo("[7]");
        Assertions.assertThat(OpenApiUtils.readForValidation(contract.toString(), List.of(), false).getSwaggerParseResult().getMessages())
                .contains("enum value `abc` cannot be read as `integer`");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void shouldKeepParserDiagnosticsWhenContentsAreMissing(String content) {
        SwaggerParseResult result = readContents(content);

        Assertions.assertThat(result.getOpenAPI()).isNull();
        Assertions.assertThat(result.getMessages()).isNotEmpty();
    }

    @Test
    void shouldHandleMissingSwaggerModelOrPaths() {
        SwaggerDeserializationResult noModel = new SwaggerDeserializationResult();
        SwaggerDeserializationResult noPaths = new SwaggerDeserializationResult();
        noPaths.setSwagger(new Swagger());

        Assertions.assertThat(new FormAwareSwaggerConverter().convert((SwaggerDeserializationResult) null)).isNull();
        Assertions.assertThat(new FormAwareSwaggerConverter().convert(noModel).getOpenAPI()).isNull();
        Assertions.assertThat(new FormAwareSwaggerConverter().convert(noPaths).getOpenAPI()).isNotNull();
    }

    @Test
    void shouldPreserveGlobalConsumesForFormData() {
        OpenAPI result = readContents(SPEC_HEADER + """
                consumes: [multipart/form-data]
                paths:
                  /form:
                    post:
                      parameters:
                        - {name: label, in: formData, type: string}
                      responses:
                        '200': {description: OK}
                """).getOpenAPI();

        Assertions.assertThat(result.getPaths().get("/form").getPost().getRequestBody().getContent().keySet())
                .containsExactly("multipart/form-data");
    }

    @Test
    void shouldDefaultFormDataWhenAnotherParameterReferenceIsUnresolved() {
        OpenAPI result = readContents(SPEC_HEADER + """
                paths:
                  /form:
                    post:
                      parameters:
                        - $ref: '#/parameters/Missing'
                        - {name: label, in: formData, type: string}
                      responses:
                        '200': {description: OK}
                """).getOpenAPI();

        var content = result.getPaths().get("/form").getPost().getRequestBody().getContent();
        Assertions.assertThat(content.keySet()).containsExactly("application/x-www-form-urlencoded");
        Assertions.assertThat(content.get("application/x-www-form-urlencoded").getSchema().getProperties()).containsKey("label");
    }

    @Test
    void shouldPreserveFlattenedFormSchemaWhenDefinitionsIsNotAnObject() {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        SwaggerParseResult result = new FormAwareSwaggerConverter().readContents(SPEC_HEADER + """
                definitions: []
                paths:
                  /form:
                    post:
                      parameters:
                        - {name: label, in: formData, type: string}
                      responses:
                        '200': {description: OK}
                """, null, options);

        Assertions.assertThat(result.getMessages())
                .anyMatch(message -> message.contains("definitions") && message.contains("object"));
        Assertions.assertThat(result.getOpenAPI().getComponents().getSchemas().values()).singleElement()
                .satisfies(schema -> Assertions.assertThat(schema.getProperties()).containsKey("label"));
    }

    @Test
    void shouldRestoreIntegerEnumWithoutFormatInSwagger20Definitions() {
        SwaggerParseResult result = readContents(SPEC_HEADER + """
                definitions:
                  KeyRegenerateRequest:
                    type: object
                    properties:
                      serial:
                        type: integer
                        enum: [1, 2]
                        default: 1
                paths:
                  /keys:
                    post:
                      parameters:
                        - name: body
                          in: body
                          schema:
                            $ref: '#/definitions/KeyRegenerateRequest'
                      responses:
                        '200': {description: OK}
                """);

        Schema<?> serial = (Schema<?>) result.getOpenAPI().getComponents().getSchemas().get("KeyRegenerateRequest")
                .getProperties().get("serial");
        Assertions.assertThat(serial.getEnum().stream().map(Object::toString).toList()).containsExactly("1", "2");
    }

    @Test
    void shouldRestoreHybridMapPropertiesAndStripMismatchedStructureKeywordsInSwagger2() {
        SwaggerParseResult result = readContents(SPEC_HEADER + """
                definitions:
                  LinkedRef:
                    type: object
                    properties:
                      referenceName: { type: string }
                    required: [referenceName]
                  DatasetResource:
                    type: object
                    required: [properties]
                    properties:
                      properties:
                        type: object
                        discriminator: type
                        additionalProperties:
                          type: object
                        required: [type, linkedServiceName]
                        properties:
                          type: { type: string }
                          linkedServiceName:
                            $ref: '#/definitions/LinkedRef'
                  Message:
                    type: object
                    properties:
                      metadata:
                        type: array
                        items: { type: object }
                        properties:
                          schema: { type: object }
                parameters:
                  PatchBody:
                    name: body
                    in: body
                    required: true
                    schema:
                      type: object
                      items:
                        $ref: '#/definitions/LinkedRef'
                paths:
                  /items:
                    patch:
                      parameters:
                        - $ref: '#/parameters/PatchBody'
                      responses:
                        '200': { description: OK }
                """);

        var schemas = result.getOpenAPI().getComponents().getSchemas();
        Schema<?> datasetProps = (Schema<?>) schemas.get("DatasetResource").getProperties().get("properties");
        Assertions.assertThat(datasetProps.getProperties()).containsKeys("type", "linkedServiceName");
        Assertions.assertThat(datasetProps.getRequired()).containsExactlyInAnyOrder("type", "linkedServiceName");
        Assertions.assertThat(datasetProps.getDiscriminator()).isNotNull();
        Assertions.assertThat(datasetProps.getDiscriminator().getPropertyName()).isEqualTo("type");
        Schema<?> linkedRef = (Schema<?>) datasetProps.getProperties().get("linkedServiceName");
        Assertions.assertThat(linkedRef.get$ref()).isEqualTo("#/components/schemas/LinkedRef");

        Schema<?> metadata = (Schema<?>) schemas.get("Message").getProperties().get("metadata");
        Assertions.assertThat(metadata.getType()).isEqualTo("array");
        Assertions.assertThat(metadata.getProperties()).isNullOrEmpty();

        Schema<?> patchSchema = result.getOpenAPI().getComponents().getRequestBodies().get("PatchBody")
                .getContent().values().iterator().next().getSchema();
        Assertions.assertThat(patchSchema.getType()).isEqualTo("object");
        Assertions.assertThat(patchSchema.getItems()).isNull();
    }

    @Test
    void shouldRestoreIntegerEnumOnInlineSwagger2BodyParameterWhenFlattened() {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setFlatten(true);
        SwaggerParseResult result = new FormAwareSwaggerConverter().readContents(SPEC_HEADER + """
                paths:
                  /accounts/{name}/keys:
                    post:
                      parameters:
                        - name: name
                          in: path
                          required: true
                          type: string
                        - name: regenerate
                          in: body
                          required: true
                          schema:
                            type: object
                            properties:
                              serial:
                                type: integer
                                enum: [1, 2]
                                default: 1
                      responses:
                        '200': { description: OK }
                """, null, options);

        Schema<?> bodyRef = result.getOpenAPI().getPaths().get("/accounts/{name}/keys").getPost()
                .getRequestBody().getContent().values().iterator().next().getSchema();
        Schema<?> bodySchema = bodyRef.get$ref() != null
                ? result.getOpenAPI().getComponents().getSchemas().get(CatsModelUtils.getSimpleRef(bodyRef.get$ref()))
                : bodyRef;
        Schema<?> serial = (Schema<?>) bodySchema.getProperties().get("serial");
        Assertions.assertThat(serial.getEnum().stream().map(Object::toString).toList()).containsExactly("1", "2");
    }

    @Test
    void shouldTolerateInvalidDateEnumEntriesInSwagger2ParametersAndItems() {
        SwaggerParseResult result = readContents(SPEC_HEADER + """
                paths:
                  /samples:
                    get:
                      parameters:
                        - name: date
                          in: query
                          type: array
                          items:
                            type: string
                            format: date
                            enum:
                              - 2016_01_28
                              - 2015_08_21
                        - name: mixedDate
                          in: query
                          type: string
                          format: date
                          enum:
                            - 2020-01-01
                            - 20160128
                        - name: validDate
                          in: query
                          type: string
                          format: date
                          enum:
                            - 2020-01-01
                      responses:
                        '200': { description: OK }
                """);

        Assertions.assertThat(result.getOpenAPI()).isNotNull();
        var params = result.getOpenAPI().getPaths().get("/samples").getGet().getParameters();
        Schema<?> dateItems = params.stream().filter(p -> "date".equals(p.getName())).findFirst().orElseThrow()
                .getSchema().getItems();
        Assertions.assertThat(dateItems.getFormat()).isNull();
        Assertions.assertThat(dateItems.getEnum().stream().map(Object::toString).toList())
                .containsExactly("2016_01_28", "2015_08_21");

        Schema<?> mixedSchema = params.stream().filter(p -> "mixedDate".equals(p.getName())).findFirst().orElseThrow()
                .getSchema();
        Assertions.assertThat(mixedSchema.getFormat()).isNull();
        Assertions.assertThat(mixedSchema.getEnum().stream().map(Object::toString).toList())
                .containsExactly("2020-01-01", "20160128");

        Schema<?> validSchema = params.stream().filter(p -> "validDate".equals(p.getName())).findFirst().orElseThrow()
                .getSchema();
        Assertions.assertThat(validSchema.getFormat()).isEqualTo("date");
    }

    @Test
    void shouldPreserveYaml11TextScalarsAcrossRemoteHttpExternalRefs() throws Exception {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        try {
            server.stubFor(WireMock.get("/swagger.yaml").willReturn(WireMock.ok(SPEC_HEADER + """
                    paths:
                      /schedules:
                        post:
                          parameters:
                            - name: body
                              in: body
                              schema:
                                $ref: './common.yaml#/definitions/Schedule'
                          responses:
                            '200': { description: OK }
                    """)));
            server.stubFor(WireMock.get("/common.yaml").willReturn(WireMock.ok("""
                    definitions:
                      Schedule:
                        type: object
                        properties:
                          state:
                            type: string
                            enum: [OFF, NO, ON]
                          opensAt:
                            type: string
                            example: 12:30
                    """)));

            OpenAPI openAPI = OpenApiUtils.readOpenApi(server.baseUrl() + "/swagger.yaml");

            Assertions.assertThat(openAPI).isNotNull();
            Schema<?> bodyRef = openAPI.getPaths().get("/schedules").getPost()
                    .getRequestBody().getContent().values().iterator().next().getSchema();
            Schema<?> schedule = bodyRef.get$ref() != null
                    ? openAPI.getComponents().getSchemas().get(CatsModelUtils.getSimpleRef(bodyRef.get$ref()))
                    : bodyRef;
            Schema<?> state = (Schema<?>) schedule.getProperties().get("state");
            Schema<?> opensAt = (Schema<?>) schedule.getProperties().get("opensAt");
            Assertions.assertThat(state.getEnum().stream().map(Object::toString).toList())
                    .containsExactly("OFF", "NO", "ON");
            Assertions.assertThat(opensAt.getExample()).isEqualTo("12:30");
        } finally {
            server.stop();
        }
    }

    @ParameterizedTest
    @CsvSource({"get/parameters/0,q", "get/parameters/1,X-H", "parameters/1,lvl", "post/parameters/1,p", "put/parameters/0,q"})
    void shouldResolveReferencesToTheDeclaredParametersOfOtherOperations(String pointer, String expected, @TempDir Path tempDir) throws IOException {
        Path contract = Files.writeString(tempDir.resolve("parameters.yaml"), SPEC_HEADER + """
                paths:
                  /src/{id}:
                    parameters: [{name: id, in: path, required: true, type: string}, {name: lvl, in: query, type: string}]
                    get: {parameters: [{name: q, in: query, type: string}, {name: X-H, in: header, type: string}], responses: {'200': {description: OK}}}
                    post: {parameters: [{name: b, in: body, schema: {type: object}}, {name: p, in: query, type: string}], responses: {'200': {description: OK}}}
                    put: {parameters: [{$ref: '#/paths/~1src~1%%7Bid%%7D/get/parameters/0'}], responses: {'200': {description: OK}}}
                  /target: {get: {parameters: [{$ref: '#/paths/~1src~1%%7Bid%%7D/%s'}], responses: {'200': {description: OK}}}}
                """.formatted(pointer));

        var parameters = OpenApiUtils.readOpenApi(contract.toString()).getPaths().get("/target").getGet().getParameters();

        Assertions.assertThat(parameters).extracting(parameter -> parameter.getName()).containsExactly(expected);
    }

    @Test
    void shouldRestoreKeywordsOfInlineObjectsMovedToComponents(@TempDir Path tempDir) throws IOException {
        Path contract = Files.writeString(tempDir.resolve("pipeline.yaml"), SPEC_HEADER + """
                paths:
                  /pipelines: {post: {parameters: [{name: body, in: body, schema: {$ref: '#/definitions/Pipeline'}}], responses: {'200': {description: OK}}}}
                definitions:
                  Pipeline:
                    type: object
                    properties:
                      settings:
                        type: object
                        properties:
                          activities:
                            type: array
                            items: {type: object, additionalProperties: {type: object}, required: [name], properties: {name: {type: string}}}
                      source: {type: object, minProperties: 1, maxProperties: 2, properties: {a: {type: string}, b: {type: string}, c: {type: string}}}
                """);

        Map<String, Schema> schemas = OpenApiUtils.readOpenApi(contract.toString()).getComponents().getSchemas();
        Schema<?> settings = CatsModelUtils.resolveSchema((Schema<?>) schemas.get("Pipeline").getProperties().get("settings"), schemas);
        Schema<?> activities = settings.getProperties().get("activities");

        Assertions.assertThat(activities.getItems().getProperties()).containsKey("name");
        Assertions.assertThat(activities.getItems().getRequired()).containsExactly("name");
        Schema<?> source = CatsModelUtils.resolveSchema((Schema<?>) schemas.get("Pipeline").getProperties().get("source"), schemas);
        Assertions.assertThat(source.getMinProperties()).isEqualTo(1);
        Assertions.assertThat(source.getMaxProperties()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{type: integer, enum: [7, 8]}|enum|[7, 8]", "{type: object, maxProperties: 1, properties: {a: {type: string}}}|maxProperties|1",
            "{type: object, minProperties: 3, additionalProperties: {type: string}}|minProperties|3",
            "{maximum: 7, exclusiveMaximum: true}|maximum|7", "{type: integer, maximum: 7}|maximum|7",
            "{allOf: [{type: string}, {maxLength: 5}]}|type|null", "{type: object, properties: {a: {type: string}}}|type|object"})
    void shouldKeepKeywordsOfNestedAndExternalSwagger2Schemas(String declared, String keyword, String expected, @TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("models.yaml"), "Holder: {type: object, properties: {field: %1$s, list: {type: array, items: %1$s}, all: {allOf: [%1$s, {description: x}]}}}".formatted(declared));
        Path contract = Files.writeString(tempDir.resolve("root.yaml"), SPEC_HEADER + """
                paths:
                  /a: {post: {parameters: [{name: body, in: body, schema: {$ref: 'models.yaml#/Holder'}}], responses: {'200': {description: OK}}}}
                """);

        Map<String, Schema> schemas = OpenApiUtils.readOpenApi(contract.toString()).getComponents().getSchemas();
        Map<String, Schema> properties = schemas.get("Holder").getProperties();

        for (Schema<?> schema : List.of(properties.get("field"), properties.get("list").getItems(), (Schema<?>) properties.get("all").getAllOf().getFirst())) {
            Schema<?> resolved = CatsModelUtils.resolveSchema(schema, schemas);
            Assertions.assertThat(String.valueOf(ReflectionTestUtils.getField(resolved, keyword.equals("enum") ? "_enum" : keyword))).isEqualTo(expected);
            Assertions.assertThat(resolved.getExtensions()).isNull();
        }
    }

    private static SwaggerParseResult readContents(String spec) {
        return new FormAwareSwaggerConverter().readContents(spec, null, new ParseOptions());
    }
}
