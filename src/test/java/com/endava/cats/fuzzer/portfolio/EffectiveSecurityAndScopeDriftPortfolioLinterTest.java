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
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class EffectiveSecurityAndScopeDriftPortfolioLinterTest {
    private TestCaseListener testCaseListener;
    private EffectiveSecurityAndScopeDriftPortfolioLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new EffectiveSecurityAndScopeDriftPortfolioLinter(testCaseListener);
    }

    @Test
    void shouldReportInfoWhenWriteSecurityAuthStrengthAndOAuthScopesAlign() {
        OpenAPI svcA = oauthContract("orders:write", "/orders", true);
        OpenAPI svcB = oauthContract("invoices:write", "/invoices", true);
        svcB.getPaths().addPathItem("/auth/login", new PathItem().post(new Operation().security(List.of())));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("orders", Path.of("orders.yaml"), svcA, "3.0.3"),
                new LoadedContract("billing", Path.of("billing.yaml"), svcB, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Effective write authentication coverage, auth transport posture, and OAuth2 scope conventions are consistent across the portfolio"));
    }

    @Test
    void shouldReportWarnOnUnappliedSecurityWeakAuthOutlierAndScopeConventionDrift() {
        OpenAPI svcA = oauthContract("orders:write", "/orders", true);
        OpenAPI svcB = oauthContract("payments:write", "/payments", true);

        OpenAPI svcC = new OpenAPI()
                .components(new Components()
                        .addSecuritySchemes("basicAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic"))
                        .addSecuritySchemes("oauth", new SecurityScheme()
                                .type(SecurityScheme.Type.OAUTH2)
                                .flows(new OAuthFlows().clientCredentials(new OAuthFlow()
                                        .scopes(new Scopes().addString("read:users", "Read users"))))))
                .paths(new Paths().addPathItem("/users", new PathItem().post(new Operation())));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3"),
                new LoadedContract("svc-c", Path.of("c.yaml"), svcC, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Effective security posture or OAuth2 scope convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("Contract 'svc-c' declares securitySchemes but leaves 1 write operation(s) effectively unsecured")
                        && msg.contains("Write operation authentication coverage")
                        && msg.contains("Authentication transport strength")
                        && msg.contains("weak-auth(http:basic)")
                        && msg.contains("OAuth2 scope naming convention")
                        && msg.contains("resource:action")
                        && msg.contains("action:resource")));
        Assertions.assertThat(linter.description()).contains("OAuth2 scope").contains("write authentication");
    }

    @Test
    void shouldDetectAnonymousFallbackOnWriteAndClassifyAllScopeStyles() {
        OpenAPI secured = oauthContract("orders:read", "/orders", true);
        OpenAPI fallback = oauthContract("items:read", "/items", false);
        fallback.getPaths().get("/items").getPost()
                .security(List.of(new SecurityRequirement().addList("oauth", List.of("items:read")), new SecurityRequirement()));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), secured, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), fallback, "3.0.3"),
                new LoadedContract("svc-null", Path.of("null.yaml"), null, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Effective security posture or OAuth2 scope convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("svc-b") && msg.contains("POST /items")));

        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("https://api.example.com/auth/orders"))
                .isEqualTo("uri-scoped");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("orders.read"))
                .isEqualTo("resource.action");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("read.orders"))
                .isEqualTo("action.resource");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("orders/read"))
                .isEqualTo("slash-delimited");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("ORDERS_READ"))
                .isEqualTo("underscore-delimited");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("read-orders"))
                .isEqualTo("hyphen-delimited");
    }

    @Test
    void shouldFlagApiKeyInQueryAsWeakAuthOutlier() {
        OpenAPI svcA = oauthContract("orders:write", "/orders", true);
        OpenAPI svcB = new OpenAPI()
                .components(new Components().addSecuritySchemes("apiKeyQuery",
                        new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.QUERY).name("api_key")))
                .addSecurityItem(new SecurityRequirement().addList("apiKeyQuery"))
                .paths(new Paths().addPathItem("/reports", new PathItem().post(new Operation())));

        PortfolioContext ctx = new PortfolioContext(List.of(
                new LoadedContract("svc-a", Path.of("a.yaml"), svcA, "3.0.3"),
                new LoadedContract("svc-b", Path.of("b.yaml"), svcB, "3.0.3")), List.of());

        linter.lint(ctx);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Effective security posture or OAuth2 scope convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("weak-auth(apiKey:query)")));
    }

    @Test
    void shouldHandlePartiallySecuredReadOnlySparseContractsAndAllScopeStyleEdgeCases() {
        OpenAPI partial = new OpenAPI()
                .components(new Components()
                        .addSecuritySchemes("bearer", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer"))
                        .addSecuritySchemes("headerKey", new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-Key"))
                        .addSecuritySchemes("oauthNoFlows", new SecurityScheme().type(SecurityScheme.Type.OAUTH2))
                        .addSecuritySchemes("nullType", new SecurityScheme()))
                .paths(new Paths()
                        .addPathItem("/nullItem", null)
                        .addPathItem("   ", new PathItem().post(new Operation()))
                        .addPathItem("/secured", new PathItem().post(new Operation()
                                .addSecurityItem(new SecurityRequirement().addList("bearer"))))
                        .addPathItem("/open", new PathItem().delete(new Operation())));
        OpenAPI readOnly = new OpenAPI().paths(new Paths().addPathItem("/items", new PathItem().get(new Operation())));
        OpenAPI noPaths = new OpenAPI();

        linter.lint(new PortfolioContext(List.of(
                new LoadedContract("svc-partial", Path.of("p.yaml"), partial, "3.0.3"),
                new LoadedContract("svc-ro", Path.of("r.yaml"), readOnly, "3.0.3"),
                new LoadedContract("svc-empty", Path.of("e.yaml"), noPaths, "3.0.3")), List.of()));

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Effective security posture or OAuth2 scope convention drift detected across portfolio"),
                Mockito.argThat((String msg) -> msg.contains("svc-partial") && msg.contains("DELETE /open")));

        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle(null)).isNull();
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("   ")).isNull();
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("http://acme.com/scope")).isEqualTo("uri-scoped");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("urn:acme:orders")).isEqualTo("uri-scoped");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("a:b:c")).isEqualTo("colon-delimited");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("read:write")).isEqualTo("colon-delimited");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("alpha:beta")).isEqualTo("colon-delimited");
        Assertions.assertThat(EffectiveSecurityAndScopeDriftPortfolioLinter.classifyScopeStyle("plain")).isNull();
    }

    private static OpenAPI oauthContract(String scope, String path, boolean applyRootSecurity) {
        OpenAPI api = new OpenAPI()
                .components(new Components().addSecuritySchemes("oauth", new SecurityScheme()
                        .type(SecurityScheme.Type.OAUTH2)
                        .flows(new OAuthFlows().clientCredentials(new OAuthFlow()
                                .scopes(new Scopes().addString(scope, "scope desc"))))))
                .paths(new Paths().addPathItem(path, new PathItem().post(new Operation())));
        if (applyRootSecurity) {
            api.addSecurityItem(new SecurityRequirement().addList("oauth", List.of(scope)));
        }
        return api;
    }
}
