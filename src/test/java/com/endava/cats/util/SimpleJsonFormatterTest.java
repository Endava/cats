package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class SimpleJsonFormatterTest {

    @Test
    void shouldReturnNullWhenInputIsNull() {
        String result = SimpleJsonFormatter.formatJson(null);
        assertThat(result).isNull();
    }

    @Test
    void shouldReturnEmptyStringWhenInputIsEmpty() {
        String result = SimpleJsonFormatter.formatJson("");
        assertThat(result).isEmpty();
    }

    @Test
    void shouldFormatValidJsonString() {
        String input = "{\"key\":\"value\",\"array\":[1,2,3]}";
        String expected = "{\n  \"key\": \"value\",\n  \"array\": [\n    1,\n    2,\n    3\n  ]\n}";
        String result = SimpleJsonFormatter.formatJson(input);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    void shouldReturnOriginalStringWhenInputIsNotJson() {
        String input = "This is not JSON";
        String result = SimpleJsonFormatter.formatJson(input);
        assertThat(result).isEqualTo(input);
    }

    @Test
    void shouldHandleEscapedQuotesInJsonString() {
        String input = """
                {"key":"value with \\"escaped quotes\\""}
                """;
        String expected = "{\n  \"key\": \"value with \\\"escaped quotes\\\"\"\n}";
        String result = SimpleJsonFormatter.formatJson(input);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    void shouldHandleMalformedJsonWithExtraClosingBrackets() {
        String input = "{\"key\":\"value\"}}";
        String result = SimpleJsonFormatter.formatJson(input);
        assertThat(result).isNotNull();
    }

    @Test
    void shouldHandleMalformedJsonWithExtraClosingSquareBrackets() {
        String input = "[1,2,3]]";
        String result = SimpleJsonFormatter.formatJson(input);
        assertThat(result).isNotNull();
    }

    @Test
    void shouldHandleNestedStructures() {
        String input = "{\"outer\":{\"inner\":{\"deep\":\"value\"}}}";
        String result = SimpleJsonFormatter.formatJson(input);
        assertThat(result).contains("\"outer\":", "\"inner\":", "\"deep\": \"value\"");
    }

    @Test
    void shouldIndentEveryLevelUpToTheLimit() {
        String result = SimpleJsonFormatter.formatJson(nested(32));

        assertThat(result.lines()).hasSize(65).contains("  ".repeat(32) + "1");
    }

    @Test
    void shouldKeepLevelsBelowTheLimitOnOneLine() {
        String result = SimpleJsonFormatter.formatJson("[".repeat(32) + "{\"a\":[1,2],\"b\":{\"c\":3}},4" + "]".repeat(32));

        assertThat(result.lines()).contains("  ".repeat(32) + "{\"a\": [1,2],\"b\": {\"c\": 3}},", "  ".repeat(32) + "4");
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void shouldNotGrowQuadraticallyForDeeplyNestedJson(boolean complete) {
        String input = complete ? nested(1024) : "{\"n\":".repeat(1024);

        String result = SimpleJsonFormatter.formatJson(input);

        assertThat(result.length()).isLessThan(input.length() + 5_000);
        assertThat(result.replaceAll("\\s", "")).isEqualTo(input);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            32 | false
            33 | true
            """)
    void shouldDetectNestingBeyondTheIndentationLimit(int depth, boolean expected) {
        assertThat(SimpleJsonFormatter.isNestedBeyondIndentLimit(nested(depth))).isEqualTo(expected);
    }

    @Test
    void shouldIgnoreBracketsInsideStringsAndSiblingsWhenMeasuringNesting() {
        assertThat(SimpleJsonFormatter.isNestedBeyondIndentLimit("{\"a\":\"\\\"" + "[".repeat(100) + "\"}")).isFalse();
        assertThat(SimpleJsonFormatter.isNestedBeyondIndentLimit("[" + "[],".repeat(100) + "[]]")).isFalse();
        assertThat(SimpleJsonFormatter.isNestedBeyondIndentLimit(null)).isFalse();
    }

    private static String nested(int depth) {
        return "[".repeat(depth) + "1" + "]".repeat(depth);
    }
}
