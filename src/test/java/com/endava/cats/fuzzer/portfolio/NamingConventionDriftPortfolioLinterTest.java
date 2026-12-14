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
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class NamingConventionDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private NamingConventionDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new NamingConventionDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenNamingConventionsMatchAcrossContracts() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", "/payment-links", "page_size", "firstName", "ACTIVE_USER"),
                contract("svc-b", "/merchant-orders", "sort_by", "lastName", "PENDING_REVIEW"),
                contract("svc-c", "/orders", "limit", "status", "active")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts follow consistent naming conventions for paths, query params, properties, and enums"));
    }

    @Test
    void shouldReportWarnWhenPathQueryPropertyOrEnumCasingDrifts() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", "/payment-links", "page_size", "firstName", "ACTIVE_USER"),
                contract("svc-b", "/merchant-orders", "sort_by", "lastName", "PENDING_REVIEW"),
                contract("svc-c", "/payment_links", "pageSize", "first_name", "activeUser")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Naming convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Path segment casing")
                        && msg.contains("Query parameter casing")
                        && msg.contains("JSON property casing")
                        && msg.contains("String enum casing")
                        && msg.contains("[svc-c]")));
        Assertions.assertThat(linter.description()).contains("naming convention drift");
    }

    @Test
    void shouldClassifyPascalKebabUpperSnakeAndHandleNullOrEmptyContracts() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-pascal", "/PaymentOrders/{orderId}", "PageSize", "FirstName", "ActiveUser"),
                contract("svc-kebab", "/payment-orders", "page-size", "first-name", "active-user"),
                new LoadedContract("svc-empty", Path.of("empty.yaml"), new OpenAPI(), "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Naming convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("PascalCase") && msg.contains("kebab-case")));
    }

    private static LoadedContract contract(String name, String path, String queryParam, String propName, String enumVal) {
        Schema<?> model = new Schema<>().type("object")
                .addProperty(propName, new Schema<>().type("string")._enum(List.of(enumVal)));
        Operation get = new Operation().addParametersItem(new Parameter().name(queryParam).in("query"));
        OpenAPI api = new OpenAPI()
                .components(new Components().addSchemas("Model", model))
                .paths(new Paths().addPathItem(path, new PathItem().get(get)));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
