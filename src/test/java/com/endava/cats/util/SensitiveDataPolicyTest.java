package com.endava.cats.util;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RequestTarget;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class SensitiveDataPolicyTest {
    @Test
    void shouldMaskOnlyConfiguredPathsInIndividualFieldsAndJsonResponses() {
        ReportingArguments options = new ReportingArguments();
        new CommandLine(options).parseArgs("--maskFields=account.pin");
        Map<String, Object> fields = Map.of("account.pin", 7012, "card.pin", 10, "account.name", "Reader");

        assertThat(SensitiveDataPolicy.maskFieldsForDisplay(fields, options))
                .containsOnlyKeys("account.pin", "card.pin", "account.name")
                .containsEntry("account.pin", "$$account_pin")
                .containsEntry("card.pin", 10)
                .containsEntry("account.name", "Reader");

        String masked = SensitiveDataPolicy.maskResponseBodyForDisplay(
                """
                {"account":{"pin":7012},"card":{"pin":10}}
                """, options);
        assertThat(JsonParser.parseString(masked)).isEqualTo(JsonParser.parseString("""
                {"account":{"pin":"[REDACTED]"},"card":{"pin":10}}
                """));
    }

    @Test
    void shouldPreserveNonJsonResponsesEvenWithFieldMasksConfigured() {
        ReportingArguments options = new ReportingArguments();
        new CommandLine(options).parseArgs("--maskFields=account.pin");
        String text = "<html><title>Temporary error</title></html>";

        assertThat(SensitiveDataPolicy.maskResponseBodyForDisplay(text, options)).isEqualTo(text);
        assertThat(SensitiveDataPolicy.maskResponsePayload(null, options)).isNull();
    }

    @Test
    void shouldAlwaysHonorExplicitCredentialMasksWhenShowingOtherSecrets() {
        assertThat(SensitiveDataPolicy.isSensitiveQueryParam("Install-Key", Set.of(" install-key "), true)).isTrue();
        assertThat(SensitiveDataPolicy.isSensitiveQueryParam("access-token", Set.of(), true)).isFalse();
        assertThat(SensitiveDataPolicy.isSensitiveQueryParam("access-token", Set.of(), false)).isTrue();
        assertThat(SensitiveDataPolicy.isSensitiveQueryParam(null, Set.of(), false)).isFalse();
        assertThat(SensitiveDataPolicy.isSensitiveHeader(null, Set.of(), false)).isFalse();
    }

    @Test
    void shouldMaskSensitiveQueryParamsInRelativeLocationAndRedirectChain() {
        ReportingArguments options = new ReportingArguments();
        CatsTestCase testCase = new CatsTestCase();
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").url("http://api.test/start").headers(List.of()).build());
        testCase.setResponse(CatsResponse.builder()
                .responseCode(302)
                .headers(new ArrayList<>(List.of(
                        new KeyValuePair<>("Location", "/callback?access_token=supersecret&page=1"))))
                .redirectChain(List.of(new RedirectHop(
                        301, "GET", "http://api.test/start?api_key=mykey", "/next?token=tok123")))
                .build());

        SensitiveDataPolicy.sanitize(testCase, options);

        assertThat(testCase.getResponse().getHeader("Location").getValue())
                .doesNotContain("supersecret")
                .contains("/callback?")
                .contains("page=1");
        assertThat(testCase.getResponse().getRedirectChain().getFirst().fromUrl()).doesNotContain("mykey");
        assertThat(testCase.getResponse().getRedirectChain().getFirst().location()).doesNotContain("tok123");
    }

    @Test
    void shouldRedactRedirectChainLocationWhenLocationHeaderIsExplicitlyMasked() {
        ReportingArguments options = new ReportingArguments();
        new CommandLine(options).parseArgs("--maskHeaders=Location");
        CatsTestCase testCase = new CatsTestCase();
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").url("http://api.test/start").headers(List.of()).build());
        testCase.setResponse(CatsResponse.builder()
                .responseCode(200)
                .headers(new ArrayList<>(List.of(new KeyValuePair<>("Location", "https://secret.internal/dest"))))
                .redirectChain(List.of(new RedirectHop(302, "GET", "http://api.test/start", "https://secret.internal/hop")))
                .build());

        SensitiveDataPolicy.sanitize(testCase, options);

        assertThat(testCase.getResponse().getHeader("Location").getValue()).isEqualTo("[REDACTED]");
        assertThat(testCase.getResponse().getRedirectChain().getFirst().location()).isEqualTo("[REDACTED]");
    }

    @Test
    void shouldMaskUrlUserInfoAndSensitiveFragmentParametersOnAbsoluteAndRelativeLocations() {
        ReportingArguments options = new ReportingArguments();

        String absMasked = SensitiveDataPolicy.maskUrlPreservingPathForDisplay(
                "https://alice:supersecret@api.test/oauth/cb?state=ok#access_token=jwt123&id_token=id456&tab=home", options);
        assertThat(absMasked)
                .doesNotContain("alice", "supersecret", "jwt123", "id456")
                .contains("[REDACTED]@api.test", "state=ok", "tab=home");

        String relMasked = SensitiveDataPolicy.maskUrlPreservingPathForDisplay(
                "/oauth/cb#access_token=relSecret&state=keep", options);
        assertThat(relMasked)
                .doesNotContain("relSecret")
                .contains("/oauth/cb#", "state=keep");
    }

    @Test
    void shouldRegisterReplayPlaceholdersForFragmentSecretsWithoutMaskingOrdinaryAnchors() {
        ReportingArguments options = new ReportingArguments();
        String masked = SensitiveDataPolicy.maskUrl(
                "https://example.test/oauth#broken&access_token=secret-fragment&tab=summary", options);

        assertThat(masked).contains("#broken", "access_token=$$ACCESS_TOKEN", "tab=summary")
                .doesNotContain("secret-fragment");
        assertThat(options.getReplayEnvironmentVariables()).containsExactly("ACCESS_TOKEN");
        assertThat(SensitiveDataPolicy.maskUrlForDisplay("https://example.test/page#overview", options))
                .endsWith("#overview");
    }

    @Test
    void shouldExtractOpenApiQueryApiKeysEnvVarsNormalizePathsAndMaskDisplayHeaders() {
        OpenAPI api = new OpenAPI().components(new Components()
                .addSecuritySchemes("qKey", new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.QUERY).name("api_key"))
                .addSecuritySchemes("hKey", new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-API-Key"))
                .addSecuritySchemes("blankKey", new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.QUERY).name("  ")));

        assertThat(SensitiveDataPolicy.openApiQueryApiKeyNames(null)).isEmpty();
        assertThat(SensitiveDataPolicy.openApiQueryApiKeyNames(new OpenAPI())).isEmpty();
        assertThat(SensitiveDataPolicy.openApiQueryApiKeyNames(api)).containsExactly("api_key");

        assertThat(SensitiveDataPolicy.normalizeFieldPath(null)).isEmpty();
        assertThat(SensitiveDataPolicy.normalizeFieldPath("$[*].items[0].password")).isEqualTo("items#password");
        assertThat(SensitiveDataPolicy.extractEnvVariableNames("  ")).isEmpty();
        assertThat(SensitiveDataPolicy.extractEnvVariableNames("Bearer $$TOKEN_A and $$TOKEN_B")).containsExactly("TOKEN_A", "TOKEN_B");
        assertThat(SensitiveDataPolicy.extractEnvVariableName("Bearer $$TOKEN_A")).contains("TOKEN_A");

        ReportingArguments options = new ReportingArguments();
        List<KeyValuePair<String, Object>> maskedList = SensitiveDataPolicy.maskHeadersForDisplay(
                List.of(new KeyValuePair<>("Authorization", "Bearer secret"), new KeyValuePair<>("Accept", "application/json")), options);
        assertThat(maskedList).extracting(KeyValuePair::getValue).containsExactly("$$Authorization", "application/json");

        Map<String, Object> maskedMap = SensitiveDataPolicy.maskHeadersForDisplay(
                Map.of("X-Api-Key", "k123", "X-Normal", "ok"), options);
        assertThat(maskedMap).containsEntry("X-Api-Key", "$$XApiKey").containsEntry("X-Normal", "ok");
    }

    @Test
    void shouldSanitizeRequestAndResponsePayloadsArraysFormsAndPreservedMutatedFields() {
        ReportingArguments options = new ReportingArguments();
        new CommandLine(options).parseArgs("--maskFields=secret,tokens");

        CatsTestCase tc = new CatsTestCase();
        tc.setPath("/auth?api_key=k1");
        tc.setContractPath("/auth");
        tc.setFullRequestPath("http://api.test/auth?api_key=k1");
        tc.getRequestProvenance().addMutationTargets(List.of(RequestTarget.body("mutated"), RequestTarget.query("q")));
        tc.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://api.test/auth?api_key=k1&q=fuzz")
                .rawRequestTarget("/auth?api_key=k1")
                .headers(new ArrayList<>(List.of(new KeyValuePair<>("Authorization", "Bearer tok"))))
                .payload("[{\"secret\":\"s1\",\"tokens\":[\"t1\",\"t2\"]}]")
                .build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(200)
                .headers(new ArrayList<>(List.of(new KeyValuePair<>("Set-Cookie", "sid=xyz"))))
                .body("")
                .jsonBody(JsonParser.parseString("{\"secret\":\"resp-secret\",\"ok\":true}"))
                .build());

        SensitiveDataPolicy.sanitize(tc, options);

        assertThat(tc.getRequest().getHeaders().getFirst().getValue()).isEqualTo("$$Authorization");
        assertThat(tc.getRequest().getPayload()).doesNotContain("s1", "t1", "t2");
        assertThat(tc.getRequest().getUrl()).doesNotContain("k1").contains("q=fuzz");
        assertThat(tc.getResponse().getHeader("Set-Cookie").getValue()).isEqualTo("[REDACTED]");
        assertThat(tc.getResponse().getBody()).contains("[REDACTED]").doesNotContain("resp-secret");

        String formMasked = SensitiveDataPolicy.maskPayloadForDisplay("secret=topsecret&plain=ok", options);
        assertThat(formMasked).doesNotContain("topsecret").contains("plain=ok");

        CatsResponse jsonOnlyResp = CatsResponse.builder().responseCode(200).body("")
                .jsonBody(JsonParser.parseString("{\"secret\":\"hidden\"}")).build();
        assertThat(SensitiveDataPolicy.maskResponsePayload(jsonOnlyResp, options)).contains("[REDACTED]");
        assertThat(SensitiveDataPolicy.maskRequestPayload(tc, options)).doesNotContain("s1");
    }

    @Test
    void shouldOverrideMaskedPayloadFieldsAcrossJsonArraysFormAndMalformedPayloads() {
        assertThat(SensitiveDataPolicy.overrideMaskedPayloadField("   ", "secret", "val")).isEqualTo("   ");
        assertThat(SensitiveDataPolicy.overrideMaskedPayloadField("plain text", "secret", "val")).isEqualTo("plain text");
        assertThat(SensitiveDataPolicy.overrideMaskedPayloadField("{broken", "secret", "val")).isEqualTo("{broken");

        String secretPlaceholder = "$$" + SensitiveDataPolicy.fieldEnvironmentVariable("secret");
        String tokenPlaceholder = "$$" + SensitiveDataPolicy.fieldEnvironmentVariable("token");
        String apiKeyPlaceholder = "$$" + SensitiveDataPolicy.fieldEnvironmentVariable("apiKey");
        String mySecretPlaceholder = "$$" + SensitiveDataPolicy.fieldEnvironmentVariable("my_secret");

        String jsonArrayPayload = "{\"items\":[\"" + secretPlaceholder + "\",{\"secret\":\"old\"},null,42]}";
        String overriddenJson = SensitiveDataPolicy.overrideMaskedPayloadField(jsonArrayPayload, "secret", "new-val");
        assertThat(overriddenJson).contains("\"new-val\"");

        String topArray = "[\"" + tokenPlaceholder + "\",\"keep\"]";
        assertThat(SensitiveDataPolicy.overrideMaskedPayloadField(topArray, "token", "real-tok"))
                .contains("\"real-tok\"").contains("\"keep\"");

        String formPayload = "apiKey=old&note=prefix+" + apiKeyPlaceholder + "&bad%ZZ=1&bare";
        String overriddenForm = SensitiveDataPolicy.overrideMaskedPayloadField(formPayload, "apiKey", "fresh");
        assertThat(overriddenForm).contains("apiKey=fresh").contains("bad%ZZ=1").contains("bare");

        String placeholderOnlyForm = "note=" + mySecretPlaceholder;
        assertThat(SensitiveDataPolicy.overrideMaskedPayloadField(placeholderOnlyForm, "my_secret", "revealed"))
                .contains("note=revealed");
        assertThat(SensitiveDataPolicy.overrideMaskedPayloadField("a=1", "unmatched", "x")).isEqualTo("a=1");

        ReportingArguments args = new ReportingArguments();
        assertThat(SensitiveDataPolicy.maskUrlForDisplay("http://localhost/items?q=1", args))
                .isEqualTo("http://localhost/items?q=1");
    }
}
