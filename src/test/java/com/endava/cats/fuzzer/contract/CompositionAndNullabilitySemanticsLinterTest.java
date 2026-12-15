package com.endava.cats.fuzzer.contract;

import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@QuarkusTest
class CompositionAndNullabilitySemanticsLinterTest {
    private TestCaseListener testCaseListener;
    private CatsGlobalContext globalContext;
    private CompositionAndNullabilitySemanticsLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        globalContext = new CatsGlobalContext();
        linter = new CompositionAndNullabilitySemanticsLinter(testCaseListener, globalContext);
    }

    @Test
    void shouldSkipWhenOpenApiIsNull() {
        linter.fuzz(FuzzingData.builder().build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("OpenAPI specification not available"));
    }

    @Test
    void shouldReportInfoForValidCompositionsOptionalCyclesAndOas30AllOfWithSiblings() {
        Schema<?> base = new Schema<>().type("object").properties(Map.of(
                "code", new Schema<>().type("string").minLength(2).maxLength(10),
                "amount", new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(BigDecimal.TEN)
        ));
        Schema<?> ext = new Schema<>().type("object").properties(Map.of(
                "code", new Schema<>().type("string").minLength(3).maxLength(8),
                "amount", new Schema<>().type("integer").minimum(BigDecimal.valueOf(2)).maximum(BigDecimal.valueOf(9))
        ));
        Schema<?> composed = new Schema<>().allOf(List.of(base, ext));
        Schema<?> nullableEnumOk = new Schema<>().type("string").nullable(true)._enum(Arrays.asList("A", "B", null));
        Schema<?> optionalNode = new Schema<>().type("object").properties(Map.of(
                "parent", new Schema<>().$ref("#/components/schemas/OptionalNode")
        ));

        String rawYaml = """
                openapi: 3.0.3
                components:
                  schemas:
                    Amount:
                      type: integer
                    LineItem:
                      type: object
                      properties:
                        unitAmount:
                          allOf:
                            - $ref: '#/components/schemas/Amount'
                          description: Valid OAS 3.0 workaround with sibling
                """;
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(rawYaml).orElseThrow());

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("Composed", composed)
                .addSchemas("NullableEnumOk", nullableEnumOk)
                .addSchemas("OptionalNode", optionalNode));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All schema compositions and nullable declarations are valid and consistent"));
    }

    @Test
    void shouldReportErrorsForUnsatisfiableAllOfRequiredCyclesAndInvalidNullable() {
        Schema<?> branch1 = new Schema<>().type("object").properties(Map.of(
                "id", new Schema<>().type("string").minLength(10),
                "score", new Schema<>().type("integer").minimum(BigDecimal.valueOf(50))
        ));
        Schema<?> branch2 = new Schema<>().type("object").properties(Map.of(
                "id", new Schema<>().type("integer").maxLength(5),
                "score", new Schema<>().type("integer").maximum(BigDecimal.valueOf(10))
        ));
        Schema<?> brokenAllOf = new Schema<>().allOf(List.of(branch1, branch2)).additionalProperties(false);
        Schema<?> nullableNoType = new Schema<>().nullable(true);
        Schema<?> nullableEnumMissingNull = new Schema<>().type("string").nullable(true)._enum(List.of("OPEN", "CLOSED"));

        Schema<?> nodeA = new Schema<>().type("object")
                .required(List.of("b"))
                .properties(Map.of("b", new Schema<>().$ref("#/components/schemas/NodeB")));
        Schema<?> nodeB = new Schema<>().type("object")
                .required(List.of("a"))
                .properties(Map.of("a", new Schema<>().$ref("#/components/schemas/NodeA")));
        Schema<?> inlineCycle = new Schema<>().allOf(List.of(
                new Schema<>().type("object")
                        .required(List.of("self"))
                        .properties(Map.of("self", new Schema<>().$ref("#/components/schemas/InlineCycle")))));

        OpenAPI openAPI = new OpenAPI().specVersion(SpecVersion.V30).components(new Components()
                .addSchemas("BrokenAllOf", brokenAllOf)
                .addSchemas("NullableNoType", nullableNoType)
                .addSchemas("NullableEnum", nullableEnumMissingNull)
                .addSchemas("NodeA", nodeA)
                .addSchemas("NodeB", nodeB)
                .addSchemas("InlineCycle", inlineCycle));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Unsatisfiable schema composition or invalid nullability found"),
                Mockito.argThat((String msg) -> msg.contains("combines allOf with additionalProperties: false")
                        && msg.contains("conflicting types 'string' and 'integer'")
                        && msg.contains("unsatisfiable length bounds")
                        && msg.contains("unsatisfiable numeric bounds")
                        && msg.contains("sets nullable: true without declaring a type")
                        && msg.contains("enum that does not include null")
                        && msg.contains("Required-only circular $ref cycle detected")
                        && msg.contains("InlineCycle -> InlineCycle"))
        );
    }

    @Test
    void shouldReportWarningsForNullableArrayBooleanRequiredDefaultAndSingleItemWrappers() {
        Schema<?> obj = new Schema<>().type("object")
                .required(List.of("env"))
                .properties(Map.of(
                        "env", new Schema<>().type("string")._default("LIVE"),
                        "tags", new Schema<>().type("array").nullable(true),
                        "active", new Schema<>().type("boolean").nullable(true)
                ));
        Operation get = new Operation().addParametersItem(new Parameter().name("limit").in("query").required(true)
                .schema(new Schema<>().type("integer")._default(10)));

        String rawOas30 = """
                openapi: 3.0.1
                components:
                  schemas:
                    Target:
                      type: string
                    PureAllOf:
                      allOf:
                        - $ref: '#/components/schemas/Target'
                    SingleOneOf:
                      oneOf:
                        - $ref: '#/components/schemas/Target'
                    SingleAnyOf:
                      anyOf:
                        - $ref: '#/components/schemas/Target'
                """;
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(rawOas30).orElseThrow());

        OpenAPI openAPI = new OpenAPI()
                .components(new Components().addSchemas("Obj", obj))
                .paths(new Paths().addPathItem("/items", new PathItem().get(get)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Schema composition or nullability issues found"),
                Mockito.argThat((String msg) -> msg.contains("marks property 'env' as required while also declaring a default value")
                        && msg.contains("sets nullable: true on an array")
                        && msg.contains("sets nullable: true on a boolean")
                        && msg.contains("Required parameter 'limit' (in: query) of GET /items also declares a default value")
                        && msg.contains("wraps a single $ref in allOf with no sibling keywords")
                        && msg.contains("single-item 'oneOf' wrapper")
                        && msg.contains("single-item 'anyOf' wrapper"))
        );
    }

    @Test
    void shouldWarnOnSingleItemAllOfWithSiblingsInOpenApi31() {
        String rawOas31 = """
                openapi: 3.1.0
                components:
                  schemas:
                    Target:
                      type: string
                    ObsoleteWrapper:
                      allOf:
                        - $ref: '#/components/schemas/Target'
                      description: Could be sibling directly in OAS 3.1
                """;
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(rawOas31).orElseThrow());

        OpenAPI openAPI = new OpenAPI().specVersion(SpecVersion.V31);
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Schema composition or nullability issues found"),
                Mockito.contains("OpenAPI 3.1+")
        );
    }

    @Test
    void shouldHandleInlineAllOfRequiredCyclesSingleRefAllOfPropsAndAdditionalPropertiesFalseSchema() {
        Schema<?> nodeA = new Schema<>().type("object").allOf(List.of(
                new Schema<>().type("object")
                        .required(List.of("b"))
                        .properties(Map.of("b", new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/NodeB")))))
        ));
        Schema<?> nodeB = new Schema<>().type("object")
                .required(List.of("a"))
                .properties(Map.of("a", new Schema<>().$ref("#/components/schemas/NodeA")));
        Schema<?> closed1 = new Schema<>().type("object")
                .additionalProperties(new Schema<>().booleanSchemaValue(false))
                .properties(Map.of("p1", new Schema<>().type("string")));
        Schema<?> closed2 = new Schema<>().type("object")
                .properties(Map.of("p2", new Schema<>().type("string")));
        Schema<?> badClosed = new Schema<>().allOf(List.of(closed1, closed2));

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("NodeA", nodeA)
                .addSchemas("NodeB", nodeB)
                .addSchemas("BadClosed", badClosed));
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Unsatisfiable schema composition or invalid nullability found"),
                Mockito.argThat((String msg) -> msg.contains("Required-only circular $ref cycle detected")));
    }

    @Test
    void shouldHandleNumberIntegerNarrowingNullableBreakCycleAndRawExampleSkip() {
        String rawWithExample = """
                openapi: 3.0.3
                components:
                  schemas:
                    InlineAllOf:
                      allOf:
                        - type: object
                          properties:
                            a:
                              type: string
                    SampleHolder:
                      type: object
                      example:
                        oneOf:
                          - x: 1
                """;
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(rawWithExample).orElseThrow());

        Schema<?> nullableBreak = new Schema<>().type("object")
                .required(List.of("self"))
                .properties(Map.of("self", new Schema<>().$ref("#/components/schemas/NullableBreak").nullable(true)));
        Schema<?> narrowed = new Schema<>().allOf(List.of(
                new Schema<>().type("object").properties(Map.of(
                        "qty", new Schema<>().type("number").minimum(BigDecimal.ONE),
                        "tag", new Schema<>().minLength(2))),
                new Schema<>().type("object").properties(Map.of(
                        "qty", new Schema<>().type("integer").maximum(BigDecimal.TEN),
                        "tag", new Schema<>().type("string").maxLength(10)))
        ));
        Schema<?> refAllOfA = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/RefAllOfB")));
        Schema<?> refAllOfB = new Schema<>().allOf(List.of(new Schema<>().$ref("#/components/schemas/RefAllOfA")));

        OpenAPI openAPI = new OpenAPI().components(new Components()
                .addSchemas("NullableBreak", nullableBreak)
                .addSchemas("Narrowed", narrowed)
                .addSchemas("RefAllOfA", refAllOfA)
                .addSchemas("RefAllOfB", refAllOfB));
        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Unsatisfiable schema composition or invalid nullability found"),
                Mockito.contains("RefAllOfA"));
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("CompositionAndNullabilitySemanticsLinter");
        Assertions.assertThat(linter.description()).contains("allOf").contains("nullable");
    }
}
