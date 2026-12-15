package com.endava.cats.fuzzer.contract;

import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.OpenApiUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@QuarkusTest
class SchemaTypeAndFormatHygieneLinterTest {
    private TestCaseListener testCaseListener;
    private CatsGlobalContext globalContext;
    private SchemaTypeAndFormatHygieneLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        globalContext = new CatsGlobalContext();
        linter = new SchemaTypeAndFormatHygieneLinter(testCaseListener, globalContext);
    }

    @Test
    void shouldSkipWhenOpenApiIsNull() {
        linter.fuzz(FuzzingData.builder().build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("OpenAPI specification not available"));
    }

    @Test
    void shouldReportInfoForCleanWellTypedUniqueSchemasAndDistinctGenericPages() {
        Schema<?> casePage = new Schema<>().type("object").properties(Map.of(
                "totalCount", new Schema<>().type("integer").minimum(BigDecimal.ZERO),
                "pageSize", new Schema<>().type("integer"),
                "items", new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/Case"))
        ));
        Schema<?> timelinePage = new Schema<>().type("object").properties(Map.of(
                "totalCount", new Schema<>().type("integer").minimum(BigDecimal.ZERO),
                "pageSize", new Schema<>().type("integer"),
                "items", new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/TimelineEntry"))
        ));
        Schema<?> enums = new Schema<>().type("object").properties(Map.of(
                "createdAt", new Schema<>().type("string").format("date-time"),
                "status", new Schema<>().type("string")._enum(List.of("OPEN", "CLOSED")),
                "priority", new Schema<>().type("integer")._enum(List.of(1, 2, 3))
        ));

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("CasePage", casePage)
                .addSchemas("TimelinePage", timelinePage)
                .addSchemas("Enums", enums));
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All schemas pass type, enum, format, and structural hygiene checks"));
    }

    @Test
    void shouldReportErrorsForTypeKeywordMismatchesDuplicateEnumsAndWrongTypedEnums() {
        Schema<?> objWithItems = new Schema<>().type("object").items(new Schema<>().type("string"));
        Schema<?> arrWithProps = new Schema<>().type("array").properties(Map.of("x", new Schema<>().type("string")));
        Schema<?> dupEnum = new Schema<>().type("string")._enum(List.of("A", "B", "A"));
        Schema<?> wrongTypedEnum = new Schema<>().type("integer")._enum(List.of(1, "not-an-int", 2.5));

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("ObjWithItems", objWithItems)
                .addSchemas("ArrWithProps", arrWithProps)
                .addSchemas("DupEnum", dupEnum)
                .addSchemas("WrongEnum", wrongTypedEnum));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Schema type or enum integrity errors found"),
                Mockito.argThat((String msg) -> msg.contains("declares type 'object' together with 'items'")
                        && msg.contains("declares type 'array' together with 'properties'")
                        && msg.contains("duplicate enum value 'A'")
                        && msg.contains("enum value 'not-an-int' does not match declared type 'integer'")
                        && msg.contains("enum value '2.5' does not match declared type 'integer'")));
    }

    @Test
    void shouldReportWarningsForFormatTyposDriftUnboundedCountsNameClashAndDuplicateSchemas() {
        Schema<?> formatHolder = new Schema<>().type("object").properties(Map.of(
                "payload", new Schema<>().type("string").format("base64"),
                "countryA", new Schema<>().type("string").format("countryCode"),
                "countryB", new Schema<>().type("string").format("country-code"),
                "pageSize", new Schema<>().type("integer").minimum(BigDecimal.valueOf(-1))
        ));
        Schema<?> clash = new Schema<>().type("object").properties(Map.of(
                "address", new Schema<>().type("string")
        ));
        Schema<?> dup1 = new Schema<>().type("object").properties(Map.of(
                "id", new Schema<>().type("string"),
                "name", new Schema<>().type("string"),
                "description", new Schema<>().type("string"),
                "enabled", new Schema<>().type("boolean")
        ));
        Schema<?> dup2 = new Schema<>().type("object").properties(Map.of(
                "id", new Schema<>().type("string"),
                "name", new Schema<>().type("string"),
                "description", new Schema<>().type("string"),
                "enabled", new Schema<>().type("boolean")
        ));
        Schema<?> smallDto1 = new Schema<>().type("object").properties(Map.of(
                "street", new Schema<>().type("string"),
                "city", new Schema<>().type("string"),
                "zip", new Schema<>().type("string")
        ));
        Schema<?> smallDto2 = new Schema<>().type("object").properties(Map.of(
                "street", new Schema<>().type("string"),
                "city", new Schema<>().type("string"),
                "zip", new Schema<>().type("string")
        ));

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("FormatHolder", formatHolder)
                .addSchemas("Address", clash)
                .addSchemas("RuleCreate", dup1)
                .addSchemas("RuleUpdate", dup2)
                .addSchemas("BillingAddress", smallDto1)
                .addSchemas("ShippingAddress", smallDto2));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Schema format or structure hygiene issues found"),
                Mockito.argThat((String msg) -> msg.contains("non-standard format 'base64'; prefer 'byte'")
                        && msg.contains("Inconsistent format spelling variants used across contract: [country-code, countryCode]")
                        && msg.contains("Numeric count/pagination property 'FormatHolder.pageSize' allows negative values")
                        && msg.contains("Component schema 'Address' declares property 'address' with the same name")
                        && msg.contains("Duplicate identical component schemas detected: [RuleCreate, RuleUpdate]")
                        && !msg.contains("BillingAddress")));
    }

    @Test
    void shouldCatchWrongTypedEnumAndObjectItemsOnRealParsedYamlSpecViaRawAst() {
        String yaml = """
                openapi: 3.0.1
                info:
                  title: Test
                  version: "1.0"
                paths: {}
                components:
                  schemas:
                    Hostile:
                      type: object
                      items:
                        type: string
                      properties:
                        wrongIntEnum:
                          type: integer
                          enum: [1, "abc", 2]
                        dupEnum:
                          type: string
                          enum: [X, X]
                """;
        OpenAPI parsed = OpenApiUtils.readOpenApiFromContents(yaml);
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());
        FuzzingData data = FuzzingData.builder().openApi(parsed).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Schema type or enum integrity errors found"),
                Mockito.argThat((String msg) -> msg.contains("declares type 'object' together with 'items'")
                        && msg.contains("enum value 'abc' does not match declared type 'integer'")
                        && msg.contains("duplicate enum value 'X'")));
    }

    @Test
    @SuppressWarnings("JavaUtilDate")
    void shouldHandleOas31TypeArraysRawEnumVariantsSampleSkippingAndDateUuidEnums() {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: OAS 3.1 Hygiene
                  version: "1.0"
                paths: {}
                components:
                  schemas:
                    ArrProps:
                      type: ["null", "array"]
                      properties:
                        extra:
                          type: string
                    BoolEnum:
                      type: boolean
                      enum: [true, "bad-bool", null]
                    NumEnum:
                      type: number
                      enum: [1, 1.0, "bad-num"]
                    ObjEnum:
                      type: object
                      enum: [{a: 1}, {a: 1}]
                    WithSample:
                      type: object
                      example:
                        type: object
                        items: { type: string }
                """;
        OpenAPI parsed = OpenApiUtils.readOpenApiFromContents(yaml);
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());
        FuzzingData data = FuzzingData.builder().openApi(parsed).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Schema type or enum integrity errors found"),
                Mockito.argThat((String msg) -> msg.contains("declares type 'array' together with 'properties'")
                        && msg.contains("bad-bool")
                        && msg.contains("bad-num")
                        && msg.contains("duplicate enum value")));

        SchemaTypeAndFormatHygieneLinter noRawLinter = new SchemaTypeAndFormatHygieneLinter(testCaseListener, null);
        Schema<?> miscEnums = new Schema<>().type("object").properties(Map.of(
                "flag", new Schema<>().type("boolean")._enum(List.of(true, "bad")),
                "ratio", new Schema<>().type("number")._enum(List.of(1.5, "bad")),
                "dates", new Schema<>().type("string")._enum(List.of(new Date(), UUID.randomUUID())),
                "count", new Schema<>().type("integer").exclusiveMinimumValue(BigDecimal.valueOf(-2))
        ));
        OpenAPI nonRawApi = new OpenAPI().components(new Components().addSchemas("Misc", miscEnums));
        FuzzingData nonRawData = FuzzingData.builder().openApi(nonRawApi).build();
        noRawLinter.fuzz(nonRawData);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(nonRawData),
                Mockito.eq("Schema type or enum integrity errors found"),
                Mockito.argThat((String msg) -> msg.contains("does not match declared type 'boolean'")
                        && msg.contains("does not match declared type 'number'")
                        && msg.contains("allows negative values")));
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("SchemaTypeAndFormatHygieneLinter");
        Assertions.assertThat(linter.description()).contains("type/keyword mismatches").contains("duplicate component schemas");
    }
}
