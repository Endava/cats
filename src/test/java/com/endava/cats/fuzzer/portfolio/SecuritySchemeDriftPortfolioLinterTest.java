package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class SecuritySchemeDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private SecuritySchemeDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new SecuritySchemeDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenSecuritySchemesMatchAcrossPortfolio() {
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", bearerJwt()),
                contract("svc-b", bearerJwt())), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("All contracts use consistent authentication security schemes"));
    }

    @Test
    void shouldReportWarnWhenSecuritySchemesDriftAcrossPortfolio() {
        SecurityScheme apiKey = new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-API-Key");
        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-a", bearerJwt()),
                contract("svc-b", bearerJwt()),
                contract("svc-c", apiKey),
                contract("svc-d", null)), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Security scheme drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("majority [http:bearer(JWT)] (2/4 contracts)")
                        && msg.contains("[apiKey:header] in [svc-c]")
                        && msg.contains("[none] in [svc-d]")));
        Assertions.assertThat(linter.description()).contains("security scheme");
    }

    @Test
    void shouldFormatOAuth2BasicUnknownApiKeyAndNullOpenApiSchemes() {
        SecurityScheme oauth2 = new SecurityScheme().type(SecurityScheme.Type.OAUTH2);
        SecurityScheme basicNoFormat = new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic");
        SecurityScheme apiKeyNoIn = new SecurityScheme().type(SecurityScheme.Type.APIKEY).name("k");
        SecurityScheme untyped = new SecurityScheme();

        PortfolioContext ctx = new PortfolioContext(List.of(
                contract("svc-oauth", oauth2),
                contract("svc-basic", basicNoFormat),
                contract("svc-apikey", apiKeyNoIn),
                contract("svc-untyped", untyped),
                new LoadedContract("svc-null", Path.of("n.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Security scheme drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("oauth2")
                        && msg.contains("http:basic")
                        && msg.contains("apiKey:unknown")
                        && msg.contains("[none]")));
    }

    private static SecurityScheme bearerJwt() {
        return new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT");
    }

    private static LoadedContract contract(String name, SecurityScheme scheme) {
        OpenAPI api = new OpenAPI();
        if (scheme != null) {
            api.components(new Components().addSecuritySchemes("auth", scheme));
        }
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
