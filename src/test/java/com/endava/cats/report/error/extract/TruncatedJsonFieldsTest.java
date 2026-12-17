package com.endava.cats.report.error.extract;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class TruncatedJsonFieldsTest {
    @Test
    void shouldRecoverEnvelopeFieldsAndOnlyCompleteValidationItems() {
        String body = "{\"code\":\"OUTER\",\"error\":{\"code\":\"INNER\",\"status\":422,\"metadata\":true,\"errors\":[{\"msg\":\"complete\"},{\"msg\":\"unfinished";

        var recovered = TruncatedJsonFields.validation(body, 10);

        assertThat(recovered.fields().get("code").getAsString()).isEqualTo("INNER");
        assertThat(recovered.fields().get("status").getAsString()).isEqualTo("422");
        assertThat(recovered.fields().has("metadata")).isFalse();
        assertThat(recovered.items()).singleElement().satisfies(item ->
                assertThat(item.getAsJsonObject().get("msg").getAsString()).isEqualTo("complete"));
    }

    @Test
    void shouldKeepTheEnvelopeCodeAndRespectTheValidationItemLimit() {
        String body = "{\"error\":{\"code\":\"INNER\"},\"code\":\"OUTER\",\"detail\":[{\"msg\":\"first\"},{\"msg\":\"second\"}],\"message\":\"Recovered\"}";

        var recovered = TruncatedJsonFields.validation(body, 2);

        assertThat(recovered.fields().get("code").getAsString()).isEqualTo("INNER");
        assertThat(recovered.fields().get("message").getAsString()).isEqualTo("Recovered");
        assertThat(recovered.items()).hasSize(2);
        assertThat(TruncatedJsonFields.validation(body, 1).items()).isEmpty();
        assertThat(TruncatedJsonFields.validation("{\"detail\":[{\"msg\":\"first\"},{\"msg\":\"second\"}]}", 1).items())
                .singleElement().satisfies(item -> assertThat(item.getAsJsonObject().get("msg").getAsString()).isEqualTo("first"));
    }

    @Test
    void shouldKeepFirstDuplicateAndDocumentOrderWhileIgnoringIncompleteValues() {
        String body = "{\"message\":\"first\\nline\",\"nested\":{\"message\":\"second\",\"code\":\"E1\"},\"detail\":\"cut";

        assertThat(TruncatedJsonFields.recover(body)).containsExactly(
                Map.entry("message", "first\nline"), Map.entry("code", "E1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"trace", "stackTrace", "stack", "exceptionTrace", "stack_trace", "backtrace"})
    void shouldRecoverUnterminatedStackTraces(String key) {
        assertThat(TruncatedJsonFields.trace("{\"" + key + "\":\"failure\\n at frame"))
                .isEqualTo("failure\n at frame");
    }

    @Test
    void shouldReturnNoFieldsOrTraceWhenNoneSurvived() {
        assertThat(TruncatedJsonFields.recover("{\"message\":\"cut")).isEmpty();
        assertThat(TruncatedJsonFields.trace("{\"message\":\"bad\"")).isEmpty();
    }

    @Test
    void shouldPreserveMalformedUnicodeEscapesRatherThanLoseTheMessage() {
        String malformed = "bad " + '\\' + "u12xz";

        assertThat(TruncatedJsonFields.unescape(malformed)).isEqualTo(malformed);
        assertThat(TruncatedJsonFields.unescape("a\\n\\\"b\\\"\\t\\u0041")).isEqualTo("a\n\"b\"\tA");
    }
}
