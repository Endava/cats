package com.endava.cats.fuzzer.contract;

import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.servers.Server;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

@QuarkusTest
class PathAmbiguityAndHygieneLinterTest {
    private TestCaseListener testCaseListener;
    private PathAmbiguityAndHygieneLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new PathAmbiguityAndHygieneLinter(testCaseListener);
    }

    @Test
    void shouldSkipWhenOpenApiOrPathsIsNull() {
        linter.fuzz(FuzzingData.builder().build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("No paths found in OpenAPI contract"));
    }

    @Test
    void shouldReportInfoForUnambiguousWellFormedPathsAndConcreteOverrides() {
        OpenAPI openAPI = new OpenAPI()
                .servers(List.of(new Server().url("https://api.example.com"), new Server().url("/")))
                .paths(new Paths()
                        .addPathItem("/", new PathItem())
                        .addPathItem("/users", new PathItem())
                        .addPathItem("/users/me", new PathItem())
                        .addPathItem("/users/{id}", new PathItem())
                        .addPathItem("/users/{id}/orders", new PathItem()));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("All OpenAPI paths are unambiguous and well-formed"));
    }

    @Test
    void shouldReportErrorsForIdenticalAmbiguousEmptyPlaceholderAndQueryInPath() {
        OpenAPI openAPI = new OpenAPI().paths(new Paths()
                .addPathItem("/users/{id}", new PathItem())
                .addPathItem("/users/{userId}", new PathItem())
                .addPathItem("/{entity}/me", new PathItem())
                .addPathItem("/orders/{}", new PathItem())
                .addPathItem("/search?active=true", new PathItem()));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultError(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Invalid or ambiguous path templates detected"),
                Mockito.argThat((String msg) -> msg.contains("Identical path templates collide: [/users/{id}, /users/{userId}]")
                        && msg.contains("Ambiguous path templates '/users/{id}' and '/{entity}/me'")
                        && msg.contains("contains an empty template variable '{}'")
                        && msg.contains("embeds a query string")));
    }

    @Test
    void shouldReportWarningsForTrailingSlashesOnPathsAndServers() {
        OpenAPI openAPI = new OpenAPI()
                .servers(List.of(new Server().url("https://api.example.com/v1/")))
                .paths(new Paths().addPathItem("/orders/", new PathItem()));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Path or server URL hygiene issues detected"),
                Mockito.argThat((String msg) -> msg.contains("Path '/orders/' has a trailing slash")
                        && msg.contains("Server URL 'https://api.example.com/v1/' has a trailing slash")));
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("PathAmbiguityAndHygieneLinter");
        Assertions.assertThat(linter.description()).contains("ambiguous").contains("trailing slashes");
    }
}
