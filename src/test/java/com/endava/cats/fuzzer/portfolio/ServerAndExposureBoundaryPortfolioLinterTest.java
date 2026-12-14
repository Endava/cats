package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.servers.ServerVariable;
import io.swagger.v3.oas.models.servers.ServerVariables;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class ServerAndExposureBoundaryPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private ServerAndExposureBoundaryPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new ServerAndExposureBoundaryPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenPerServiceSubdomainsAndPublicRoutesAlign() {
        OpenAPI orders = apiWithServer("https://orders.example.com/v1", "/orders");
        OpenAPI billing = apiWithServer("https://billing.example.com/v1", "/invoices");

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("orders", Path.of("orders.yaml"), orders, "3.0.3"),
                new LoadedContract("billing", Path.of("billing.yaml"), billing, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Server URLs, gateway hosts, and route exposure boundaries are consistent across the portfolio"));
    }

    @Test
    void shouldReportWarnOnLocalhostInternalDnsGatewayHostOutlierAndInternalRouteLeak() {
        OpenAPI svcA = apiWithServer("https://api.acme.com/orders", "/v1/orders");
        OpenAPI svcB = apiWithServer("https://api.acme.com/billing", "/v1/invoices");
        OpenAPI svcC = new OpenAPI()
                .addServersItem(new Server().url("https://payments.acme.com/v1"))
                .addServersItem(new Server().url("http://localhost:8080"))
                .addServersItem(new Server().url("https://payments.svc.cluster.local/v1"))
                .paths(new Paths()
                        .addPathItem("/v1/payments", new PathItem().get(new Operation()))
                        .addPathItem("/actuator/health", new PathItem().get(new Operation()))
                        .addPathItem("/internal/reconcile", new PathItem().post(new Operation())));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-c", Path.of("c.yaml"), svcC, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Server topology or exposure boundary drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Server URL transport convention")
                        && msg.contains("localhost")
                        && msg.contains("internal DNS")
                        && msg.contains("Server gateway host")
                        && msg.contains("api.acme.com")
                        && msg.contains("payments.acme.com")
                        && msg.contains("Internal/operational route exposure")
                        && msg.contains("/actuator/health")
                        && msg.contains("/internal/reconcile")));
        Assertions.assertThat(linter.description()).contains("gateway host").contains("internal/admin route");
    }

    @Test
    void shouldDetectInsecureProtocolVariableAndNotFlagAllInternalPortfolio() {
        Server varServer = new Server()
                .url("{scheme}://api.acme.com/v1")
                .variables(new ServerVariables().addServerVariable("scheme",
                        new ServerVariable()._default("http")._enum(List.of("http", "https"))));
        OpenAPI svcA = apiWithServer("https://api.acme.com/v1", "/internal/jobs");
        OpenAPI svcB = new OpenAPI()
                .addServersItem(varServer)
                .paths(new Paths().addPathItem("/internal/sync", new PathItem().get(new Operation())));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Server topology or exposure boundary drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("http protocol variable")
                        && !msg.contains("Internal/operational route exposure")));
    }

    @Test
    void shouldExtractConcreteGatewayHostWhenTemplateVariableIsOnlyInServerPath() {
        OpenAPI svcA = apiWithServer("https://api.acme.com/{version}/orders", "/orders");
        OpenAPI svcB = apiWithServer("https://api.acme.com/{version}/billing", "/invoices");
        OpenAPI svcC = apiWithServer("https://payments.acme.com/v1", "/payments");

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-c", Path.of("c.yaml"), svcC, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Server topology or exposure boundary drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Server gateway host")
                        && msg.contains("majority [api.acme.com] (2/3 contracts)")
                        && msg.contains("[payments.acme.com] in [svc-c]")));
    }

    private static OpenAPI apiWithServer(String url, String path) {
        return new OpenAPI()
                .addServersItem(new Server().url(url))
                .paths(new Paths().addPathItem(path, new PathItem().get(new Operation())));
    }
}
