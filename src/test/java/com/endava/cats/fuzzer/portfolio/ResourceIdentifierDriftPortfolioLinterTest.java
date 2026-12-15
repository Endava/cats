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
class ResourceIdentifierDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private ResourceIdentifierDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new ResourceIdentifierDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenResourceIdentifiersAndTypesAlignAcrossContracts() {
        OpenAPI orders = contractWithPath("/v1/customers/{customerId}/orders/{orderId}",
                pathParam("customerId", "string", "uuid"),
                pathParam("orderId", "string", "uuid"));
        OpenAPI billing = contractWithPath("/v1/customers/{customerId}/invoices/{invoiceId}",
                pathParam("customerId", "string", "uuid"),
                pathParam("invoiceId", "string", "uuid"));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("orders", Path.of("orders.yaml"), orders, "3.0.3"),
                new LoadedContract("billing", Path.of("billing.yaml"), billing, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Resource path identifier names and types are consistent across the portfolio"));
    }

    @Test
    void shouldReportWarnWhenResourceSegmentVarNameSegmentTypeAndPrimaryIdTypeDrift() {
        OpenAPI svcA = contractWithPath("/v1/customers/{customerId}", pathParam("customerId", "string", "uuid"));
        OpenAPI svcB = contractWithPath("/v1/customers/{customerId}/orders/{orderId}",
                pathParam("customerId", "string", "uuid"),
                pathParam("orderId", "string", "uuid"));
        OpenAPI svcC = contractWithPath("/v1/customers/{id}", pathParam("id", "integer", "int64"));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-c", Path.of("c.yaml"), svcC, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Resource identifier naming or type drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Resource '/customers/{...}' path variable name")
                        && msg.contains("[customerId]")
                        && msg.contains("[id] in [svc-c]")
                        && msg.contains("Resource '/customers/{...}' identifier type")
                        && msg.contains("[string:uuid]")
                        && msg.contains("[integer:int64] in [svc-c]")
                        && msg.contains("Primary resource identifier type")));
        Assertions.assertThat(linter.description()).contains("identifier");
    }

    @Test
    void shouldResolveRefPathParameterAndIgnoreNonIdWordsEndingInId() {
        Parameter refParam = new Parameter().$ref("#/components/parameters/CustomerId");
        OpenAPI svcA = new OpenAPI()
                .components(new Components().addParameters("CustomerId", pathParam("customer_id", "string", "uuid")))
                .paths(new Paths().addPathItem("/v1/customers/{customer_id}",
                        new PathItem().get(new Operation().addParametersItem(refParam))));
        OpenAPI svcB = contractWithPath("/v1/items/{grid}", pathParam("grid", "integer", "int32"));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Resource path identifier names and types are consistent across the portfolio"));
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("grid")).isFalse();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("valid")).isFalse();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("customerId")).isTrue();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("customerID")).isTrue();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("customer_id")).isTrue();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("id")).isTrue();
    }

    @Test
    void shouldHandleVersionSegmentsPathLevelParamsUntypedSchemasAndIdNameEdgeCases() {
        PathItem pathLevelOnly = new PathItem().addParametersItem(pathParam("orderId", "string", null));
        Operation opWithUntyped = new Operation()
                .addParametersItem(new Parameter().name("tenantId").in("path"))
                .addParametersItem(new Parameter().name("badId").in("path").schema(new Schema<>()))
                .addParametersItem(new Parameter().name("q").in("query").schema(new Schema<>().type("string")));

        OpenAPI svcA = new OpenAPI().paths(new Paths()
                .addPathItem("   ", new PathItem())
                .addPathItem("/nullItem", null)
                .addPathItem("/v1.2/{topId}/api/{apiId}/orders/{orderId}", pathLevelOnly)
                .addPathItem("/v1./{badVerId}/vx/{vxId}/v/{vId}/tenants/{tenantId}/{nestedId}/bad/{badId}",
                        new PathItem().get(opWithUntyped)));
        OpenAPI svcB = new OpenAPI();

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Resource path identifier names and types are consistent across the portfolio"));
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName(null)).isFalse();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("   ")).isFalse();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("order-id")).isTrue();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("VALID")).isFalse();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("VOID")).isFalse();
        Assertions.assertThat(ResourceIdentifierDriftPortfolioLinter.isIdParameterName("Id")).isTrue();
    }

    private static OpenAPI contractWithPath(String path, Parameter... params) {
        Operation get = new Operation();
        for (Parameter p : params) {
            get.addParametersItem(p);
        }
        return new OpenAPI().paths(new Paths().addPathItem(path, new PathItem().get(get)));
    }

    private static Parameter pathParam(String name, String type, String format) {
        return new Parameter().name(name).in("path").required(true)
                .schema(new Schema<>().type(type).format(format));
    }
}
