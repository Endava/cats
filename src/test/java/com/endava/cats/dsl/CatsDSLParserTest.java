package com.endava.cats.dsl;

import com.endava.cats.dsl.api.Parser;
import com.endava.cats.util.CatsRandom;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class CatsDSLParserTest {

    @BeforeAll
    static void init() {
        CatsRandom.initRandom(42L);
    }

    public static final String JSON = """
            {
                "filed1": "113",
                "expiry": "2018-06-25",
                "match": "NOT"
              }""";

    @Test
    void shouldReturnSameValue() {
        String initial = "test";
        String actual = CatsDSLParser.parseAndGetResult(initial, Map.of());

        Assertions.assertThat(actual).isEqualTo(initial);
    }

    @Test
    void shouldReturnNullWhenValueIsNull() {
        Assertions.assertThat(CatsDSLParser.parseAndGetResult(null, Map.of())).isNull();
    }

    @Test
    void shouldNotEvaluateRetiredReflectiveTypeExpressions() {
        String initial = "T(java.time.OffsetDateTime).now().plusDays(2)";
        String actual = CatsDSLParser.parseAndGetResult(initial, Map.of());

        Assertions.assertThat(actual).isEqualTo(initial);
    }

    @ParameterizedTest
    @CsvSource({
            "$request.expiry, 2018-06-25",
            "${request.expiry}, 2018-06-25",
            "User-${request.filed1}, User-113"
    })
    void shouldParseFromRequest(String expression, String expected) {
        String actual = CatsDSLParser.parseAndGetResult(expression, Map.of(Parser.REQUEST, JSON));

        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @Test
    void shouldParseFromPathAndResponseContext() {
        Assertions.assertThat(CatsDSLParser.parseAndGetResult("$path.expiry", Map.of(Parser.PATH, JSON)))
                .isEqualTo("2018-06-25");
        Assertions.assertThat(CatsDSLParser.parseAndGetResult("${expiry}", Map.of(Parser.RESPONSE, JSON)))
                .isEqualTo("2018-06-25");
    }

    @Test
    void shouldGetSystemVariable() {
        String actual = CatsDSLParser.parseAndGetResult("$$PATH", null);
        Assertions.assertThat(actual).isNotBlank();
    }

    @Test
    void shouldResolveEnvironmentVariableFromContext() {
        String actual = CatsDSLParser.parseAndGetResult("$$CATS_ENV_FILE_TOKEN", Map.of("CATS_ENV_FILE_TOKEN", "from-file"));

        Assertions.assertThat(actual).isEqualTo("from-file");
    }

    @Test
    void shouldGetNotFoundSystemVariable() {
        String actual = CatsDSLParser.parseAndGetResult("$$cats", null);
        Assertions.assertThat(actual).isEqualTo("not_found_$$cats");
    }

    @ParameterizedTest
    @CsvSource({"2023-02-02,2023-02-02", "${variable}-02-02,2023-02-02"})
    void shouldParseDateStringAsDate(String input, String parsedOutput) {
        String actual = CatsDSLParser.parseAndGetResult(input, Map.of("name", "john", "variable", "2023"));
        Assertions.assertThat(actual).isEqualTo(parsedOutput);
    }

    @Test
    void shouldParseShorthandNumeric() {
        String actual = CatsDSLParser.parseAndGetResult("#(numeric(16))", Map.of());
        Assertions.assertThat(actual).hasSize(16).matches("[0-9]+");
    }

    @Test
    void shouldParseShorthandUuid() {
        String actual = CatsDSLParser.parseAndGetResult("#(uuid)", Map.of());
        Assertions.assertThat(actual).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @Test
    void shouldParseShorthandEmail() {
        String actual = CatsDSLParser.parseAndGetResult("#(email)", Map.of());
        Assertions.assertThat(actual).matches("[a-z]{10}@cats\\.io");
    }
}
