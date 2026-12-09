package com.endava.cats.util;

import com.endava.cats.args.ReportingArguments;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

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
}
