package com.endava.cats.dsl.impl;

import com.endava.cats.dsl.api.Parser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class ContextExpressionParserTest {

    private static final String REQUEST_JSON = """
            {"userId": "u-42", "nested": {"id": 99}, "name": "Alice"}""";
    private static final String PATH_JSON = """
            {"id": "p-7", "tenant": "acme"}""";
    private static final String RESPONSE_JSON = """
            {"expiry": "2028-06-25", "token": "resp-tok"}""";

    private final ContextExpressionParser parser = new ContextExpressionParser();

    @Test
    void shouldReturnNullWhenExpressionIsNull() {
        Assertions.assertThat(parser.parse(null, Map.of())).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "request.userId, u-42",
            "$request.userId, u-42",
            "request.nested.id, 99",
            "request#nested.id, 99",
            "${request.name}, Alice"
    })
    void shouldResolveRequestJsonPath(String expression, String expected) {
        String actual = parser.parse(expression, Map.of(Parser.REQUEST, REQUEST_JSON));
        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "path.id, p-7",
            "$path.tenant, acme",
            "${path.id}, p-7"
    })
    void shouldResolvePathJsonPath(String expression, String expected) {
        String actual = parser.parse(expression, Map.of(Parser.PATH, PATH_JSON));
        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @Test
    void shouldResolveDirectContextVariableAndResponseFallback() {
        Map<String, String> ctx = Map.of("token", "ctx-tok", Parser.RESPONSE, RESPONSE_JSON);

        Assertions.assertThat(parser.parse("token", ctx)).isEqualTo("ctx-tok");
        Assertions.assertThat(parser.parse("${token}", ctx)).isEqualTo("ctx-tok");
        Assertions.assertThat(parser.parse("expiry", ctx)).isEqualTo("2028-06-25");
        Assertions.assertThat(parser.parse("response.token", ctx)).isEqualTo("resp-tok");
    }

    @ParameterizedTest
    @CsvSource({
            "token, resp-tok",
            "userId, u-42",
            "nested.id, 99",
            "${userId}, u-42",
            "user-${name}, user-Alice"
    })
    void shouldReadUnprefixedFieldsFromResponseFirstThenFallBackToRequest(String expression, String expected) {
        Map<String, String> context = Map.of(Parser.REQUEST, REQUEST_JSON, Parser.RESPONSE, RESPONSE_JSON);

        Assertions.assertThat(parser.parse(expression, context)).isEqualTo(expected);
    }

    @Test
    void shouldInterpolateEmbeddedPlaceholders() {
        Map<String, String> ctx = Map.of(
                "prefix", "ORD",
                Parser.REQUEST, REQUEST_JSON,
                Parser.PATH, PATH_JSON);

        Assertions.assertThat(parser.parse("User-${request.userId}", ctx)).isEqualTo("User-u-42");
        Assertions.assertThat(parser.parse("${prefix}-${request.nested.id}-${path.tenant}", ctx))
                .isEqualTo("ORD-99-acme");
    }

    @Test
    void shouldFailSoftWhenKeysOrPathsAreMissing() {
        Map<String, String> ctx = Map.of(Parser.REQUEST, REQUEST_JSON);

        Assertions.assertThat(parser.parse("request.unknown", ctx)).isEqualTo("request.unknown");
        Assertions.assertThat(parser.parse("path.missing", ctx)).isEqualTo("path.missing");
        Assertions.assertThat(parser.parse("${missing}", ctx)).isEqualTo("${missing}");
        Assertions.assertThat(parser.parse("User-${missing}", ctx)).isEqualTo("User-${missing}");
        Assertions.assertThat(parser.parse("request.userId", null)).isEqualTo("request.userId");
    }

    @Test
    void shouldNotEvaluateLegacyReflectiveTypeExpressions() {
        String spel = "T(java.util.UUID).randomUUID().toString()";
        Assertions.assertThat(parser.parse(spel, Map.of())).isEqualTo(spel);
    }
}
