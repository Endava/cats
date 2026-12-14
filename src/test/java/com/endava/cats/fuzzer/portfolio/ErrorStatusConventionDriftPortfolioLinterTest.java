package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class ErrorStatusConventionDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private ErrorStatusConventionDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new ErrorStatusConventionDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenErrorStatusAndMediaTypeConventionsMatch() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", List.of("400", "422"), "application/json"),
                contract("svc-b", List.of("400", "422"), "application/json")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts follow consistent error status code and media type conventions"));
    }

    @Test
    void shouldReportWarnWhenValidationCodesAndErrorMediaTypesDrift() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", List.of("400", "422"), "application/json"),
                contract("svc-b", List.of("400", "422"), "application/json"),
                contract("svc-c", List.of("400"), "application/problem+json")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Error status code or error media type convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("majority [400+422] (2/3 contracts)")
                        && msg.contains("[400-only] in [svc-c]")
                        && msg.contains("[application/problem+json] in [svc-c]")));
        Assertions.assertThat(linter.description()).contains("400 vs 422");
    }

    @Test
    void shouldHandle422OnlyDefault5xxEmptyAndNullContracts() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-422", List.of("422", "500"), "application/problem+json"),
                contract("svc-default", List.of("200", "default"), "application/json"),
                new LoadedContract("svc-empty", Path.of("empty.yaml"), new OpenAPI(), "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Error status code or error media type convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("application/problem+json")
                        && msg.contains("application/json")));
    }

    private static LoadedContract contract(String name, List<String> codes, String mediaType) {
        ApiResponses responses = new ApiResponses();
        for (String code : codes) {
            responses.addApiResponse(code, new ApiResponse().content(new Content().addMediaType(mediaType, new MediaType())));
        }
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", new PathItem().post(new Operation().responses(responses))));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
