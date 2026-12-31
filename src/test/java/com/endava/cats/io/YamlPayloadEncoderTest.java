package com.endava.cats.io;

import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

import java.util.List;
import java.util.Map;

@QuarkusTest
class YamlPayloadEncoderTest {

    @Test
    void shouldEncodeJsonObjectToYamlWithoutDocStartMarker() {
        String yaml = YamlPayloadEncoder.encode("{\"name\":\"pet\",\"count\":3,\"tags\":[\"a\",\"b\"]}", true);

        Assertions.assertThat(yaml)
                .doesNotStartWith("---")
                .contains("name: \"pet\"")
                .contains("count: 3")
                .contains("tags:");
    }

    @Test
    void shouldPreserveStringTypesForNumericAndYaml11ScalarsAndKeys() {
        String json = """
                {
                  "zip": "12345",
                  "negative": "-5",
                  "octal": "0123",
                  "decimal": "3.14",
                  "ratio": "4_3",
                  "time": "12:30",
                  "date": "2026-01-01",
                  "country": "NO",
                  "yesVal": "yes",
                  "flagStr": "true",
                  "nullStr": "null",
                  "eqStr": "=",
                  "realInt": 12345,
                  "realFloat": 3.14,
                  "realBool": true,
                  "realNull": null,
                  "mixed": ["123", 456, "12:30"],
                  "12345": "numKey",
                  "12:30": "timeKey",
                  "NO": "boolKey"
                }
                """;

        String encoded = YamlPayloadEncoder.encode(json, true);
        Object parsed = new Yaml().load(encoded);

        Assertions.assertThat(parsed).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<Object, Object> map = (Map<Object, Object>) parsed;
        Assertions.assertThat(map)
                .containsEntry("zip", "12345")
                .containsEntry("negative", "-5")
                .containsEntry("octal", "0123")
                .containsEntry("decimal", "3.14")
                .containsEntry("ratio", "4_3")
                .containsEntry("time", "12:30")
                .containsEntry("date", "2026-01-01")
                .containsEntry("country", "NO")
                .containsEntry("yesVal", "yes")
                .containsEntry("flagStr", "true")
                .containsEntry("nullStr", "null")
                .containsEntry("eqStr", "=")
                .containsEntry("realInt", 12345)
                .containsEntry("realFloat", 3.14)
                .containsEntry("realBool", true)
                .containsEntry("realNull", null)
                .containsEntry("mixed", List.of("123", 456, "12:30"))
                .containsEntry("12345", "numKey")
                .containsEntry("12:30", "timeKey")
                .containsEntry("NO", "boolKey");
    }

    @Test
    void shouldKeepLongStringsIntactWithoutLineSplitting() {
        String longProse = "This is a realistic multi-sentence prose payload exceeding eighty characters with dates 2026-01-01 and times 12:30 for round-trip verification.";
        String longUrl = "https://example.com/api/v1/resources/00f692dc-b39e-4bef-abb7-581187da010c/subresource?filter=active&sort=desc";
        String json = "{\"text\":\"" + longProse + "\",\"url\":\"" + longUrl + "\"}";

        String encoded = YamlPayloadEncoder.encode(json, true);
        Object parsed = new Yaml().load(encoded);

        Assertions.assertThat(encoded).doesNotContain("\n  ");
        Assertions.assertThat(parsed).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<Object, Object> map = (Map<Object, Object>) parsed;
        Assertions.assertThat(map)
                .containsEntry("text", longProse)
                .containsEntry("url", longUrl);
    }

    @ParameterizedTest
    @CsvSource({
            "12345678.9, 12345678.9",
            "1.0E-5, 0.000010",
            "1e2, 100",
            "10.00, 10.00",
            "1.00000000000000000000001, 1.00000000000000000000001",
            "123456789012345678901234567890, 123456789012345678901234567890"
    })
    void shouldKeepNumbersExactAndReadableByAllYamlParsers(String number, String expected) {
        Assertions.assertThat(YamlPayloadEncoder.encode("{\"a\":%s}".formatted(number), true)).isEqualTo("a: " + expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e400", "1e999999999", "1e-999999999", "-1.5e999999999", "0e-999999999", "1e2147483648"})
    void shouldNotReplaceVeryLargeNumbersWithText(String number) {
        String encoded = YamlPayloadEncoder.encode("{\"a\":%s}".formatted(number), true);
        Object parsed = new Yaml().load(encoded);

        Assertions.assertThat(encoded)
                .doesNotContainIgnoringCase("infinity")
                .hasSizeLessThan(2000);
        Assertions.assertThat(parsed).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<Object, Object> map = (Map<Object, Object>) parsed;
        Assertions.assertThat(map.get("a")).isInstanceOf(Number.class);
    }

    @ParameterizedTest
    @CsvSource({
            "1e999999999, 1.0E+999999999",
            "1e-999999999, 1.0E-999999999",
            "-1.5e999999999, -1.5E+999999999",
            "0e-999999999, 0.0E-999999999"
    })
    void shouldKeepExtremeExponentsCompactAndYamlFloatCompatible(String number, String expected) {
        Assertions.assertThat(YamlPayloadEncoder.encode("{\"a\":%s}".formatted(number), true))
                .isEqualTo("a: " + expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<<", "=", "*a", "&a", "!!x", "? a", "- a", "a: b", "a #b", "1_1", "0o17", "0x1F", "2026-01-01", "1.5", ".inf", "~", "null", "true", "on", "", " a", "%a", "@a", "`a", "[a", "{a", "|", ">", "a:"})
    void shouldKeepUnusualNamesAsText(String name) {
        Object parsed = new Yaml().load(YamlPayloadEncoder.encode(JsonUtils.GSON.toJson(Map.of(name, 1)), true));

        Assertions.assertThat(parsed).isEqualTo(Map.of(name, 1));
    }

    @Test
    void shouldPassThroughRawPayloadWhenInvalidJsonFlagSet() {
        String raw = "!!java.lang.Object {}";
        Assertions.assertThat(YamlPayloadEncoder.encode(raw, false)).isEqualTo(raw);
    }

    @Test
    void shouldPassThroughMalformedPayloadGracefully() {
        String malformed = "{not-json";
        Assertions.assertThat(YamlPayloadEncoder.encode(malformed, true)).isEqualTo(malformed);
    }

    @Test
    void shouldReturnEmptyStringForNullOrBlankPayload() {
        Assertions.assertThat(YamlPayloadEncoder.encode(null, true)).isEmpty();
        Assertions.assertThat(YamlPayloadEncoder.encode("   ", true)).isEmpty();
    }
}
