package com.endava.cats.util;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.models.Swagger;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Path;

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
            "swagger: '2.0'\ndefinitions: {A: {type: string, enum: [null]}}",
            "swagger: '2.0'\nsecurityDefinitions: {a: null}\ntags: [null, 1]",
            "swagger: '2.0'\npaths: {/a: {get: {responses: [1], security: [null]}}}",
            "- a", "a: [", "just text"})
    void shouldReportMalformedContractsInsteadOfFailing(String content) {
        Assertions.assertThatCode(() -> new FormAwareSwaggerConverter().readContents(content, null, new ParseOptions())).doesNotThrowAnyException();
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

    private static SwaggerParseResult readContents(String spec) {
        return new FormAwareSwaggerConverter().readContents(spec, null, new ParseOptions());
    }
}
