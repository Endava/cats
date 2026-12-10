package com.endava.cats.util;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RedirectHop;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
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
}
