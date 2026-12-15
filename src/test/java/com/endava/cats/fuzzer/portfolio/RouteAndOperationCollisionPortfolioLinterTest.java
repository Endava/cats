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
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@QuarkusTest
class RouteAndOperationCollisionPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private RouteAndOperationCollisionPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new RouteAndOperationCollisionPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenRoutesAndOperationIdsAreDisjointAcrossContracts() {
        OpenAPI ordersApi = new OpenAPI()
                .addServersItem(new Server().url("https://api.example.com/orders"))
                .paths(new Paths()
                        .addPathItem("/health", new PathItem().get(new Operation().operationId("getOrdersHealth")))
                        .addPathItem("/v1/orders/{orderId}", new PathItem().get(new Operation().operationId("getOrder"))));
        OpenAPI billingApi = new OpenAPI()
                .addServersItem(new Server().url("https://api.example.com/billing"))
                .paths(new Paths()
                        .addPathItem("/health", new PathItem().get(new Operation().operationId("getBillingHealth")))
                        .addPathItem("/v1/invoices/{invoiceId}", new PathItem().get(new Operation().operationId("getInvoice"))));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("orders", Path.of("orders.yaml"), ordersApi, "3.0.3"),
                new LoadedContract("billing", Path.of("billing.yaml"), billingApi, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("No route, path template, or operationId collisions detected across the portfolio"));
    }

    @Test
    void shouldReportWarnOnExactRouteAmbiguousTemplateAndOperationIdCollisions() {
        OpenAPI svcA = new OpenAPI()
                .addServersItem(new Server().url("https://api.example.com/v1"))
                .paths(new Paths()
                        .addPathItem("/users/{id}", new PathItem().get(new Operation().operationId("getUser")))
                        .addPathItem("/orders/{orderId}/status", new PathItem().get(new Operation().operationId("getOrderStatus"))));
        OpenAPI svcB = new OpenAPI()
                .addServersItem(new Server().url("https://api.example.com/v1/"))
                .paths(new Paths()
                        .addPathItem("/users/{userId}/", new PathItem().get(new Operation().operationId("getUser")))
                        .addPathItem("/orders/summary/{period}", new PathItem().get(new Operation().operationId("getOrderSummary"))));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Cross-contract route or operationId collisions detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Route collision on 'GET /v1/users/{}'")
                        && msg.contains("Ambiguous cross-contract routes on GET")
                        && msg.contains("Duplicate operationId 'getUser'")));
        Assertions.assertThat(linter.description()).contains("operationIds").contains("routes");
    }

    @Test
    void shouldNotFlagRouteCollisionAcrossDistinctServiceHostsWhileStillFlaggingDuplicateOperationId() {
        OpenAPI orders = new OpenAPI()
                .addServersItem(new Server().url("https://orders.acme.com/v1"))
                .paths(new Paths().addPathItem("/health", new PathItem().get(new Operation().operationId("healthCheck"))));
        OpenAPI billing = new OpenAPI()
                .addServersItem(new Server().url("https://billing.acme.com/v1"))
                .paths(new Paths().addPathItem("/health", new PathItem().get(new Operation().operationId("healthCheck"))));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("orders", Path.of("orders.yaml"), orders, "3.0.3"),
                new LoadedContract("billing", Path.of("billing.yaml"), billing, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Cross-contract route or operationId collisions detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Duplicate operationId 'healthCheck'")
                        && !msg.contains("Route collision")));
    }

    @Test
    void shouldPreferNonLocalServerBasePathAndHandleNullOrEmptySpecs() {
        OpenAPI svcA = new OpenAPI()
                .addServersItem(new Server().url("http://localhost:8080"))
                .addServersItem(new Server().url("https://{env}.example.com/payments"))
                .paths(new Paths().addPathItem("/health", new PathItem().get(new Operation().operationId("paymentsHealth"))));
        OpenAPI svcB = new OpenAPI()
                .addServersItem(new Server().url("/billing"))
                .paths(new Paths().addPathItem("/health", new PathItem().get(new Operation().operationId("billingHealth"))));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("No route, path template, or operationId collisions detected across the portfolio"));
    }

    @Test
    void shouldCoverAmbiguityEdgeCasesServerUrlFallbacksAndQueryFragmentStripping() {
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.areMutuallyAmbiguous(List.of(), List.of())).isFalse();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.areMutuallyAmbiguous(List.of("a"), List.of("a", "b"))).isFalse();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.areMutuallyAmbiguous(List.of("a", "{}"), List.of("b", "{}"))).isFalse();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.areMutuallyAmbiguous(List.of("a", "{}"), List.of("a", "b"))).isFalse();

        List<Server> fallbackServers = new ArrayList<>();
        fallbackServers.add(null);
        fallbackServers.add(new Server().url("   "));
        fallbackServers.add(new Server().url("http://127.0.0.1:9000/api?k=v#frag"));
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.resolvePrimaryServer(null).basePath()).isEmpty();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.resolvePrimaryServer(List.of()).basePath()).isEmpty();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.resolvePrimaryServer(List.of(new Server().url("   "))).basePath()).isEmpty();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.resolvePrimaryServer(fallbackServers).basePath()).isEqualTo("/api");
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.resolvePrimaryServer(List.of(new Server().url("https://[bad"))).basePath()).isEmpty();
        Assertions.assertThat(RouteAndOperationCollisionPortfolioLinter.resolvePrimaryServer(List.of(new Server().url("https://api.acme.com"))).host())
                .isEqualTo("api.acme.com");

        OpenAPI svcA = new OpenAPI()
                .addServersItem(new Server().url("https://api.acme.com"))
                .paths(new Paths()
                        .addPathItem("   ", new PathItem().get(new Operation()))
                        .addPathItem("/null", null)
                        .addPathItem("/items?a=1#top", new PathItem().get(new Operation().operationId("listItems"))));
        OpenAPI svcB = new OpenAPI().paths(new Paths()
                .addPathItem("/items", new PathItem().get(new Operation())));

        linter.lint(new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3")), List.of()));

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("No route, path template, or operationId collisions detected across the portfolio"));
    }
}
