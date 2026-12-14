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
import java.util.Arrays;
import java.util.List;

@QuarkusTest
class SharedEnumDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private SharedEnumDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new SharedEnumDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenSharedEnumsAlignAndGenericStatusEnumsDiffer() {
        Schema<Object> orderStatusA = enumSchema("PENDING", "PAID", "CANCELED");
        Schema<Object> orderStatusB = enumSchema("CANCELED", "PENDING", "PAID");
        Schema<?> dtoA = new Schema<>().type("object").addProperty("status", enumSchema("OPEN", "CLOSED"));
        Schema<?> dtoB = new Schema<>().type("object").addProperty("status", enumSchema("DRAFT", "PUBLISHED"));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("orders", Path.of("orders.yaml"), new OpenAPI().components(
                        new Components().addSchemas("OrderStatus", orderStatusA).addSchemas("Order", dtoA)), "3.0.3"),
                new LoadedContract("billing", Path.of("billing.yaml"), new OpenAPI().components(
                        new Components().addSchemas("OrderStatus", orderStatusB).addSchemas("Invoice", dtoB)), "3.0.3")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All shared component enums and domain enum fields are consistent across the portfolio"));
    }

    @Test
    void shouldReportWarnOnComponentEnumAndDomainFieldEnumDrift() {
        Schema<Object> statusOk = enumSchema("PENDING", "PAID", "CANCELED");
        Schema<Object> statusTypo = enumSchema("PENDING", "PAID", "CANCELLED");

        Schema<?> paymentA = new Schema<>().type("object")
                .addProperty("orderStatus", new Schema<>().$ref("#/components/schemas/OrderStatus"))
                .addProperty("currency", enumSchema("USD", "EUR", "GBP"));
        Schema<?> paymentB = new Schema<>().type("object")
                .addProperty("orderStatus", new Schema<>().$ref("#/components/schemas/OrderStatus"))
                .addProperty("currency", enumSchema("USD", "EUR", "GBP"));
        Schema<?> paymentC = new Schema<>().type("object")
                .addProperty("orderStatus", new Schema<>().$ref("#/components/schemas/OrderStatus"))
                .addProperty("currency", enumSchema("USD", "EUR", "RON"));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), new OpenAPI().components(
                        new Components().addSchemas("OrderStatus", statusOk).addSchemas("Payment", paymentA)), "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), new OpenAPI().components(
                        new Components().addSchemas("OrderStatus", statusOk).addSchemas("Payment", paymentB)), "3.0.3"),
                new LoadedContract("svc-c", Path.of("c.yaml"), new OpenAPI().components(
                        new Components().addSchemas("OrderStatus", statusTypo).addSchemas("Payment", paymentC)), "3.0.3")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Shared enum value drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Shared component enum 'OrderStatus'")
                        && msg.contains("missing [CANCELED]")
                        && msg.contains("extra [CANCELLED]")
                        && msg.contains("Shared domain enum field 'currency'")
                        && msg.contains("missing [GBP]")
                        && msg.contains("extra [RON]")
                        && !msg.contains("Shared domain enum field 'orderStatus'")));
        Assertions.assertThat(linter.description()).contains("enum");
    }

    @Test
    void shouldDetectInlineVsComponentRefEnumDriftAndHandleNullSpec() {
        Schema<Object> componentEnum = enumSchema("CARD", "BANK_TRANSFER");
        Schema<?> refUser = new Schema<>().type("object")
                .addProperty("paymentMethod", new Schema<>().$ref("#/components/schemas/PaymentMethod"));
        Schema<?> inlineUser = new Schema<>().type("object")
                .addProperty("paymentMethod", enumSchema("CARD", "CRYPTO"));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), new OpenAPI().components(
                        new Components().addSchemas("PaymentMethod", componentEnum).addSchemas("Checkout", refUser)), "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), new OpenAPI().components(
                        new Components().addSchemas("Billing", inlineUser)), "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Shared enum value drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Shared domain enum field 'paymentMethod'")
                        && msg.contains("baseline")));
    }

    private static Schema<Object> enumSchema(String... values) {
        Schema<Object> schema = new Schema<>();
        schema.setType("string");
        schema.setEnum(Arrays.asList((Object[]) values));
        return schema;
    }
}
