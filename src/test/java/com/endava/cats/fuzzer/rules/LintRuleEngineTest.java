package com.endava.cats.fuzzer.rules;

import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.report.TestCaseListener;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.servers.Server;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@QuarkusTest
class LintRuleEngineTest {
    private TestCaseListener testCaseListener;
    private LintRuleEngine engine;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(2);
            runnable.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        engine = new LintRuleEngine(testCaseListener);
    }

    @Test
    void shouldEvaluateThatForbidRequireAndSkipCrossContractRuleInSingleContractMode() {
        LintRuleDocument doc = LintRuleParser.parseContent("""
                rules:
                  - name: "deleteReturns204"
                    description: "DELETE must declare 204"
                    severity: warn
                    on: operation
                    when: "method == 'DELETE'"
                    expect:
                      that:
                        - "responseCodes contains '204'"
                  - name: "noInternalRoutes"
                    description: "Public APIs must not expose /internal"
                    severity: error
                    on: operation
                    when: "path matches '^/internal/.*'"
                    expect:
                      forbid: true
                  - name: "require429Response"
                    description: "Public APIs must declare 429"
                    severity: warn
                    on: response
                    when: "contract.x-audience == 'public' && status == '429'"
                    expect:
                      require: true
                  - name: "uniqueApiId"
                    on: contract
                    expect:
                      unique: "${x-api-id}"
                """);

        Info info = new Info().title("Orders").version("1.0");
        info.setExtensions(Map.of("x-audience", "public", "x-api-id", "orders-v1"));
        OpenAPI api = new OpenAPI()
                .info(info)
                .paths(new Paths()
                        .addPathItem("/orders/{id}", new PathItem().delete(new Operation()
                                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("ok")))))
                        .addPathItem("/internal/reconcile", new PathItem().get(new Operation()
                                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("ok"))))));

        engine.executeForSingleContract("orders", api, doc);

        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("DELETE must declare 204"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("DELETE /orders/{id}")));
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.any(),
                Mockito.eq("Public APIs must not expose /internal"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("GET /internal/reconcile")));
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Public APIs must declare 429"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("No response matched required condition")));
        Mockito.verify(testCaseListener).skipTest(Mockito.any(),
                Mockito.contains("Cross-contract rule 'uniqueApiId' requires --portfolio"));
    }

    @Test
    void shouldEvaluateConsistentUniqueAndAudienceScopedRulesAcrossPortfolio() {
        LintRuleDocument doc = LintRuleParser.parseContent("""
                variables:
                  gatewayHost: "api\\\\.acme\\\\.com"
                rules:
                  - name: "publicGatewayHost"
                    description: "Public APIs must use production gateway"
                    severity: error
                    on: server
                    when: "contract.x-audience == 'public'"
                    expect:
                      that:
                        - "url matches '^https://${gatewayHost}/.*'"
                  - name: "consistentTenantHeader"
                    description: "Tenant header must be consistent"
                    severity: warn
                    on: parameter
                    when: "in == 'header' && name matches '(?i).*tenant.*'"
                    expect:
                      consistent: "${name} (${type}, required=${required})"
                  - name: "uniqueApiId"
                    description: "Every contract must have a unique x-api-id"
                    severity: error
                    on: contract
                    expect:
                      unique: "${x-api-id}"
                  - name: "publicMustHave429"
                    description: "Public contracts require 429"
                    severity: warn
                    on: response
                    when: "contract.x-audience == 'public' && status == '429'"
                    expect:
                      require: true
                """);

        LoadedContract svcA = contract("svc-a", "public", "shared-id", "https://api.acme.com/orders", "X-Tenant-Id", true, true);
        LoadedContract svcB = contract("svc-b", "public", "shared-id", "https://rogue.acme.com/billing", "Tenant-Id", false, true);
        LoadedContract svcInternal = contract("svc-internal", "internal", "internal-id", "http://internal.local/jobs", "X-Tenant-Id", true, false);

        engine.executeForPortfolio(new PortfolioContext(List.of(svcA, svcB, svcInternal), List.of()), doc);

        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.any(),
                Mockito.eq("Public APIs must use production gateway"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("[svc-b]") && !String.valueOf(msg).contains("[svc-internal]")));
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.eq("Tenant header must be consistent"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("majority [X-Tenant-Id (string, required=true)]")
                        && String.valueOf(msg).contains("[Tenant-Id (string, required=false)] in [svc-b]")));
        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.any(),
                Mockito.eq("Every contract must have a unique x-api-id"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("duplicate value 'shared-id'")));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Custom rule '{}' passed"), Mockito.eq("publicMustHave429"));
    }

    @Test
    void shouldSupportNotMatchesAndSecurityChecksOnPropertiesAndOperations() {
        LintRuleDocument doc = LintRuleParser.parseContent("""
                rules:
                  - name: "mutatingOpsRequireAuth"
                    severity: error
                    on: operation
                    when: "method == 'POST' || method == 'DELETE'"
                    expect:
                      that:
                        - "size(security) > 0"
                  - name: "noUnboundedStrings"
                    severity: warn
                    on: property
                    when: "type == 'string' && size(enum) == 0"
                    expect:
                      that:
                        - "hasMaxLength == true"
                  - name: "noHttpServers"
                    severity: error
                    on: server
                    expect:
                      that:
                        - "url not matches '^http://.*'"
                """);

        Schema<?> item = new Schema<>().type("object")
                .addProperty("title", new Schema<>().type("string").maxLength(100));
        OpenAPI api = new OpenAPI()
                .addServersItem(new Server().url("https://api.acme.com/v1"))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .components(new Components().addSchemas("Item", item))
                .paths(new Paths().addPathItem("/items", new PathItem().post(new Operation()
                        .responses(new ApiResponses().addApiResponse("201", new ApiResponse().description("created"))))));

        engine.executeForSingleContract("items", api, doc);

        Mockito.verify(testCaseListener, Mockito.times(3))
                .reportResultInfo(Mockito.any(), Mockito.any(), Mockito.eq("Custom rule '{}' passed"), Mockito.any());
    }

    @Test
    void shouldUseExactElementMatchingForContainsAndNotContainsOnArrays() {
        LintRuleDocument doc = LintRuleParser.parseContent("""
                rules:
                  - name: "mustHave204NotSubstring20"
                    severity: error
                    on: operation
                    expect:
                      that:
                        - "responseCodes contains '20'"
                  - name: "forbidSubstringFalsePositive"
                    severity: warn
                    on: operation
                    expect:
                      that:
                        - "responseCodes not contains '20'"
                        - "responseCodes contains '200'"
                """);

        OpenAPI api = new OpenAPI().paths(new Paths().addPathItem("/items", new PathItem().get(new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("ok"))))));

        engine.executeForSingleContract("items", api, doc);

        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.any(),
                Mockito.contains("mustHave204NotSubstring20"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("GET /items")));
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Custom rule '{}' passed"), Mockito.eq("forbidSubstringFalsePositive"));
    }

    @Test
    void shouldHandleNullInputsBareTemplateAndContractGuardEdgeCases() {
        engine.executeForSingleContract("c", null, null);
        engine.executeForPortfolio(null, null);
        Mockito.verifyNoInteractions(testCaseListener);

        Assertions.assertThat(LintRuleEngine.interpolateNodeTemplate("", "{}")).isNull();
        Assertions.assertThat(LintRuleEngine.interpolateNodeTemplate("x-api-id", "{\"x-api-id\":\"abc\"}"))
                .isEqualTo("abc");
        Assertions.assertThat(LintRuleEngine.interpolateNodeTemplate("${missing}", "{\"x\":\"1\"}"))
                .isNull();

        LintRuleDocument doc = LintRuleParser.parseContent("""
                rules:
                  - name: "parenAndOrGuard"
                    on: response
                    when: "(contract.x-audience == 'public') && status == '429'"
                    expect:
                      require: true
                  - name: "orGuardFallback"
                    on: response
                    when: "contract.x-audience == 'public' || status == '429'"
                    expect:
                      require: true
                """);
        LoadedContract internal = contract("svc-int", "internal", "id-1", "https://api.acme.com", "X-Tenant", true, false);
        engine.executeForPortfolio(new PortfolioContext(List.of(internal), List.of()), doc);

        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Custom rule '{}' passed"), Mockito.eq("parenAndOrGuard"));
        Mockito.verify(testCaseListener).reportResultWarn(Mockito.any(), Mockito.any(),
                Mockito.contains("orGuardFallback"), Mockito.eq("{}"),
                Mockito.argThat((Object msg) -> String.valueOf(msg).contains("No response matched")));
    }

    @Test
    void shouldHandleEmptyRulesSingleContractErrorSeverityAndUnmatchedWhenClause() {
        LoadedContract svc = contract("svc-err", "public", "id-1", "https://api.acme.com", "X-Tenant", false, false);
        engine.executeForSingleContract(svc.name(), svc.openApi(), null);
        engine.executeForSingleContract(svc.name(), svc.openApi(), new LintRuleDocument(null, null, null, null));

        LintRuleDocument doc = LintRuleParser.parseContent("""
                rules:
                  - name: "errorSeverityForbid"
                    severity: error
                    on: server
                    expect:
                      forbid: true
                  - name: "unmatchedServerRule"
                    on: server
                    when: "url matches '^http://.*'"
                    expect:
                      forbid: true
                  - name: "consistentSkippedOnSingle"
                    on: server
                    expect:
                      consistent: "${host}"
                """);
        engine.executeForSingleContract(svc.name(), svc.openApi(), doc);

        Mockito.verify(testCaseListener).reportResultError(Mockito.any(), Mockito.any(),
                Mockito.contains("errorSeverityForbid"), Mockito.anyString(), Mockito.any());
        Mockito.verify(testCaseListener).reportResultInfo(Mockito.any(), Mockito.any(),
                Mockito.eq("Custom rule '{}' passed"), Mockito.eq("unmatchedServerRule"));
    }

    private static LoadedContract contract(String name, String audience, String apiId, String serverUrl,
                                           String tenantHeader, boolean headerRequired, boolean has429) {
        Info info = new Info().title(name).version("1.0");
        info.setExtensions(Map.of("x-audience", audience, "x-api-id", apiId));
        ApiResponses responses = new ApiResponses().addApiResponse("200", new ApiResponse().description("ok"));
        if (has429) {
            responses.addApiResponse("429", new ApiResponse().description("rate limited"));
        }
        Operation get = new Operation()
                .addParametersItem(new Parameter().name(tenantHeader).in("header").required(headerRequired)
                        .schema(new Schema<>().type("string")))
                .responses(responses);
        OpenAPI api = new OpenAPI()
                .info(info)
                .addServersItem(new Server().url(serverUrl))
                .paths(new Paths().addPathItem("/items", new PathItem().get(get)));
        return new LoadedContract(name, Path.of(name + ".yaml"), api, "3.0.3");
    }
}
