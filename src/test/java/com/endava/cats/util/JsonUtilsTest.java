package com.endava.cats.util;

import com.google.gson.JsonElement;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

@QuarkusTest
class JsonUtilsTest {

    @ParameterizedTest
    @MethodSource("typedJsonValues")
    void shouldRoundTripTypedJsonValues(Class<?> type, Object value, String json) {
        var gson = JsonUtils.GSON_NO_PRETTY_PRINTING;

        Assertions.assertThat(gson.toJson(value, type)).isEqualTo(json);
        Assertions.assertThat(gson.fromJson(json, type)).isEqualTo(value);
    }

    static Stream<Arguments> typedJsonValues() {
        return Stream.of(
                Arguments.of(BigDecimal.class, new BigDecimal("1000.0100"), "1000.0100"),
                Arguments.of(Double.class, 2.5d, "2.5"),
                Arguments.of(Float.class, 0.0f, "0.0"),
                Arguments.of(Float.class, 1.0e-20f, "1.0E-20"),
                Arguments.of(Date.class, Date.from(Instant.parse("2026-03-15T00:00:00Z")), "\"2026-03-15\""),
                Arguments.of(Date.class, Date.from(Instant.parse("2026-03-15T00:12:34Z")), "\"2026-03-15T00:12:34Z\""),
                Arguments.of(Date.class, Date.from(Instant.parse("2026-03-15T00:00:00.001Z")), "\"2026-03-15T00:00:00.001Z\""),
                Arguments.of(LocalDate.class, LocalDate.of(2026, 3, 15), "\"2026-03-15\""));
    }

    @ParameterizedTest
    @ValueSource(classes = {BigDecimal.class, Double.class, Float.class, Date.class, LocalDate.class})
    void shouldPreserveExplicitNullForTypedJsonValues(Class<?> type) {
        var gson = JsonUtils.GSON_NO_PRETTY_PRINTING;

        Assertions.assertThat(gson.toJson(null, type)).isEqualTo("null");
        Assertions.assertThat(gson.fromJson("null", type)).isNull();
    }

    @Test
    void shouldPreserveFormKeysWithoutAValue() {
        JsonElement converted = JsonUtils.parseOrConvertToJsonElement("flag&label=ready");

        Assertions.assertThat(converted).isEqualTo(JsonUtils.parseAsJsonElement("{\"flag\":\"\",\"label\":\"ready\"}"));
    }

    @ParameterizedTest
    @CsvSource({"key,CATS,kCATSey", "anotherKey#subKey,CATS,subCATSKey"})
    void shouldInsertCharactersInFieldKeys(String key, String whatToInsert, String whatToCheck) {
        String json = """
                {
                    "key": "value",
                    "anotherKey" : {
                        "subKey": "subValue"
                    },
                    "anArray": [
                        {"arrKey1":"arrValue1"},
                        {"arrKey2":"arrValue2"}
                    ]
                }
                """;
        String newJson = JsonUtils.insertCharactersInFieldKey(json, key, whatToInsert);

        Assertions.assertThat(newJson).contains(whatToCheck);
    }

    @Test
    void shouldFindField() {
        String payload = "{\"field\":\"value\", \"anotherField\":{\"subfield\": \"otherValue\"}}";

        Assertions.assertThat(JsonUtils.isFieldInJson(payload, "anotherField#subfield")).isTrue();
    }

    @Test
    void shouldNotFindField() {
        String payload = "{\"field\":\"value\", \"anotherField\":{\"subfield\": \"otherValue\"}}";

        Assertions.assertThat(JsonUtils.isFieldInJson(payload, "anotherField#subfield#sub")).isFalse();
    }

    @Test
    void givenAPayloadWithPrimitiveAndNonPrimitiveFields_whenCheckingIfPropertiesArePrimitive_thenTheCheckIsProperlyPerformed() {
        String payload = "{\"field\":\"value\", \"anotherField\":{\"subfield\": \"otherValue\"}}";

        Assertions.assertThat(JsonUtils.isPrimitive(payload, "field")).isTrue();
        Assertions.assertThat(JsonUtils.isPrimitive(payload, "anotherField")).isFalse();
        Assertions.assertThat(JsonUtils.isPrimitive(payload, "anotherField#subfield")).isTrue();
    }

    @Test
    void givenAnInvalidJson_whenCallingIsValidJson_thenTheMethodReturnsFalse() {
        String payload = "\"field\":\"a";

        Assertions.assertThat(JsonUtils.isValidJson(payload)).isFalse();
    }

    @Test
    void givenAValidJson_whenCallingIsValidJson_thenTheMethodReturnsTrue() {
        String payload = "{\"field\":\"value\", \"anotherField\":{\"subfield\": \"otherValue\"}}";

        Assertions.assertThat(JsonUtils.isValidJson(payload)).isTrue();
    }

    @Test
    void shouldReturnNotValidJson() {
        boolean result = JsonUtils.isValidJson("{no");

        Assertions.assertThat(result).isFalse();
        Assertions.assertThat(JsonUtils.isValidJson("{a:1}")).isFalse();
        Assertions.assertThat(JsonUtils.isValidJson("{\"a\":1,}")).isFalse();
        Assertions.assertThat(JsonUtils.isValidJson("{\"a\":1} trailing")).isFalse();
        Assertions.assertThat(JsonUtils.isValidJson("{\"a\":NaN}")).isFalse();
    }

    @Test
    void shouldAcceptUnpairedSurrogatesAndDeeplyNestedJsonInIsValidJson() {
        Assertions.assertThat(JsonUtils.isValidJson("{\"a\":\"\uD800\"}")).isTrue();
        String deep = "{\"k\":".repeat(40) + "1" + "}".repeat(40);
        Assertions.assertThat(JsonUtils.isValidJson(deep)).isTrue();
    }

    @Test
    void shouldDeleteNode() {
        String payload = "{\"field\": 2}";
        String result = JsonUtils.deleteNode(payload, "$#field");

        Assertions.assertThat(result).isEqualTo("{}");
    }

    @Test
    void shouldReturnSamePayloadWhenFieldNotFound() {
        String result = JsonUtils.deleteNode(null, "$#field");

        Assertions.assertThat(result).isNull();
    }

    @Test
    void shouldBePrimitive() {
        boolean result = JsonUtils.isPrimitive("{\"test\":3}", "test");

        Assertions.assertThat(result).isTrue();
    }

    @Test
    void shouldBePrimitiveWithArray() {
        boolean result = JsonUtils.isPrimitive("[{\"test\":3}]", "test");

        Assertions.assertThat(result).isTrue();
    }

    @Test
    void shouldNotBePrimitive() {
        boolean result = JsonUtils.isPrimitive("{\"test\":{\"inner\": 4}}", "test");

        Assertions.assertThat(result).isFalse();
    }

    @Test
    void shouldNotBePrimitiveWithArray() {
        boolean result = JsonUtils.isPrimitive("[{\"test\":{\"inner\": 4}}]", "test");

        Assertions.assertThat(result).isFalse();
    }

    @Test
    void shouldBeObject() {
        boolean result = JsonUtils.isObject("[{\"test\":{\"inner\": 4}}]", "test");

        Assertions.assertThat(result).isTrue();
    }

    @Test
    void shouldBeArray() {
        boolean result = JsonUtils.isArray("[{\"test\":[{\"inner\": 4}]}]", "test");

        Assertions.assertThat(result).isTrue();
    }

    @Test
    void shouldThrowAndNotBeArray() {
        boolean result = JsonUtils.isArray("[{\"test\":[{\"inner\": 4}]}]", "cats");

        Assertions.assertThat(result).isFalse();
    }

    @Test
    void shouldNotBeArray() {
        boolean result = JsonUtils.isArray("[{\"test\":{\"inner\": 4}}]", "test");

        Assertions.assertThat(result).isFalse();
    }

    @Test
    void shouldNotBeObjectWhenInvalidPath() {
        boolean result = JsonUtils.isObject("[{\"test\":{\"inner\": 4}}]", "test_bad");

        Assertions.assertThat(result).isFalse();
    }

    @Test
    void shouldNotBeObjectWhenInvalidJson() {
        boolean result = JsonUtils.isObject("{not_json", "something");

        Assertions.assertThat(result).isFalse();
    }

    @Test
    void shouldNotBePrimitiveWhenInvalidJson() {
        boolean result = JsonUtils.isPrimitive("{not_json", "something");

        Assertions.assertThat(result).isFalse();
    }

    @ParameterizedTest
    @CsvSource(value = {"null", "{}", "\"{}\""}, nullValues = "null")
    void shouldReturnEmptyPayload(String payload) {
        Assertions.assertThat(JsonUtils.isEmptyPayload(payload)).isTrue();
    }

    @Test
    void shouldNotReturnEmptyPayload() {
        Assertions.assertThat(JsonUtils.isEmptyPayload("{\"id\": 2}")).isFalse();
    }

    @ParameterizedTest
    @CsvSource(value = {"prop1#prop2", "prop1#prop2#prop3", "prop1#prop2#prop3#prop4", "CatsGetSchemaget_user_users__user_id__get", "null"}, nullValues = "null")
    void shouldNotReturnCyclic(String properties) {
        Assertions.assertThat(JsonUtils.isCyclicReference(properties, 3)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"prop1#prop1#prop1#prop1", "prop1#prop2#prop3#prop1#prop2#prop1", "prop1#prop2#prop3#prop2#prop3#prop2", "prop1#prop2#prop1#prop1"})
    void shouldReturnCyclic(String properties) {
        Assertions.assertThat(JsonUtils.isCyclicReference(properties, 2)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "related_projects#related_projects.items#related_project_id",
            "related_teams#related_teams.items#related_team_id",
            "color_palette#color_palette.items#color",
            "user_settings#user_settings.items#user_setting_value",
            "a_b#a_b.items#a_b_c"})
    void shouldNotReturnCyclicWhenSnakeCaseLeafSharesAWordWithParentArray(String properties) {
        Assertions.assertThat(JsonUtils.isCyclicReference(properties, 2)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "children#children.items#children#children.items#children#children.items",
            "sub_items#sub_items.items#sub_items#sub_items.items#sub_items#sub_items.items",
            "filters#filters.items#filters.items#filters.items"})
    void shouldStillReturnCyclicForSelfReferencingArrays(String properties) {
        Assertions.assertThat(JsonUtils.isCyclicReference(properties, 2)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"tree_node#tree_node#tree_node", "parent#child#parent#child#parent#child"})
    void shouldStillReturnCyclicForSelfReferencingObjects(String properties) {
        Assertions.assertThat(JsonUtils.isCyclicReference(properties, 2)).isTrue();
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    void shouldDetectCyclicReferencesIndependentlyOfDefaultLocale() {
        Locale defaultLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));

            Assertions.assertThat(JsonUtils.isCyclicReference("TITLE#title#TITLE", 2)).isTrue();
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    void shouldReturnJsonWhenValid() {
        String json = """
                {"key": "value"}
                """;

        String result = JsonUtils.getAsJsonString(json);

        Assertions.assertThat(result).isEqualTo(json);
    }

    @ParameterizedTest
    @CsvSource({"$.sort[name][lastName],$.['sort[name][lastName]']", "$.sort[*],$.sort[*]", "$.sort[10],$.sort[10]", "additionalData.riskdata.[customFieldName],additionalData.riskdata.['[customFieldName]']",
            "$.sort[*].sort[name],$.sort[*].['sort[name]']", "platform_kubernetes_attributes[api_url],['platform_kubernetes_attributes[api_url]']",
            "param_gwOptions_[*option*],['param_gwOptions_[*option*]']", "$idempotency_key,['$idempotency_key']", "$.filter[],$.['filter[]']", "@id,['@id']", "table_extraction_settings.field_settings.*,table_extraction_settings.field_settings.['*']"})
    void shouldProperlyEncloseJsonPathsWithSquareBrackets(String path, String expected) {
        String actual = JsonUtils.escapeFullPath(path);
        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @Test
    void shouldReturnAllFieldsFromJson() {
        String json = """
                {
                    "key": "value",
                    "anotherKey" : {
                        "subKey": "subValue"
                    },
                    "anArray": [
                        {"arrKey1":"arrValue1"},
                        {"arrKey2":"arrValue2"}
                    ]
                }
                """;

        List<String> allKeys = JsonUtils.getAllFieldsOf(json);

        Assertions.assertThat(allKeys).containsOnly("key",
                "anotherKey",
                "anotherKey.subKey",
                "anArray",
                "anArray[0].arrKey1",
                "anArray[1].arrKey2");
    }

    @Test
    void shouldBeEqualAsStrings() {
        String s1 = "test";
        String s2 = "test";
        Assertions.assertThat(JsonUtils.equalAsJson(s1, s2)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"test, {'test':true}", "{'test':false}, test2", "test, 1"})
    void shouldNotBeEqualAsStrings(String s1, String s2) {
        Assertions.assertThat(JsonUtils.equalAsJson(s1, s2)).isFalse();
    }

    @Test
    void shouldBeArrayFalseForNullPayload() {
        Assertions.assertThat(JsonUtils.isArray("null", "test")).isFalse();
        Assertions.assertThat(JsonUtils.isArray(null, "test")).isFalse();

    }

    @Test
    void shouldBeEqualAsJsonString() {
        String payload = """
                {
                    "key": "value",
                    "anotherKey" : {
                        "subKey": "subValue"
                    },
                    "anArray": [
                        {"arrKey1":"arrValue1"},
                        {"arrKey2":"arrValue2"}
                    ]
                }
                """;
        JsonElement parsed = JsonUtils.parseOrConvertToJsonElement(payload);
        Assertions.assertThat(JsonUtils.equalAsJson(payload, parsed.toString())).isTrue();
    }

    @Test
    void shouldBeEqualWithJsonAndKeyValuePair() {
        String payload = """
                {"test1": "value1", "test2": "value2"}
                """;
        String queryParams = "test1=value1&test2=value2";
        JsonElement parsed = JsonUtils.parseOrConvertToJsonElement(queryParams);
        Assertions.assertThat(JsonUtils.equalAsJson(payload, parsed.toString())).isTrue();
    }

    @Test
    void shouldBEqualWhenEscapedJson() {
        String myString =
                """
                        "{\\"target\\":[\\"ENSG00000094755\\", \\"ENSG00000167207\\"], \\"disease\\":[\\"EFO_0003767\\"]}"\
                        """;
        Assertions.assertThat(JsonUtils.equalAsJson(myString, myString)).isTrue();
    }

    @Test
    void shouldSerializeWithCustomDepth() {
        Map<String, Object> jsonAsMap = new HashMap<>();
        jsonAsMap.put("key1", "value");
        jsonAsMap.put("key2", "value2");
        jsonAsMap.put("key3", Map.of("subKey1", "subValue1"));
        String serialized = JsonUtils.serializeWithDepthAwareSerializer(jsonAsMap);

        Assertions.assertThat(serialized).isEqualTo("{\"key1\":\"value\",\"key2\":\"value2\",\"key3\":{\"subKey1\":\"subValue1\"}}");
    }

    @Test
    void shouldReportTheSizeCapAndTheOutcomeOfDepthLimitedSerialization() {
        String huge = "x".repeat(524_288);
        Map<String, Object> nested = Map.of("oversized", huge);
        for (int i = 0; i < 20; i++) {
            nested = Map.of("child", nested);
        }
        List<String> diagnostics = new ArrayList<>();

        String reduced = JsonUtils.serializeSample(nested, diagnostics::add);
        Assertions.assertThat(reduced).startsWith("{\"child\":").doesNotContain(huge);
        Assertions.assertThat(diagnostics).containsExactly("Generated sample exceeded the serialization limit of 524288 characters. "
                + "CATS used a depth-limited sample that may omit fields.");

        diagnostics.clear();
        Assertions.assertThat(JsonUtils.serializeSample(Map.of("oversized", huge), diagnostics::add)).isEqualTo("{}");
        Assertions.assertThat(diagnostics).containsExactly("Generated sample exceeded the serialization limit of 524288 characters. "
                + "Depth-limited serialization also failed. CATS used an empty object.");
    }

    @Test
    void shouldReturnEmptyWithoutFallbackWhenSampleExceedsTheSizeLimit() {
        List<String> diagnostics = new ArrayList<>();

        Assertions.assertThat(JsonUtils.serializeSampleWithinLimit(Map.of("oversized", "x".repeat(524_288)), diagnostics::add)).isEmpty();
        Assertions.assertThat(diagnostics).isEmpty();
        Assertions.assertThat(JsonUtils.serializeSampleWithinLimit(Map.of("name", "example"), diagnostics::add)).contains("{\"name\":\"example\"}");
        Assertions.assertThat(diagnostics).isEmpty();
    }

    @Test
    void shouldFallBackLikeSerializeSampleWhenFailureIsNotCausedBySize() {
        Map<String, Object> sample = new HashMap<>(Map.of("name", "example"));
        sample.put(null, "invalid JSON key");
        List<String> diagnostics = new ArrayList<>();

        Assertions.assertThat(JsonUtils.serializeSampleWithinLimit(sample, diagnostics::add)).contains("{\"name\":\"example\"}");
        Assertions.assertThat(diagnostics).containsExactly("CATS could not serialize the generated sample as JSON. "
                + "CATS used a depth-limited sample that may omit fields.");
    }

    @Test
    void shouldReportSerializationErrorsSeparatelyFromSizeLimits() {
        Map<String, Object> sample = new HashMap<>(Map.of("name", "example"));
        sample.put(null, "invalid JSON key");
        List<String> diagnostics = new ArrayList<>();

        Assertions.assertThat(JsonUtils.serializeSample(sample, diagnostics::add)).isEqualTo("{\"name\":\"example\"}");
        Assertions.assertThat(diagnostics).containsExactly("CATS could not serialize the generated sample as JSON. "
                + "CATS used a depth-limited sample that may omit fields.");
    }

    @Test
    void shouldHandleOversizedPayloadsSpacesInDeleteNodeAndIsValidMap() {
        String huge = "x".repeat(600_000);
        Assertions.assertThat(JsonUtils.serialize(Map.of("k", huge))).isNull();
        Assertions.assertThat(JsonUtils.serializeWithDepthAwareSerializer(Map.of("k", huge))).isEqualTo("{}");

        Assertions.assertThat(JsonUtils.isValidMap("{\"a\":{\"x\":1}}", "a")).isTrue();
        Assertions.assertThat(JsonUtils.isValidMap("{\"a\":{}}", "a")).isFalse();

        Assertions.assertThat(JsonUtils.deleteNode("{\"key with space\":1,\"keep\":2}", "key with space"))
                .isEqualTo("{\"keep\":2}");
        Assertions.assertThat(JsonUtils.deleteNode("{\"bad[key\":1,\"keep\":2}", "bad[key"))
                .isEqualTo("{\"keep\":2}");
    }
}
