package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@QuarkusTest
class ErrorEnvelopeDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private ErrorEnvelopeDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new ErrorEnvelopeDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldSkipWhenFewerThanTwoContracts() {
        linter.lint(new PortfolioContext(List.of(contract("svc-a", Map.of("code", "string"))), List.of()));

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.contains("At least 2 contracts"));
    }

    @Test
    void shouldReportInfoWhenErrorEnvelopesMatchAcrossPortfolio() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", Map.of("errorCode", "string", "message", "string")),
                contract("svc-b", Map.of("errorCode", "string", "message", "string"))), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts use a consistent error response envelope"));
    }

    @Test
    void shouldReportWarnWhenErrorEnvelopeDriftsAcrossPortfolio() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", "400", Map.of("errorCode", "string", "httpCode", "integer", "message", "string")),
                contract("svc-b", "400", Map.of("errorCode", "string", "httpCode", "integer", "message", "string")),
                contract("svc-c", "default", Map.of("code", "string", "message", "string"))), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Error envelope schema drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("majority [errorCode,httpCode,message] (2/3 contracts)")
                        && msg.contains("[code,message] in [svc-c]")));
        Assertions.assertThat(linter.description()).contains("error response envelope");
    }

    @Test
    void shouldExtractComposedAllOfErrorPropertiesAndIgnoreNonJsonOrEmptyContracts() {
        Schema<?> baseErr = new Schema<>().type("object").addProperty("code", new Schema<>().type("string"));
        Schema<?> extErr = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/BaseErr"),
                new Schema<>().type("object").addProperty("detail", new Schema<>().type("string"))));
        Operation getComposed = new Operation().responses(new ApiResponses()
                .addApiResponse("200", new ApiResponse().content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().type("object").addProperty("ok", new Schema<>().type("boolean"))))))
                .addApiResponse("500", new ApiResponse().content(new Content()
                        .addMediaType("text/plain", new MediaType().schema(new Schema<>().type("string")))
                        .addMediaType("application/problem+json", new MediaType().schema(extErr)))));
        OpenAPI apiComposed = new OpenAPI()
                .components(new Components().addSchemas("BaseErr", baseErr))
                .paths(new Paths().addPathItem("/items", new PathItem().get(getComposed)));

        LoadedContract cComposed = new LoadedContract("svc-composed", Path.of("comp.yaml"), apiComposed, "3.0.3");
        LoadedContract cEmpty = new LoadedContract("svc-empty", Path.of("empty.yaml"), new OpenAPI(), "3.0.3");
        LoadedContract cNullApi = new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3");

        linter.lint(new PortfolioContext(List.of(cComposed, cEmpty, cNullApi), List.of()));

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts use a consistent error response envelope"));
    }

    @Test
    void shouldSafelyIgnoreNullItemsMissingResponsesUnresolvedRefsAndEmptyErrorSchemas() {
        Schema<?> composedMissingRef = new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/DoesNotExist"),
                new Schema<>().type("object")));
        Operation opSparse = new Operation().responses(new ApiResponses()
                .addApiResponse("400", new ApiResponse())
                .addApiResponse("404", new ApiResponse().content(new Content()
                        .addMediaType("application/json", null)))
                .addApiResponse("422", new ApiResponse().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Missing")))))
                .addApiResponse("503", new ApiResponse().content(new Content()
                        .addMediaType("application/json", new MediaType().schema(composedMissingRef)))));

        OpenAPI apiSparse = new OpenAPI().paths(new Paths()
                .addPathItem("/nullPath", null)
                .addPathItem("/noResp", new PathItem().get(new Operation()))
                .addPathItem("/sparse", new PathItem().get(opSparse)));

        linter.lint(new PortfolioContext(List.of(
                new LoadedContract("svc-sparse", Path.of("s.yaml"), apiSparse, "3.0.3"),
                contract("svc-ok", Map.of("code", "string"))), List.of()));

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts use a consistent error response envelope"));
    }

    private static LoadedContract contract(String name, Map<String, String> errorProps) {
        return contract(name, "400", errorProps);
    }

    private static LoadedContract contract(String name, String statusCode, Map<String, String> errorProps) {
        Schema<?> errSchema = new Schema<>().type("object");
        errorProps.forEach((k, t) -> errSchema.addProperty(k, new Schema<>().type(t)));
        Operation get = new Operation().responses(new ApiResponses().addApiResponse(statusCode,
                new ApiResponse().content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/Error"))))));
        OpenAPI api = new OpenAPI()
                .components(new Components().addSchemas("Error", errSchema))
                .paths(new Paths().addPathItem("/items", new PathItem().get(get)));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
