package com.endava.cats.fuzzer.contract;

import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.raw.RawOpenApiLoader;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.OpenApiUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

@QuarkusTest
class ParameterIntegrityAndSerializationLinterTest {
    private TestCaseListener testCaseListener;
    private CatsGlobalContext globalContext;
    private ParameterIntegrityAndSerializationLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        globalContext = new CatsGlobalContext();
        linter = new ParameterIntegrityAndSerializationLinter(testCaseListener, globalContext);
    }

    @Test
    void shouldSkipWhenOperationNotPresent() {
        linter.fuzz(FuzzingData.builder().path("/items").method(HttpMethod.GET).build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("Operation not present"));
    }

    @Test
    void shouldReportInfoForUniqueValidParametersAndExplicitSerialization() {
        Parameter pathOverrideBase = new Parameter().name("status").in("query")
                .style(Parameter.StyleEnum.FORM).explode(true)
                .schema(new Schema<>().type("array").items(new Schema<>().type("string")));
        Parameter opOverride = new Parameter().name("status").in("query")
                .style(Parameter.StyleEnum.FORM).explode(true)
                .schema(new Schema<>().type("array").items(new Schema<>().type("string")));
        Parameter filterObj = new Parameter().name("filter").in("query")
                .style(Parameter.StyleEnum.DEEPOBJECT)
                .schema(new Schema<>().type("object"));
        Parameter jsonQuery = new Parameter().name("advanced").in("query")
                .content(new Content().addMediaType("application/json", new MediaType().schema(new Schema<>().type("object"))));
        Parameter customHeader = new Parameter().name("X-Request-Id").in("header")
                .style(Parameter.StyleEnum.SIMPLE).schema(new Schema<>().type("string"));
        Parameter exportFormat = new Parameter().name("format").in("query")
                .description("Export file format: CSV or JSON")
                .schema(new Schema<>().type("string")._enum(List.of("CSV", "JSON")));

        Operation get = new Operation().parameters(List.of(opOverride, filterObj, jsonQuery, customHeader, exportFormat));
        PathItem pathItem = new PathItem().parameters(List.of(pathOverrideBase)).get(get);
        FuzzingData data = FuzzingData.builder().path("/items").method(HttpMethod.GET)
                .pathItem(pathItem).openApi(new OpenAPI()).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All parameters are unique, valid, and explicitly serialized"));
    }

    @Test
    void shouldReportErrorsForDuplicateParamsForbiddenHeadersAndInvalidStyles() {
        Operation get = new Operation().parameters(List.of(
                new Parameter().name("id").in("query").schema(new Schema<>().type("string")),
                new Parameter().name("id").in("query").schema(new Schema<>().type("string")),
                new Parameter().name("Authorization").in("header").schema(new Schema<>().type("string")),
                new Parameter().name("Content-Type").in("header").schema(new Schema<>().type("string")),
                new Parameter().name("Accept").in("header").schema(new Schema<>().type("string")),
                new Parameter().name("X-Trace").in("header").style(Parameter.StyleEnum.FORM).schema(new Schema<>().type("string"))
        ));
        PathItem pathItem = new PathItem().parameters(List.of(
                new Parameter().name("X-Dup").in("header").schema(new Schema<>().type("string")),
                new Parameter().name("x-dup").in("header").schema(new Schema<>().type("string"))
        )).get(get);

        FuzzingData data = FuzzingData.builder().path("/items").method(HttpMethod.GET)
                .pathItem(pathItem).openApi(new OpenAPI()).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Invalid parameter declarations found"),
                Mockito.argThat((String msg) -> msg.contains("Duplicate path-level parameter 'x-dup'")
                        && msg.contains("Duplicate operation-level parameter 'id'")
                        && msg.contains("Header parameter 'Authorization' is forbidden")
                        && msg.contains("Header parameter 'Content-Type' is forbidden")
                        && msg.contains("Header parameter 'Accept' is forbidden")
                        && msg.contains("uses invalid style 'form'")));
    }

    @Test
    void shouldReportWarningsForImplicitArraySerializationObjectQueryAndCsvString() {
        Operation get = new Operation().parameters(List.of(
                new Parameter().name("statuses").in("query")
                        .schema(new Schema<>().type("array").items(new Schema<>().type("string"))),
                new Parameter().name("filter").in("query")
                        .schema(new Schema<>().type("object")),
                new Parameter().name("tags").in("query")
                        .description("Comma-separated list of tags")
                        .schema(new Schema<>().type("string"))
        ));
        FuzzingData data = FuzzingData.builder().path("/orders").method(HttpMethod.GET)
                .pathItem(new PathItem().get(get)).openApi(new OpenAPI()).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Parameter serialization issues found"),
                Mockito.argThat((String msg) -> msg.contains("Array query parameter 'statuses' omits explicit 'style' and/or 'explode'")
                        && msg.contains("Object query parameter 'filter' should declare style: deepObject")
                        && msg.contains("Query parameter 'tags' describes comma-separated values as a string")));
    }

    @Test
    void shouldDetectOmittedStyleExplodeOnRealParsedYamlSpecDespiteSwaggerParserDefaults() {
        String yaml = """
                openapi: 3.0.1
                info:
                  title: Test
                  version: "1.0"
                paths:
                  /events:
                    get:
                      parameters:
                        - name: statuses
                          in: query
                          schema:
                            type: array
                            items:
                              type: string
                      responses:
                        '200':
                          description: ok
                """;
        OpenAPI parsed = OpenApiUtils.readOpenApiFromContents(yaml);
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());
        FuzzingData data = FuzzingData.builder()
                .path("/events").method(HttpMethod.GET)
                .pathItem(parsed.getPaths().get("/events"))
                .openApi(parsed)
                .build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Parameter serialization issues found"),
                Mockito.contains("Array query parameter 'statuses' omits explicit 'style' and/or 'explode'"));
    }

    @Test
    void shouldReportDeepObjectExplodeFalseAndResolveRawRefAndPathLevelParameters() {
        String yaml = """
                openapi: 3.0.1
                info:
                  title: Ref Params
                  version: "1.0"
                paths:
                  /search:
                    parameters:
                      - $ref: '#/components/parameters/TagsParam'
                    get:
                      parameters:
                        - name: filter
                          in: query
                          style: deepObject
                          explode: false
                          schema:
                            type: object
                        - name: untyped
                          in: query
                      responses:
                        '200':
                          description: ok
                components:
                  parameters:
                    TagsParam:
                      name: tags
                      in: query
                      style: form
                      explode: true
                      schema:
                        type: array
                        items:
                          type: string
                """;
        OpenAPI openAPI = OpenApiUtils.readOpenApiFromContents(yaml);
        globalContext.setRawOpenApiDocument(RawOpenApiLoader.loadFromContent(yaml).orElseThrow());
        FuzzingData data = FuzzingData.builder()
                .path("/search").method(HttpMethod.GET)
                .pathItem(openAPI.getPaths().get("/search")).openApi(openAPI).build();

        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Invalid parameter declarations found"),
                Mockito.contains("deepObject' with explode: false"));

        ParameterIntegrityAndSerializationLinter noCtxLinter = new ParameterIntegrityAndSerializationLinter(testCaseListener, null);
        Operation blankParamOp = new Operation().parameters(List.of(new Parameter().name("").in("query")));
        FuzzingData blankData = FuzzingData.builder()
                .path("/blank").method(HttpMethod.GET)
                .pathItem(new PathItem().get(blankParamOp)).openApi(new OpenAPI()).build();
        noCtxLinter.fuzz(blankData);
        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(blankData),
                Mockito.eq("All parameters are unique, valid, and explicitly serialized"));
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("ParameterIntegrityAndSerializationLinter");
        Assertions.assertThat(linter.description()).contains("Authorization").contains("serialization");
    }
}
