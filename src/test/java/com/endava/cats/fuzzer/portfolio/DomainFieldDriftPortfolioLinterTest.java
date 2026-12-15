package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@QuarkusTest
class DomainFieldDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private DomainFieldDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new DomainFieldDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenSharedDomainFieldsAreConsistentAndIgnoreGenericNames() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", Map.of("amount", new Schema<>().type("integer").format("int64"), "value", new Schema<>().type("string"))),
                contract("svc-b", Map.of("amount", new Schema<>().type("integer").format("int64"), "value", new Schema<>().type("integer")))),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All shared domain fields across contracts use consistent types and formats"));
    }

    @Test
    void shouldReportWarnWhenSharedDomainFieldsDriftAcrossContracts() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", Map.of("createdAt", new Schema<>().type("string").format("date-time"))),
                contract("svc-b", Map.of("createdAt", new Schema<>().type("string").format("date-time"))),
                contract("svc-c", Map.of("createdAt", new Schema<>().type("integer").format("int64")))), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Domain field type/format drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Domain field 'createdAt'")
                        && msg.contains("majority [string:date-time]")
                        && msg.contains("[integer:int64] in [svc-c]")));
        Assertions.assertThat(linter.description()).contains("domain property names");
    }

    @Test
    void shouldIgnoreNullContractUnresolvedRefsNonScalarsAndSingleContractFields() {
        Schema<?> model = new Schema<>().type("object")
                .addProperty("missingRef", new Schema<>().$ref("#/components/schemas/Missing"))
                .addProperty("nestedObj", new Schema<>().type("object"))
                .addProperty("itemsArr", new Schema<>().type("array").items(new Schema<>().type("string")))
                .addProperty("untyped", new Schema<>())
                .addProperty("---", new Schema<>().type("string"))
                .addProperty("plainCode", new Schema<>().type("string"))
                .addProperty("onlyInA", new Schema<>().type("string"));
        OpenAPI apiA = new OpenAPI().components(new Components().addSchemas("Model", model));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), apiA, "3.0.3"),
                contract("svc-b", Map.of("plainCode", new Schema<>().type("string"))),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All shared domain fields across contracts use consistent types and formats"));
    }

    private static LoadedContract contract(String name, Map<String, Schema<?>> props) {
        Schema<?> model = new Schema<>().type("object");
        props.forEach(model::addProperty);
        OpenAPI api = new OpenAPI().components(new Components().addSchemas("Model", model));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
