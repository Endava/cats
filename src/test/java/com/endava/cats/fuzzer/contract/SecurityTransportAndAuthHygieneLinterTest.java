package com.endava.cats.fuzzer.contract;

import com.endava.cats.model.FuzzingData;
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
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.servers.ServerVariable;
import io.swagger.v3.oas.models.servers.ServerVariables;
import io.swagger.v3.oas.models.tags.Tag;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.util.List;

@QuarkusTest
class SecurityTransportAndAuthHygieneLinterTest {
    private TestCaseListener testCaseListener;
    private SecurityTransportAndAuthHygieneLinter linter;

    @BeforeEach
    void setup() {
        testCaseListener = Mockito.mock(TestCaseListener.class);
        Mockito.doAnswer(invocation -> {
            Runnable testLogic = invocation.getArgument(2);
            testLogic.run();
            return null;
        }).when(testCaseListener).createAndExecuteTest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        linter = new SecurityTransportAndAuthHygieneLinter(testCaseListener);
    }

    @Test
    void shouldSkipWhenOpenApiIsNull() {
        linter.fuzz(FuzzingData.builder().build());

        Mockito.verify(testCaseListener).skipTest(Mockito.any(), Mockito.eq("OpenAPI specification not available"));
    }

    @Test
    void shouldReportInfoForSecureHttpsServersAuthSchemesScopesAndCleanMarkdown() {
        OAuthFlow authCode = new OAuthFlow()
                .authorizationUrl("https://auth.example.com/authorize")
                .tokenUrl("https://auth.example.com/token")
                .scopes(new Scopes().addString("orders:write", "Write orders"));
        SecurityScheme oauth = new SecurityScheme()
                .type(SecurityScheme.Type.OAUTH2)
                .flows(new OAuthFlows().authorizationCode(authCode));
        SecurityScheme apiKeyHeader = new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-API-Key");

        Operation post = new Operation()
                .summary("Create order")
                .security(List.of(new SecurityRequirement().addList("oauth", List.of("orders:write"))));
        Operation publicGet = new Operation()
                .security(List.of(new SecurityRequirement().addList("oauth", List.of("orders:write")), new SecurityRequirement()));

        OpenAPI openAPI = new OpenAPI()
                .info(new Info().title("Orders API").description("Clean markdown"))
                .servers(List.of(
                        new Server().url("https://api.example.com"),
                        new Server().url("http://localhost:8080"),
                        new Server().url("{scheme}://localhost:8080").variables(new ServerVariables()
                                .addServerVariable("scheme", new ServerVariable()._default("http"))),
                        new Server().url("/v1")))
                .tags(List.of(new Tag().name("orders").description("Order endpoints")))
                .components(new Components()
                        .addSecuritySchemes("oauth", oauth)
                        .addSecuritySchemes("apiKey", apiKeyHeader))
                .paths(new Paths().addPathItem("/orders", new PathItem().post(post).get(publicGet)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultInfo(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Transport, authentication schemes, OAuth scopes, and Markdown descriptions satisfy security hygiene"));
    }

    @Test
    void shouldReportWarningsForInsecureTransportSchemesOAuthFlowsScopesAnonymousWriteAndUnsafeMarkdown() {
        SecurityScheme basic = new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic");
        SecurityScheme queryKey = new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.QUERY).name("api_key");
        SecurityScheme oidc = new SecurityScheme().type(SecurityScheme.Type.OPENIDCONNECT).openIdConnectUrl("http://idp.example.com/.well-known");
        SecurityScheme badOAuth = new SecurityScheme().type(SecurityScheme.Type.OAUTH2).flows(new OAuthFlows()
                .implicit(new OAuthFlow().authorizationUrl("http://auth.example.com/auth").scopes(new Scopes().addString("read", "Read")))
                .password(new OAuthFlow().tokenUrl("http://auth.example.com/token")));

        Operation post = new Operation()
                .description("Click [here](javascript:alert(1))")
                .addParametersItem(new Parameter().name("q").in("query").description("Use eval(x)"))
                .security(List.of(
                        new SecurityRequirement().addList("badOAuth", List.of("admin:all")),
                        new SecurityRequirement()));

        Server templatedHttp = new Server().url("{scheme}://api.example.com")
                .variables(new ServerVariables().addServerVariable("scheme",
                        new ServerVariable()._default("https")._enum(List.of("https", "http"))));

        OpenAPI openAPI = new OpenAPI()
                .info(new Info().title("API").description("<script>alert(1)</script>"))
                .servers(List.of(new Server().url("http://api.example.com"), templatedHttp))
                .components(new Components()
                        .addSecuritySchemes("basicAuth", basic)
                        .addSecuritySchemes("queryKey", queryKey)
                        .addSecuritySchemes("oidc", oidc)
                        .addSecuritySchemes("badOAuth", badOAuth)
                        .addSchemas("Item", new Schema<>().type("string").description("<script>x()</script>")))
                .paths(new Paths().addPathItem("/orders", new PathItem().post(post)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(),
                Mockito.eq(data),
                Mockito.eq("Security transport or authentication hygiene issues detected"),
                Mockito.argThat((String msg) -> msg.contains("Global server URL 'http://api.example.com' uses insecure HTTP")
                        && msg.contains("Global server URL '{scheme}://api.example.com' uses insecure HTTP")
                        && msg.contains("uses HTTP Basic authentication")
                        && msg.contains("passes an API key in the URL query string")
                        && msg.contains("openIdConnectUrl 'http://idp.example.com/.well-known' uses insecure HTTP")
                        && msg.contains("deprecated 'implicit' flow")
                        && msg.contains("deprecated 'password' flow")
                        && msg.contains("undefined OAuth2 scope 'admin:all'")
                        && msg.contains("Write operation POST /orders allows an anonymous security fallback")
                        && msg.contains("unsafe executable Markdown"))
        );
    }

    @ParameterizedTest
    @CsvSource({
            "http://api.example.com, true",
            "http://10.0.0.5:8080/v1, true",
            "https://api.example.com, false",
            "http://localhost:8080, false",
            "http://127.0.0.1:9000, false",
            "http://[::1]:8080, false",
            "/relative/path, false"
    })
    void shouldClassifyInsecureHttpUrlsAccurately(String url, boolean expected) {
        Assertions.assertThat(SecurityTransportAndAuthHygieneLinter.isInsecureHttpUrl(url)).isEqualTo(expected);
    }

    @Test
    void shouldReturnDescriptionAndClassName() {
        Assertions.assertThat(linter).hasToString("SecurityTransportAndAuthHygieneLinter");
        Assertions.assertThat(linter.description()).contains("HTTPS").contains("OAuth2").contains("Markdown");
    }

    @Test
    void shouldCheckPathAndOperationLevelServersHttpOAuthUrlsAndTagMarkdown() {
        OAuthFlows flows = new OAuthFlows()
                .authorizationCode(new OAuthFlow()
                        .authorizationUrl("http://auth.example.com/authorize")
                        .tokenUrl("http://auth.example.com/token")
                        .refreshUrl("http://auth.example.com/refresh")
                        .scopes(new Scopes().addString("read", "Read")));
        SecurityScheme oauth = new SecurityScheme()
                .type(SecurityScheme.Type.OAUTH2)
                .flows(flows);
        Operation op = new Operation()
                .servers(List.of(new Server().url("http://op.example.com")));
        PathItem item = new PathItem()
                .servers(List.of(new Server().url("http://path.example.com")))
                .get(op);
        OpenAPI openAPI = new OpenAPI()
                .tags(List.of(new Tag().name("orders").description("<script>alert(1)</script>")))
                .components(new Components().addSecuritySchemes("oauth", oauth))
                .paths(new Paths().addPathItem("/orders", item));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Security transport or authentication hygiene issues detected"),
                Mockito.argThat((String msg) -> msg.contains("http://path.example.com")
                        && msg.contains("http://op.example.com")
                        && msg.contains("http://auth.example.com/authorize")
                        && msg.contains("http://auth.example.com/token")
                        && msg.contains("http://auth.example.com/refresh")
                        && msg.contains("Tag 'orders' description")));
    }

    @Test
    void shouldHandleNullFieldsTemplatedServerEdgesInheritedGlobalSecurityAndResponseMarkdown() {
        SecurityScheme oauthNoFlows = new SecurityScheme().type(SecurityScheme.Type.OAUTH2);
        SecurityScheme nullTypeScheme = new SecurityScheme();
        SecurityScheme oauthWithScopes = new SecurityScheme().type(SecurityScheme.Type.OAUTH2)
                .flows(new OAuthFlows().clientCredentials(new OAuthFlow()
                        .tokenUrl("https://auth.example.com/token")
                        .scopes(new Scopes().addString("items:read", "Read"))));

        Operation writeInheritingGlobal = new Operation()
                .summary("Safe summary")
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse()
                                .description("Bad <script>evil()</script> response")));

        Server noCloseBrace = new Server().url("{scheme://api.example.com").variables(new ServerVariables());
        Server unknownVar = new Server().url("{missing}://api.example.com").variables(new ServerVariables());
        Server defaultHttp = new Server().url("{proto}://api.example.com")
                .variables(new ServerVariables().addServerVariable("proto", new ServerVariable()._default("http")));

        OpenAPI openAPI = new OpenAPI()
                .servers(List.of(noCloseBrace, unknownVar, defaultHttp))
                .security(List.of(
                        new SecurityRequirement().addList("oauth", List.of("items:missing")),
                        new SecurityRequirement()))
                .components(new Components()
                        .addSecuritySchemes("oauthNoFlows", oauthNoFlows)
                        .addSecuritySchemes("nullType", nullTypeScheme)
                        .addSecuritySchemes("oauth", oauthWithScopes))
                .paths(new Paths().addPathItem("/items", new PathItem().delete(writeInheritingGlobal)));

        FuzzingData data = FuzzingData.builder().openApi(openAPI).build();
        linter.fuzz(data);

        Mockito.verify(testCaseListener).reportResultWarn(
                Mockito.any(), Mockito.eq(data),
                Mockito.eq("Security transport or authentication hygiene issues detected"),
                Mockito.argThat((String msg) -> msg.contains("{proto}://api.example.com")
                        && msg.contains("Global security references undefined OAuth2 scope 'items:missing'")
                        && msg.contains("Write operation DELETE /items allows an anonymous security fallback")
                        && msg.contains("Response 200 of DELETE /items")));
        Assertions.assertThat(SecurityTransportAndAuthHygieneLinter.isInsecureHttpUrl("   ")).isFalse();
    }
}
