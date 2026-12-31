package com.endava.cats.fuzzer.http;

import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.RepairHint;
import com.endava.cats.fuzzer.http.ErrorResponseHintExtractor.ValueDomain;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class ErrorResponseHintExtractorTest {

    @Test
    void shouldAttributeEchoedValueAndInferNumericDomain() {
        String body = "{\"trace\":\"java.lang.NumberFormatException: For input string: \\\"PDHLSJNYYPAJDAJQNUVVV\\\"\"}";
        Map<String, String> sent = Map.of("QTY", "PDHLSJNYYPAJDAJQNUVVV", "Total", "XZSYBFLKVC");

        RepairHint hint = ErrorResponseHintExtractor.extract(body, sent);

        Assertions.assertThat(hint.isActionable()).isTrue();
        Assertions.assertThat(hint.blamedFields()).containsExactly("QTY");
        Assertions.assertThat(hint.domain()).isEqualTo(ValueDomain.INTEGER);
    }

    @Test
    void shouldExtractAllowedLiteralsAndAttributeNamedField() {
        String body = "{\"message\":\"Invalid parameter order: must be one of [asc, desc]\"}";
        Map<String, String> sent = Map.of("order", "RANDOM", "limit", "20");

        RepairHint hint = ErrorResponseHintExtractor.extract(body, sent);

        Assertions.assertThat(hint.isActionable()).isTrue();
        Assertions.assertThat(hint.blamedFields()).containsExactly("order");
        Assertions.assertThat(hint.domain()).isEqualTo(ValueDomain.ALLOWED_LITERAL);
        Assertions.assertThat(hint.allowedLiterals()).containsExactly("asc", "desc");
    }

    @ParameterizedTest
    @CsvSource({
            "Cannot deserialize LocalDateTime for createdAt, createdAt, DATE_TIME",
            "Invalid date format yyyy-MM-dd for startDate, startDate, DATE",
            "Invalid UUID string for accountId, accountId, UUID",
            "fromAddress must start with 0x, fromAddress, HEX_ADDRESS",
            "Invalid Ethereum address for recipientAddress, recipientAddress, HEX_ADDRESS",
            "Cannot deserialize Boolean for active, active, BOOLEAN"
    })
    void shouldInferSpecializedDomainsFromErrorBodies(String body, String field, ValueDomain expected) {
        RepairHint hint = ErrorResponseHintExtractor.extract(body, Map.of(field, "BADVAL"));

        Assertions.assertThat(hint.isActionable()).isTrue();
        Assertions.assertThat(hint.blamedFields()).contains(field);
        Assertions.assertThat(hint.domain()).isEqualTo(expected);
    }

    @Test
    void shouldReturnEmptyHintForBlankOrOpaqueErrors() {
        Assertions.assertThat(ErrorResponseHintExtractor.extract("", Map.of("a", "foo")).isActionable()).isFalse();
        Assertions.assertThat(ErrorResponseHintExtractor.extract("Bad Request", Map.of("a", "foo")).isActionable()).isFalse();
        Assertions.assertThat(ErrorResponseHintExtractor.extract("NumberFormatException", Map.of()).isActionable()).isFalse();
        Assertions.assertThat(ErrorResponseHintExtractor.extract("NumberFormatException", null).isActionable()).isFalse();
    }

    @Test
    void shouldHandleNestedFieldPathsWordBoundariesRegexNumberCuesAndLiteralCaps() {
        RepairHint nested = ErrorResponseHintExtractor.extract(
                "Field count must be an integer, not 'xyz'",
                Map.of("meta#count", "ab", "x", "ab"));
        Assertions.assertThat(nested.blamedFields()).containsExactly("meta#count");
        Assertions.assertThat(nested.domain()).isEqualTo(ValueDomain.INTEGER);

        RepairHint partialWord = ErrorResponseHintExtractor.extract(
                "Cannot reorder items: expected a number",
                Map.of("order", "x"));
        Assertions.assertThat(partialWord.blamedFields()).isEmpty();
        Assertions.assertThat(partialWord.isActionable()).isFalse();

        RepairHint capped = ErrorResponseHintExtractor.extract(
                "Invalid status: allowed values: ['A', \"B\", 'A', 'bad value!', 'C', 'D']",
                Map.of("status", "ZZZ"));
        Assertions.assertThat(capped.allowedLiterals()).containsExactly("A", "B", "C");
        Assertions.assertThat(capped.domain()).isEqualTo(ValueDomain.ALLOWED_LITERAL);
    }

    @Test
    void shouldIgnoreTwoCharEnglishStopWordsWhileStillAttributingIdField() {
        RepairHint twoCharNoise = ErrorResponseHintExtractor.extract(
                "Expected an integer in request to server",
                Map.of("in", "x", "to", "y"));
        Assertions.assertThat(twoCharNoise.blamedFields()).isEmpty();
        Assertions.assertThat(twoCharNoise.isActionable()).isFalse();

        RepairHint idField = ErrorResponseHintExtractor.extract(
                "Field id must be an integer",
                Map.of("id", "x"));
        Assertions.assertThat(idField.blamedFields()).containsExactly("id");
        Assertions.assertThat(idField.domain()).isEqualTo(ValueDomain.INTEGER);
    }

    @Test
    void shouldRepairBlamedHexAddressFieldToValid0xAddress() {
        RepairHint hint = ErrorResponseHintExtractor.extract(
                "fromAddress must start with 0x and contain 40 hex characters",
                Map.of("fromAddress", "123 Main St"));

        Assertions.assertThat(hint.isActionable()).isTrue();
        Assertions.assertThat(hint.domain()).isEqualTo(ValueDomain.HEX_ADDRESS);

        String repaired = InputRepairPlanner.applyDomainRepair(
                "{\"fromAddress\":\"123 Main St\"}",
                FuzzingData.builder().path("/transfer").build(),
                "fromAddress",
                hint,
                0).orElseThrow();
        Assertions.assertThat(repaired).matches("\\{\"fromAddress\":\"0x[0-9a-f]{40}\"}");

        Schema<String> shortSchema = new Schema<>();
        shortSchema.setType("string");
        shortSchema.setMaxLength(10);
        FuzzingData shortData = FuzzingData.builder().path("/transfer").requestPropertyTypes(Map.of("fromAddress", shortSchema)).build();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"fromAddress\":\"123 Main St\"}", shortData, "fromAddress", hint, 0))
                .isEmpty();

        Schema<String> upperSchema = new Schema<>();
        upperSchema.setType("string");
        upperSchema.setPattern("^0x[0-9A-F]{40}$");
        FuzzingData upperData = FuzzingData.builder().path("/transfer").requestPropertyTypes(Map.of("fromAddress", upperSchema)).build();
        Assertions.assertThat(InputRepairPlanner.applyDomainRepair("{\"fromAddress\":\"123 Main St\"}", upperData, "fromAddress", hint, 0))
                .isPresent()
                .get()
                .asString()
                .matches("\\{\"fromAddress\":\"0x[0-9A-F]{40}\"}");
    }
}
