package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class PaginationConventionDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private PaginationConventionDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new PaginationConventionDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenPaginationMatchesAcrossContracts() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                paginatedContract("svc-a", List.of("page_number", "page_size"), false),
                paginatedContract("svc-b", List.of("page_number", "page_size"), false)), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All paginated contracts follow consistent pagination conventions"));
    }

    @Test
    void shouldReportWarnWhenPaginationParamsAndResponseStyleDrift() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                paginatedContract("svc-a", List.of("page_number", "page_size"), false),
                paginatedContract("svc-b", List.of("page_number", "page_size"), false),
                paginatedContract("svc-c", List.of("cursor", "limit"), true)), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Pagination convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("majority [page_number,page_size]")
                        && msg.contains("[cursor,limit] in [svc-c]")
                        && msg.contains("[bare-array] in [svc-c]")));
        Assertions.assertThat(linter.description()).contains("pagination");
    }

    @Test
    void shouldClassifyPaginationHeadersAndHandleNonPaginatedOrEmptyContracts() {
        Operation headerPaginated = new Operation()
                .addParametersItem(new Parameter().name("page").in("query"))
                .addParametersItem(new Parameter().name("X-Trace").in("header"))
                .responses(new ApiResponses()
                        .addApiResponse("400", new ApiResponse())
                        .addApiResponse("200", new ApiResponse().addHeaderObject("X-Total-Count", new Header())));
        OpenAPI headerApi = new OpenAPI().paths(new Paths()
                .addPathItem("/items", new PathItem().get(headerPaginated))
                .addPathItem("/nopag", new PathItem().get(new Operation()))
                .addPathItem("/post-only", new PathItem().post(new Operation())));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-hdr", Path.of("hdr.yaml"), headerApi, "3.0.3"),
                paginatedContract("svc-env", List.of("page"), false),
                new LoadedContract("svc-empty", Path.of("empty.yaml"), new OpenAPI(), "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Pagination convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("pagination-headers") && msg.contains("envelope-object")));
    }

    @Test
    void shouldDetectPaginationEnvelopePropertyNameDriftIncludingAllOfComposition() {
        Schema<?> itemsEnv = new Schema<>().type("object")
                .addProperty("items", new Schema<>().type("array").items(new Schema<>().type("string")))
                .addProperty("nextCursor", new Schema<>().type("string"));
        Schema<?> dataEnv = new Schema<>().allOf(List.of(
                new Schema<>().type("object").addProperty("data", new Schema<>().type("array").items(new Schema<>().type("string"))),
                new Schema<>().type("object").addProperty("pageToken", new Schema<>().type("string"))));

        PortfolioContext ctx = new PortfolioContext(List.of(
                paginatedContractWithSchema("svc-a", List.of("cursor", "limit"), itemsEnv),
                paginatedContractWithSchema("svc-b", List.of("cursor", "limit"), itemsEnv),
                paginatedContractWithSchema("svc-c", List.of("cursor", "limit"), dataEnv)), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Pagination convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Pagination response envelope fields")
                        && msg.contains("majority [items,nextCursor]")
                        && msg.contains("[data,pageToken] in [svc-c]")));
    }

    private static LoadedContract paginatedContract(String name, List<String> params, boolean bareArray) {
        Schema<?> respSchema = bareArray
                ? new Schema<>().type("array").items(new Schema<>().type("string"))
                : new Schema<>().type("object");
        return paginatedContractWithSchema(name, params, respSchema);
    }

    private static LoadedContract paginatedContractWithSchema(String name, List<String> params, Schema<?> respSchema) {
        Operation get = new Operation();
        params.forEach(p -> get.addParametersItem(new Parameter().name(p).in("query")));
        get.responses(new ApiResponses().addApiResponse("200", new ApiResponse().content(
                new Content().addMediaType("application/json", new MediaType().schema(respSchema)))));
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", new PathItem().get(get)));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
