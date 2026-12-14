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

@QuarkusTest
class SharedComponentSchemaDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private SharedComponentSchemaDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new SharedComponentSchemaDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenOpenApiVersionFamilyAndSharedSchemasAlign() {
        Schema<?> amt1 = amountSchema("integer", "int64");
        Schema<?> amt2 = amountSchema("integer", "int64");
        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), new OpenAPI().components(new Components().addSchemas("Amount", amt1)), "3.0.1"),
                new LoadedContract("svc-b", Path.of("b.yaml"), new OpenAPI().components(new Components().addSchemas("Amount", amt2)), "3.0.3")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("OpenAPI spec versions and shared component schemas are consistent across the portfolio"));
    }

    @Test
    void shouldReportWarnWhenVersionFamilyOrSharedComponentSchemaDrifts() {
        Schema<?> amtInt = amountSchema("integer", "int64");
        Schema<?> amtNum = amountSchema("number", "double");
        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), new OpenAPI().components(new Components().addSchemas("Amount", amtInt)), "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), new OpenAPI().components(new Components().addSchemas("Amount", amtInt)), "3.0.1"),
                new LoadedContract("svc-c", Path.of("c.yaml"), new OpenAPI().components(new Components().addSchemas("Amount", amtNum)), "3.1.0")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("OpenAPI version or shared component schema drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("OpenAPI specification version: majority [3.0] (2/3 contracts)")
                        && msg.contains("[3.1] in [svc-c]")
                        && msg.contains("Shared component schema 'Amount'")
                        && msg.contains("changed [value (number:double* vs integer:int64*)]")));
        Assertions.assertThat(linter.description()).contains("OpenAPI version").contains("component schemas");
    }

    @Test
    void shouldDescribeMissingExtraChangedRefArrayAndTiedBaselineSchemaDiffs() {
        Schema<?> base = new Schema<>().type("object")
                .required(List.of("id"))
                .addProperty("id", new Schema<>().type("string"))
                .addProperty("owner", new Schema<>().$ref("#/components/schemas/User"))
                .addProperty("tags", new Schema<>().type("array").items(new Schema<>().type("string")))
                .addProperty("refs", new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/Tag")))
                .addProperty("removedField", new Schema<>().type("integer"));
        Schema<?> outlier = new Schema<>().type("object")
                .addProperty("id", new Schema<>().type("integer"))
                .addProperty("owner", new Schema<>().$ref("#/components/schemas/User"))
                .addProperty("tags", new Schema<>().type("array").items(new Schema<>().type("string")))
                .addProperty("refs", new Schema<>().type("array").items(new Schema<>().$ref("#/components/schemas/Tag")))
                .addProperty("addedField", new Schema<>());

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"),
                        new OpenAPI().components(new Components().addSchemas("Order", base).addSchemas("Empty", new Schema<>().type("string"))), "3"),
                new LoadedContract("svc-b", Path.of("b.yaml"),
                        new OpenAPI().components(new Components().addSchemas("Order", outlier)), "")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("OpenAPI version or shared component schema drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("baseline")
                        && msg.contains("missing")
                        && msg.contains("extra")
                        && msg.contains("changed")));
    }

    @Test
    void shouldFlattenAllOfComposedSchemasAndDetectAdditionalPropertiesPostureDrift() {
        Schema<?> baseEntity = new Schema<>().type("object")
                .required(List.of("id"))
                .addProperty("id", new Schema<>().type("string").format("uuid"));
        Schema<?> composedA = new Schema<>()
                .allOf(List.of(
                        new Schema<>().$ref("#/components/schemas/BaseEntity"),
                        new Schema<>().type("object").addProperty("total", new Schema<>().type("integer").format("int64"))))
                .additionalProperties(false);
        Schema<?> composedB = new Schema<>()
                .allOf(List.of(
                        new Schema<>().$ref("#/components/schemas/BaseEntity"),
                        new Schema<>().type("object").addProperty("total", new Schema<>().type("number").format("double"))));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), new OpenAPI().components(
                        new Components().addSchemas("BaseEntity", baseEntity).addSchemas("Order", composedA)), "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), new OpenAPI().components(
                        new Components().addSchemas("BaseEntity", baseEntity).addSchemas("Order", composedB)), "3.0.3")),
                List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("OpenAPI version or shared component schema drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Shared component schema 'Order'")
                        && msg.contains("total (number:double vs integer:int64)")
                        && msg.contains("Component schema additionalProperties posture")
                        && msg.contains("closed (additionalProperties: false)")));
    }

    private static Schema<?> amountSchema(String valueType, String valueFormat) {
        return new Schema<>().type("object")
                .required(List.of("value", "currency"))
                .addProperty("value", new Schema<>().type(valueType).format(valueFormat))
                .addProperty("currency", new Schema<>().type("string"));
    }
}
