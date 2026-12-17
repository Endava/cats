package com.endava.cats.report.error.mask;

import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@QuarkusTest
class ErrorSignatureMaskerTest {

    @Test
    void shouldPreferTheSameItemsInputOverAnUnrelatedSingleRequestValue() {
        String body = """
                {"detail":[{"msg":"Unexpected token 'A' at position 0","input":"%s"}]}""";
        var vocabulary = RequestVocabulary.from("{\"note\":\"Alpha\"}", null, null);
        var mismatch = ErrorSignatureMasker.signatureOf(body.formatted("Beta"), null, vocabulary);
        var match = ErrorSignatureMasker.signatureOf(body.formatted("Alpha"), null, vocabulary);
        Assertions.assertThat(mismatch.tokens()).contains("'A'");
        Assertions.assertThat(match.tokens()).contains("'<INPUT>'");
        var rule = ErrorSignatureMasker.signatureOf("Rule 'A' at stage 0", null, vocabulary);
        Assertions.assertThat(rule.tokens()).contains("'A'");
    }

    @Test
    void shouldKeepTheSameSignatureWhenAParseErrorEchoesDifferentRootStringInputs() {
        ErrorSignature first = rootStringSignature("TOKEN_ALPHA");
        ErrorSignature second = rootStringSignature("TOKEN_BETA");

        Assertions.assertThat(first).isEqualTo(second);
        Assertions.assertThat(String.join(" ", first.tokens())).isEqualTo("Cannot deserialize from String value ('<INPUT>')");
        Assertions.assertThat(first).isNotEqualTo(ErrorSignatureMasker.signatureOf(
                "{\"message\":\"Cannot read properties of undefined (reading 'id')\"}", null, RequestVocabulary.EMPTY));
    }

    private static ErrorSignature rootStringSignature(String value) {
        String body = JsonUtils.GSON.toJson(Map.of("message", "Cannot deserialize from String value ('%s')".formatted(value)));
        return ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.from(JsonUtils.GSON.toJson(value), null, null));
    }

    @Test
    void shouldPreserveTheRuleEvenWhenItContainsTheNameOfTheField() {
        var vocabulary = RequestVocabulary.from("{\"email\":\"\"}", null, null, List.of("body.email"));
        String message = "email: must be a well-formed email address";
        var signature = ErrorSignatureMasker.signatureOf(message, null, vocabulary);
        Assertions.assertThat(String.join(" ", signature.tokens())).isEqualTo("<FIELD>: must be a well-formed email address");
        // The rule word is only a candidate. Mining generalizes it only after another field produces the same pattern.
        Assertions.assertThat(signature.withFieldMasked().tokens()).containsExactly("<FIELD>:", "must", "be", "a", "well-formed", "<FIELD>", "address");
    }

    @Test
    void shouldMaskCompleteLongEchoesWithoutTreatingAPrefixAsEvidence() {
        String prefix = "A" + "\u0301".repeat(300);
        var vocabulary = RequestVocabulary.from(JsonUtils.GSON.toJson(prefix + "xyz"), null, null);
        Assertions.assertThat(ErrorSignatureMasker.maskText("Rejeté " + prefix + "xyz", vocabulary)).isEqualTo("Rejeté <INPUT>");
        Assertions.assertThat(ErrorSignatureMasker.maskText("Rejeté " + prefix + "abc", vocabulary)).endsWith("abc");
    }

    @Test
    void shouldRecognizeTransformedDataButPreserveOrdinaryWords() {
        var vocabulary = RequestVocabulary.from("{\"role\":\"trial-abc\",\"name\":\"USER\"}", null, null);
        Assertions.assertThat(ErrorSignatureMasker.maskText("Unknown user TRIAL-ABC", vocabulary)).isEqualTo("Unknown user <INPUT>");
    }

    @Test
    void shouldMaskTheReportedCharacterOnlyWhenItOccursAtThatPositionInTheInput() {
        String detail = """
                {"detail":[{"loc":["body","id"],"type":"uuid_parsing","msg":"invalid character `%s` at 1",
                "input":"aX","ctx":{"error":"invalid character `%s` at 1"}}""";
        String item = detail.formatted("X", "X");
        var full = ErrorSignatureMasker.signatureOf(item + "]}", null, RequestVocabulary.EMPTY);
        var cut = ErrorSignatureMasker.signatureOf(item + ",{", null, RequestVocabulary.EMPTY);
        Assertions.assertThat(cut).isEqualTo(full);
        Assertions.assertThat(String.join(" ", full.tokens())).contains("`<INPUT>` at NUM");
        var rule = ErrorSignatureMasker.signatureOf(detail.formatted("Y", "Y") + "]}", null, RequestVocabulary.EMPTY);
        Assertions.assertThat(rule.tokens()).contains("`Y`");
        var special = ErrorSignatureMasker.signatureOf(detail.formatted("$", "$") + "]}", null, RequestVocabulary.EMPTY);
        Assertions.assertThat(special.tokens()).contains("`$`");
    }

    @Test
    void shouldPreserveOrdinaryWordsInProseAndMaskExplicitValues() {
        var request = RequestVocabulary.from("{\"mode\":\"cookie\"}", null, null);
        String message = "A token is required in the payload or cookie.";
        Assertions.assertThat(ErrorSignatureMasker.maskText(message, request)).isEqualTo(message);
        Assertions.assertThat(ErrorSignatureMasker.maskText("Invalid mode 'cookie'", request)).isEqualTo("Invalid mode '<INPUT>'");
        var query = RequestVocabulary.from(null, "/orders?sortBy=foo", "/orders");
        Assertions.assertThat(ErrorSignatureMasker.maskText("sortBy was foo.", query)).isEqualTo("sortBy was <INPUT>.");
    }

    @Test
    void shouldDecodeRubyInspectionAndMaskOnlyTheNulTerminatedEcho() {
        var request = RequestVocabulary.from(JsonUtils.GSON.toJson(Map.of("name", "WN\0JZ")), null, null);
        String inspected = "#<DbError:" + JsonUtils.GSON.toJson("Syntax error: \"'WN\"\nWHERE name = 'WN") + ">";
        String body = JsonUtils.GSON.toJson(Map.of("exception", inspected));
        var error = ErrorSignatureMasker.signatureOf(body, null, request);
        Assertions.assertThat(error.errorType()).isEqualTo("DbError");
        Assertions.assertThat(String.join(" ", error.tokens())).contains("WHERE name = '<INPUT>").doesNotContain("WN");
        Assertions.assertThat(ErrorSignatureMasker.maskText("WN failed", request)).isEqualTo("WN failed");
    }

    static Stream<Arguments> maskedDetails() {
        return Stream.of(
                Arguments.of("Unknown job '4.9E-324' with Config(name=4.9E-324)", "{\"name\":4.9E-324}", null, null,
                        "Unknown job '<INPUT>' with Config(name=<INPUT>)"),
                Arguments.of("Value must be below 1.2e+3", "{\"age\":1200}", null, null, "Value must be below NUM"),
                Arguments.of("{\"title\":\"Bad Request\",\"detail\":\"name: must not be blank\"}", "{\"name\":\"\"}", null, null,
                        "<FIELD>: must not be blank"),
                Arguments.of("{\"detail\":\"items[0].price: must be positive\"}", "{\"items\":[{\"price\":-1}]}", null, null,
                        "<FIELD>: must be positive"),
                Arguments.of("{\"detail\":\"users[0][email]: is invalid\"}", "{\"users\":[{\"email\":\"bad\"}]}", null, null,
                        "<FIELD>: is invalid"),
                Arguments.of("{\"message\":\"Unexpected token 'X' at position 0\"}", "{\"code\":\"Xabc\"}", null, null,
                        "Unexpected token '<INPUT>' at position NUM"),
                Arguments.of("{\"message\":\"Unexpected token 'Y' at position 0\"}", "{\"code\":\"Xabc\"}", null, null,
                        "Unexpected token 'Y' at position NUM"),
                Arguments.of("{\"message\":\"Value \\\"hello world\\\" is invalid\"}", "{\"note\":\"hello world\"}", null, null,
                        "Value \"<INPUT>\" is invalid"),
                Arguments.of("{\"message\":\"Unable to determine status\"}", "{\"to\":\"0xabc\"}", null, null,
                        "Unable to determine status"),
                Arguments.of("{\"message\":\"For input string: \\\"a14f5\\\" under radix 16\"}", null,
                        "http://localhost/accounts/0xa14f5/balance", "/accounts/{id}/balance",
                        "For input string: \"<INPUT>\" under radix NUM"),
                Arguments.of("{\"message\":\"Cannot invoke \\\"String.length()\\\" because \\\"val\\\" is null\"}", null, null, null,
                        "Cannot invoke \"String.length()\" because \"val\" is null"),
                Arguments.of("{\"message\":\"age must be less than 100 but was 12345\"}", "{\"age\":12345}", null, null,
                        "age must be less than NUM but was NUM"),
                Arguments.of("{\"message\":\"not one of [A, B, C]\"}", null, null, null, "not one of [LIST]"),
                Arguments.of("{\"message\":\"Couldn't parse date string ' OR '1'='1.\"}", null,
                        "http://localhost/projects?startDate=%27+OR+%271%27%3D%271", null, "Couldn't parse date string <INPUT>."),
                Arguments.of("{\"error\":\"Bad Request\",\"message\":\"'' OR 1=1' isn't a valid language code\"}", "lang=%27+OR+1%3D1",
                        null, null, "'<INPUT>' isn't a valid language code"),
                Arguments.of("{\"message\":\"failed on the 'email' tag\"}", "{\"mail\":\"not-an-email\"}", null, null,
                        "failed on the 'email' tag")
        );
    }

    @ParameterizedTest
    @MethodSource("maskedDetails")
    void shouldMaskEchoedRequestDataAndVariableParts(String body, String payload, String url, String contractPath, String expected) {
        ErrorSignature signature = ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.from(payload, url, contractPath));

        Assertions.assertThat(String.join(" ", signature.tokens())).isEqualTo(expected);
    }

    @Test
    void shouldMaskEveryMessageAndKeepTheSameTemplateWhateverTheOrderOrCount() {
        RequestVocabulary vocabulary = RequestVocabulary.from("{\"name\":\"\",\"email\":\"\",\"city\":\"\"}", null, null);
        ErrorSignature oneField = ErrorSignatureMasker.signatureOf("{\"messages\":[\"name - must not be blank\"]}", null, vocabulary);
        ErrorSignature threeFields = ErrorSignatureMasker.signatureOf(
                "{\"messages\":[\"email - must not be blank\",\"city - must not be null\",\"name - must not be blank\"]}", null, vocabulary);
        ErrorSignature reordered = ErrorSignatureMasker.signatureOf(
                "{\"messages\":[\"city - must not be null\",\"name - must not be blank\",\"email - must not be blank\"]}", null, vocabulary);

        Assertions.assertThat(String.join(" ", oneField.tokens())).isEqualTo("<FIELD> - must not be blank");
        Assertions.assertThat(String.join(" ", threeFields.tokens())).isEqualTo("<FIELD> - must not be blank; <FIELD> - must not be null");
        Assertions.assertThat(reordered).isEqualTo(threeFields);
    }

    @Test
    void shouldKeepAtMostFiveDistinctMessages() {
        String body = "{\"errors\":[\"a1 x\",\"b x\",\"c x\",\"d x\",\"e x\",\"f x\"]}";

        Assertions.assertThat(String.join(" ", ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.EMPTY).tokens()))
                .isEqualTo("a1 x; b x; c x; d x; e x");
    }

    @Test
    void shouldRecoverTypeAndDetailFromTruncatedJson() {
        String truncated = "{\"timestamp\":\"2026-11-10T18:58:25.912+0000\",\"status\":500,\"error\":\"Internal Server Error\","
                + "\"message\":\"Unable to determine sync status of node\",\"path\":\"/0x96a5c91cc5200ba51fc15439245d2ffa1caa83";

        ErrorSignature signature = ErrorSignatureMasker.signatureOf(truncated, null, RequestVocabulary.EMPTY);

        Assertions.assertThat(signature.errorType()).isEqualTo("Internal Server Error");
        Assertions.assertThat(String.join(" ", signature.tokens())).isEqualTo("Unable to determine sync status of node");
    }

    @Test
    void shouldKeepErrorTypeAndStackFrameOutOfTheTokens() {
        String body = "{\"title\":\"NullPointerException\",\"detail\":\"boom\",\"trace\":\"at com.acme.OrderService.create(OrderService.java:88)\"}";

        ErrorSignature signature = ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.EMPTY);

        Assertions.assertThat(signature).isEqualTo(new ErrorSignature("NullPointerException", java.util.List.of("boom"),
                "com.acme.OrderService.create@OrderService.java:88"));
        Assertions.assertThat(signature.code()).as("a title is free text").isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"exception\":\"PatternSyntaxException\",\"message\":\"Unclosed group\"}|PatternSyntaxException",
            "{\"code\":\"ORD-17\",\"message\":\"Order locked\"}|ORD-17",
            "{\"exception\":\"AppException\",\"code\":\"USR-001\",\"message\":\"failed\"}|AppException USR-001",
            "{\"code\":\"INTERNAL_SERVER_ERROR\",\"message\":\"Rejected\"}|''",
            "{\"code\":\"BadRequest\",\"message\":\"Rejected\"}|''",
            "{\"error\":\"Order locked\"}|''",
            "{\"type\":\"https://tools.ietf.org/html/rfc9110#section-15.5.1\",\"title\":\"Bad Request\"}|''",
            "KeyError: 'width'|''"})
    void shouldKeepOnlyIdentifyingCodesAsTheTypedIdentity(String body, String code) {
        Assertions.assertThat(ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.EMPTY).code()).isEqualTo(code);
    }

    @Test
    void shouldUseASpecificProblemTypeAsTheTypedIdentity() {
        String body = "{\"type\":\"https://api.test/problems/out-of-stock\",\"title\":\"Conflict\",\"detail\":\"Item sold out\"}";
        var signature = ErrorSignatureMasker.signatureOf(body, null, RequestVocabulary.EMPTY);
        Assertions.assertThat(signature.code()).startsWith("type-").hasSize(17);
        Assertions.assertThat(signature.errorType()).endsWith("[" + signature.code() + "]");
    }

    @Test
    void shouldMaskVariablePartsOfErrorTypesButKeepNumericCodes() {
        Assertions.assertThat(ErrorSignatureMasker.signatureOf("{\"error\":\"User 123 not found\"}", null, RequestVocabulary.EMPTY).errorType())
                .isEqualTo("User NUM not found");
        Assertions.assertThat(ErrorSignatureMasker.signatureOf("{\"code\":\"404\",\"message\":\"missing\"}", null, RequestVocabulary.EMPTY).errorType())
                .isEqualTo("404");
    }

    @Test
    void shouldUseFallbackDetailsOnlyForEmptyBodies() {
        Assertions.assertThat(ErrorSignatureMasker.signatureOf("", null, RequestVocabulary.EMPTY))
                .isEqualTo(new ErrorSignature(ErrorSignatureMasker.EMPTY_TYPE, List.of(), ""));
        Assertions.assertThat(ErrorSignatureMasker.signatureOf("[Empty response body]", "Unexpected code 500", RequestVocabulary.EMPTY).tokens())
                .containsExactly("Unexpected", "code", "NUM");
    }

    @Test
    void shouldPreserveUnquotedProseWordWhenMessageQuotesARequestField() {
        RequestVocabulary withKeyAndNonce = RequestVocabulary.from(
                "{\"key\":\"abc\",\"nonce\":\"xyz\"}", "/sys/unseal", "/sys/unseal", List.of("body.nonce"));
        RequestVocabulary withKeyMutated = RequestVocabulary.from(
                "{\"key\":\"abc\",\"migrate\":false}", "/sys/unseal", "/sys/unseal", List.of("body.key"));
        RequestVocabulary withoutMutatedFields = RequestVocabulary.from(
                "{\"key\":\"abc\",\"nonce\":\"xyz\"}", "/sys/unseal", "/sys/unseal");

        ErrorSignature nonceDup = ErrorSignatureMasker.signatureOf("{\"errors\":[\"failed to parse JSON input: duplicate key 'nonce' in object\"]}", null, withKeyAndNonce);
        ErrorSignature keyDup = ErrorSignatureMasker.signatureOf("{\"errors\":[\"failed to parse JSON input: duplicate key 'key' in object\"]}", null, withKeyMutated);
        ErrorSignature baselineDup = ErrorSignatureMasker.signatureOf("{\"errors\":[\"failed to parse JSON input: duplicate key 'nonce' in object\"]}", null, withoutMutatedFields);

        Assertions.assertThat(String.join(" ", nonceDup.tokens())).isEqualTo("failed to parse JSON input: duplicate key 'nonce' in object");
        Assertions.assertThat(String.join(" ", keyDup.tokens())).isEqualTo("failed to parse JSON input: duplicate key 'key' in object");
        Assertions.assertThat(String.join(" ", baselineDup.tokens())).isEqualTo("failed to parse JSON input: duplicate key 'nonce' in object");
    }

    @Test
    void shouldPreserveEvidenceBeforeMaskingQuotedFieldsForTheReport() {
        RequestVocabulary renamed = RequestVocabulary.from(
                "{\"max_versions\":10}", "/secret/config", "/secret/config", List.of("body.max_versions"));
        RequestVocabulary commonWord = RequestVocabulary.from(
                "{\"type\":\"kv\"}", "/sys/mounts", "/sys/mounts", List.of("body.type"));

        ErrorSignature renamedSig = ErrorSignatureMasker.signatureOf(
                "{\"errors\":[\"Field validation for 'MaxVersions' failed\"]}", null, renamed);
        ErrorSignature commonSig = ErrorSignatureMasker.signatureOf(
                "{\"errors\":[\"duplicate key 'type' in object\"]}", null, commonWord);

        Assertions.assertThat(String.join(" ", renamedSig.tokens())).isEqualTo("Field validation for 'MaxVersions' failed");
        Assertions.assertThat(renamedSig.withFieldMasked().tokens()).contains("<FIELD>");
        Assertions.assertThat(commonSig.withFieldMasked().tokens()).containsExactly("duplicate", "key", "<FIELD>", "in", "object");
    }

    @Test
    void shouldPrioritizeMutatedFieldsOverIncidentalPayloadKeys() {
        RequestVocabulary vocabulary = RequestVocabulary.from(
                "{\"input\":\"abc\",\"limit\":10}", "/items", "/items", List.of("body.limit"));

        ErrorSignature signature = ErrorSignatureMasker.signatureOf(
                "{\"message\":\"invalid input: limit must be positive\"}", null, vocabulary);

        Assertions.assertThat(String.join(" ", signature.tokens())).isEqualTo("invalid input: limit must be positive");
        Assertions.assertThat(String.join(" ", signature.withFieldMasked().tokens())).isEqualTo("invalid input: <FIELD> must be positive");
    }
}
