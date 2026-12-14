package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class StandardHeaderDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private StandardHeaderDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new StandardHeaderDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenTracingAndIdempotencyHeadersMatch() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", "X-XE-CorrelationId", "X-XE-IdempotencyKey", true),
                contract("svc-b", "X-XE-CorrelationId", "X-XE-IdempotencyKey", true)), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts use consistent tracing and idempotency header definitions"));
    }

    @Test
    void shouldReportWarnWhenStandardHeadersDriftInNameOrRequiredness() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", "X-XE-CorrelationId", "X-XE-IdempotencyKey", true),
                contract("svc-b", "X-XE-CorrelationId", "X-XE-IdempotencyKey", true),
                contract("svc-c", "X-Correlation-Id", "Idempotency-Key", false)), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Standard platform header drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Tracing header convention")
                        && msg.contains("X-Correlation-Id")
                        && msg.contains("Idempotency header convention")
                        && msg.contains("Idempotency-Key")));
        Assertions.assertThat(linter.description()).contains("tracing and idempotency headers");
    }

    @Test
    void shouldHandleUntypedHeadersNonHeaderParamsAndEmptyContracts() {
        Operation op = new Operation()
                .addParametersItem(new Parameter().name("q").in("query"))
                .addParametersItem(new Parameter().name(" ").in("header"))
                .addParametersItem(new Parameter().name("X-Request-Id").in("header").required(false))
                .addParametersItem(new Parameter().name("Idempotency-Key").in("header").required(true)
                        .schema(new Schema<>().type("string")));
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", new PathItem().post(op)));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-untyped", Path.of("u.yaml"), api, "3.0.3"),
                contract("svc-typed", "X-Request-Id", "Idempotency-Key", true),
                new LoadedContract("svc-empty", Path.of("e.yaml"), new OpenAPI(), "3.0.3"),
                new LoadedContract("svc-null", Path.of("n.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Standard platform header drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("untyped, optional") && msg.contains("string, required")));
    }

    private static LoadedContract contract(String name, String traceHeader, String idempHeader, boolean required) {
        Operation post = new Operation()
                .addParametersItem(new Parameter().name(traceHeader).in("header").required(required)
                        .schema(new Schema<>().type("string").format("uuid")))
                .addParametersItem(new Parameter().name(idempHeader).in("header").required(required)
                        .schema(new Schema<>().type("string").format("uuid")));
        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", new PathItem().post(post)));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
