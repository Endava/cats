package com.endava.cats.fuzzer.contract;

import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@QuarkusTest
class SchemaValueConformanceLinterTest {
    private TestCaseListener testCaseListener;
    private SchemaValueConformanceLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new SchemaValueConformanceLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenAllValuesConform() {
        Schema<?> size = new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.TEN)._default(5).example(3);
        Schema<?> code = new Schema<>().type("string").maxLength(3).pattern("[A-Z]").example("USD");
        Schema<?> tags = new Schema<>().type("array").maxItems(2).items(new Schema<>().type("string")).example(List.of("a", "b"));
        Schema<?> order = new Schema<>().type("object").properties(Map.of("size", size, "code", code, "tags", tags))
                .example(Map.of("size", 2, "code", "EUR"));
        FuzzingData data = FuzzingData.builder().openApi(new OpenAPI().components(new Components().addSchemas("Order", order))).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultInfo(
                Mockito.any(), Mockito.eq(data), Mockito.eq("All default and example values conform to their schemas"));
    }

    @Test
    void shouldReportErrorWhenDefaultsAndExamplesViolateTheirSchema() throws Exception {
        FuzzingData data = FuzzingData.builder().openApi(parse("src/test/resources/schema-value-conformance-31.yml")).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultError(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Default values not conforming to their schema found"),
                Mockito.argThat((String msg) -> msg.contains("Schema 'Order.createdAt' default \"Current datetime\": value is not a valid 'date-time'")
                        && msg.contains("Schema 'Order.size' default 500: value 500 is greater than maximum 100")
                        && msg.contains("Schema 'Order.id' example \"4f553d2e-e328-420f-9458-bd7120fce0d9 \": value is not a valid 'uuid'")
                        && msg.contains("Schema 'Order.price' example \"12.5\": value is string but schema type is [number]")
                        && msg.contains("Schema 'Order.code' example \"usdx\": value length 4 is greater than maxLength 3")
                        && msg.contains("Schema 'Order.code' example \"usdx\": value does not match pattern '^[A-Z]+$'")
                        && msg.contains("Schema 'Order.deliveryDate' example \"2024-13-45\": value is not a valid 'date'")
                        && msg.contains("value has 3 items, more than maxItems 2")
                        && msg.contains("value contains duplicate items but uniqueItems is true")
                        && msg.contains("'[2]' is string but schema type is [integer]")
                        && msg.contains("Schema 'Order.owner' example \"prev owner\": value is string but schema type is [object]")
                        && msg.contains("'version' is string but schema type is [integer]")
                        && !msg.contains("Order.settings")
                        && msg.contains("'zip' length 7 is greater than maxLength 5")
                        && msg.contains("'kind' \"other\" is not one of [home, work]")
                        && msg.contains("Schema 'Order.discount' example 0: value 0 is not greater than exclusiveMinimum 0")
                        && msg.contains("Schema 'Order.discount' example 0.75: value 0.75 is not a multiple of 0.5")
                        && msg.contains("Parameter 'limit' (in: query) of GET /orders example \"abc\": value is string but schema type is [integer]")
                        && !msg.contains("Order.quantity")
                        && !msg.contains("Order.note")
                        && !msg.contains("Order.status")
                        && !msg.contains("Parameter 'tags'"))
        );
    }

    @Test
    void shouldReportWarnWhenOnlyExamplesViolateTheirSchema() throws Exception {
        FuzzingData data = FuzzingData.builder().openApi(parse("src/test/resources/schema-value-conformance-30.yml")).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Example values not conforming to their schema found"),
                Mockito.eq("Schema 'Order.size' example 100: value 100 is greater than exclusive maximum 100")
        );
    }

    @Test
    void shouldSkipWhenOpenApiNotAvailable() {
        linter.process(FuzzingData.builder().build());

        Mockito.verify(testCaseListener, Mockito.times(1)).skipTest(Mockito.any(), Mockito.eq("OpenAPI specification not available"));
    }

    @Test
    void shouldReturnSimpleClassNameAndDescription() {
        Assertions.assertThat(linter).hasToString("SchemaValueConformanceLinter");
        Assertions.assertThat(linter.description())
                .isEqualTo("detects default and example values that violate the type, format, length, range, pattern or item constraints of their own schema");
    }

    @Test
    void shouldHandleParsedJavaTypesMinLengthMinItemsExclusiveMaxAndNumericEnums() {
        Schema<?> uuidSchema = new Schema<>().type("string").format("uuid").example(UUID.randomUUID())
                ._default(LocalDate.of(2026, 1, 1));
        Schema<?> binarySchema = new Schema<>().type("string").format("byte").example(new byte[]{1, 2});
        Schema<?> temporalSchema = new Schema<>().type("string").format("date-time")
                .example(OffsetDateTime.now(ZoneOffset.UTC))
                ._default(Instant.EPOCH);
        Schema<?> jsonNodeSchema = new Schema<>().type("boolean").example(Json.mapper().valueToTree(true));
        Schema<?> embeddedObjSchema = new Schema<>().type("object")
                .properties(Map.of(
                        "shortStr", new Schema<>().type("string").minLength(5),
                        "numEnum", new Schema<>().type("integer")._enum(List.of(10, 20))))
                .example("{\"shortStr\":\"ab\",\"numEnum\":10}");
        Schema<?> minItemsArray = new Schema<>().type("array").minItems(3).items(new Schema<>().type("string"))
                .example(List.of("onlyOne"));
        Schema<?> oas31Bounds = new Schema<>().type("number")
                .minimum(BigDecimal.TEN)
                .exclusiveMaximumValue(BigDecimal.valueOf(20))
                .examples(List.of(BigDecimal.ONE, BigDecimal.valueOf(20)));

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("Uuid", uuidSchema)
                .addSchemas("Binary", binarySchema)
                .addSchemas("Temporal", temporalSchema)
                .addSchemas("JsonNodeBool", jsonNodeSchema)
                .addSchemas("EmbeddedObj", embeddedObjSchema)
                .addSchemas("MinItemsArray", minItemsArray)
                .addSchemas("Oas31Bounds", oas31Bounds));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.process(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Example values not conforming to their schema found"),
                Mockito.argThat((String msg) -> msg.contains("'shortStr' length 2 is less than minLength 5")
                        && msg.contains("has 1 items, less than minItems 3")
                        && msg.contains("1 is less than minimum 10")
                        && msg.contains("is not less than exclusiveMaximum 20")
                        && !msg.contains("is not one of")));
    }

    @Test
    void shouldValidateMediaTypeParameterAndHeaderExamplesIncludingRefExamplesAndComposedSchemas() {
        String openApiYaml = """
                openapi: 3.1.0
                info:
                  title: Parcel Dispatch API
                  version: "1.0.0"
                paths:
                  /parcels:
                    post:
                      parameters:
                        - name: priority
                          in: query
                          schema:
                            type: string
                            enum: [LOW, HIGH]
                          examples:
                            good:
                              value: HIGH
                            bad:
                              value: URGENT
                            externalOnly:
                              externalValue: https://example.invalid/priority.json
                        - name: filter
                          in: query
                          content:
                            application/json:
                              schema:
                                type: object
                                required: [region]
                                properties:
                                  region:
                                    type: string
                              example: {}
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/CreateParcel'
                            examples:
                              validRequest:
                                value:
                                  weightGrams: 500
                                  secretCode: "xyz"
                              missingRequired:
                                $ref: '#/components/examples/MissingWeightExample'
                          application/xml:
                            schema:
                              $ref: '#/components/schemas/CreateParcel'
                            example: "<parcel><weightGrams>500</weightGrams></parcel>"
                      responses:
                        '201':
                          description: Created
                          headers:
                            X-Rate-Remaining:
                              schema:
                                type: integer
                                minimum: 0
                              example: -5
                          content:
                            application/vnd.parcel+json:
                              schema:
                                $ref: '#/components/schemas/CreateParcel'
                              example:
                                id: "prc_1"
                                weightGrams: -10
                        '200':
                          description: Plain text
                          content:
                            text/plain:
                              schema:
                                type: string
                                minLength: 5
                              example: "ok"
                components:
                  examples:
                    MissingWeightExample:
                      value:
                        secretCode: "xyz"
                  schemas:
                    CreateParcel:
                      type: object
                      required: [id, weightGrams, secretCode]
                      properties:
                        id:
                          type: string
                          readOnly: true
                        weightGrams:
                          type: integer
                          minimum: 1
                        secretCode:
                          type: string
                          writeOnly: true
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiYaml, null, null).getOpenAPI();
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener, Mockito.times(1)).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Example values not conforming to their schema found"),
                Mockito.argThat((String msg) -> msg.contains("Parameter 'priority' (in: query) of POST /parcels example 'bad'")
                        && msg.contains("is not one of [LOW, HIGH]")
                        && msg.contains("Parameter 'filter' (in: query) of POST /parcels (application/json) example {}: value missing required property 'region'")
                        && msg.contains("Request body of POST /parcels (application/json) example 'missingRequired'")
                        && msg.contains("missing required property 'weightGrams'")
                        && msg.contains("Header 'X-Rate-Remaining' of Response '201' of POST /parcels example -5: value -5 is less than minimum 0")
                        && msg.contains("Response '201' of POST /parcels (application/vnd.parcel+json)")
                        && msg.contains("'weightGrams' -10 is less than minimum 1")
                        && msg.contains("Response '200' of POST /parcels (text/plain) example \"ok\": value length 2 is less than minLength 5")
                        && !msg.contains("validRequest")
                        && !msg.contains("externalOnly")
                        && !msg.contains("application/xml")
                        && !msg.contains("missing required property 'id'")
                        && !msg.contains("missing required property 'secretCode'")));
    }

    @Test
    void shouldResolveComponentRefHeadersExamplesAndSkipSerializedArrayExamples() {
        String openApiYaml = """
                openapi: 3.0.3
                info: { title: Ref Examples API, version: "1.0" }
                paths:
                  /items:
                    get:
                      parameters:
                        - name: tags
                          in: query
                          example: "a,b,c"
                          schema:
                            type: array
                            items: { type: string }
                      responses:
                        '200':
                          description: ok
                          headers:
                            X-Limit:
                              $ref: '#/components/headers/LimitHeader'
                          content:
                            application/json:
                              schema:
                                type: integer
                                minimum: 10
                              examples:
                                badRef:
                                  $ref: '#/components/examples/BadIntExample'
                components:
                  headers:
                    LimitHeader:
                      example: -1
                      schema:
                        type: integer
                        minimum: 0
                  examples:
                    BadIntExample:
                      value: 2
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiYaml, null, null).getOpenAPI();
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Example values not conforming to their schema found"),
                Mockito.argThat((String msg) -> msg.contains("Header 'X-Limit'")
                        && msg.contains("example 'badRef'")
                        && !msg.contains("tags")));
    }

    @Test
    void shouldSkipBinaryNonJsonUnresolvedRefsAndNullStructuresGracefully() {
        String openApiYaml = """
                openapi: 3.0.3
                info: { title: Edge Cases API, version: "1.0" }
                paths:
                  /files:
                    post:
                      parameters:
                        - name: noSchemaParam
                          in: query
                        - name: arrayNamedEx
                          in: query
                          schema:
                            type: array
                            items: { type: string }
                          examples:
                            csvForm:
                              value: "a,b"
                            missingRef:
                              $ref: '#/components/examples/DoesNotExist'
                      requestBody:
                        content:
                          application/octet-stream:
                            schema:
                              type: string
                              format: binary
                            example: "rawbytes"
                          text/plain:
                            schema:
                              type: integer
                            example: "not-string-schema"
                      responses:
                        '200':
                          description: ok
                          headers:
                            X-Missing:
                              $ref: '#/components/headers/NoSuchHeader'
                            X-NoSchema:
                              description: no schema
                            X-ArrayHeader:
                              schema:
                                type: array
                                items: { type: string }
                              example: "x,y"
                              examples:
                                csv:
                                  value: "p,q"
                components:
                  headers: {}
                  examples: {}
                """;
        OpenAPI openAPI = new OpenAPIParser().readContents(openApiYaml, null, null).getOpenAPI();
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All default and example values conform to their schemas"));
    }

    private static OpenAPI parse(String contract) throws Exception {
        return new OpenAPIParser().readContents(Files.readString(Path.of(contract)), null, null).getOpenAPI();
    }
}
