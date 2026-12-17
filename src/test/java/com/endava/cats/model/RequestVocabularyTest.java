package com.endava.cats.model;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@QuarkusTest
class RequestVocabularyTest {

    static Stream<Arguments> rootValues() {
        return Stream.of(
                Arguments.of("\"TOKEN_ALPHA\"", "TOKEN_ALPHA"),
                Arguments.of("  \"hello world\"  ", "hello world"),
                Arguments.of("\"a\\\"b\"", "a\"b"),
                Arguments.of("\"\\u0041\\u0042\\u0043\"", "ABC"),
                Arguments.of("\"language=uk-UA\"", "language=uk-UA"),
                Arguments.of("123", "123"));
    }

    @ParameterizedTest
    @MethodSource("rootValues")
    void shouldCollectIdentifyingRootJsonValues(String payload, String expected) {
        RequestVocabulary vocabulary = RequestVocabulary.from(payload, null, null);

        Assertions.assertThat(vocabulary.fieldNames()).isEmpty();
        Assertions.assertThat(vocabulary.values()).containsExactly(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "TOKEN_ALPHA", "\"unfinished", "\"TOKEN_ALPHA\" trailing", "\"one\" \"two\"",
            "{'value':'TOKEN_ALPHA'}", "{\"value\":\"TOKEN_ALPHA\",}", "// comment\n\"TOKEN_ALPHA\"",
            "true", "false", "null", "\"xy\""})
    void shouldIgnoreInvalidJsonAndNonIdentifyingRootValues(String payload) {
        Assertions.assertThat(RequestVocabulary.from(payload, null, null)).isEqualTo(RequestVocabulary.EMPTY);
    }

    @Test
    void shouldCollectNestedFieldNamesAndIdentifyingValuesFromPayloadAndQuery() {
        RequestVocabulary vocabulary = RequestVocabulary.from(
                "{\"name\":\"John Doe\",\"address\":{\"city\":\"Paris\"},\"tags\":[\"premium\"],\"active\":true,\"age\":7}",
                "http://localhost:8080/pets?status=sold%20out&q=ab", "/pets");

        Assertions.assertThat(vocabulary.fieldNames()).containsExactlyInAnyOrder("name", "address", "city", "tags", "active", "age", "status", "q");
        Assertions.assertThat(vocabulary.values()).containsExactlyInAnyOrder("John Doe", "Paris", "premium", "sold out");
    }

    @Test
    void shouldCollectFieldNamesAndValuesFromFormPayloads() {
        RequestVocabulary vocabulary = RequestVocabulary.from("motherTongue=%27+OR+%271%27%3D%271&language=uk-UA&x=", null, null);

        Assertions.assertThat(vocabulary.fieldNames()).containsExactlyInAnyOrder("motherTongue", "language", "x");
        Assertions.assertThat(vocabulary.values()).containsExactlyInAnyOrder("' OR '1'='1", "uk-UA");
    }

    @Test
    void shouldCollectFieldNamesAndValuesFromXmlPayloads() {
        RequestVocabulary vocabulary = RequestVocabulary.from(
                "<order xmlns:ns='urn:test'><ns:customerName>Alice Smith</ns:customerName><item><sku>SKU-999</sku></item></order>",
                null, null);

        Assertions.assertThat(vocabulary.fieldNames()).containsExactlyInAnyOrder("order", "customerName", "item", "sku");
        Assertions.assertThat(vocabulary.values()).containsExactlyInAnyOrder("Alice Smith", "SKU-999");
        Assertions.assertThat(RequestVocabulary.from("<!DOCTYPE x [<!ENTITY a 'b'>]><x>&a;</x>", null, null))
                .isEqualTo(RequestVocabulary.EMPTY);
        Assertions.assertThat(RequestVocabulary.from("<broken><xml", null, null))
                .isEqualTo(RequestVocabulary.EMPTY);
    }

    @ParameterizedTest
    @CsvSource({
            "http://localhost:8080/api/v1/pets/0xa14f5/toys, /pets/{id}/toys, 0xa14f5",
            "/pets/abc%20def, /pets/{id}, abc def",
            "/products/RYXK;.json/features/HY, /products/{product}/features/{feature}, RYXK;.json|RYXK",
            "/products/QNHPIJRM..%20;/, /products/{product}, QNHPIJRM.. ;|QNHPIJRM..",
            "/pets/alpha%3Bbeta, /pets/{id}, alpha;beta",
            "/pets/alpha%3Bbeta;x=1;y=2, /pets/{id}, alpha;beta;x=1;y=2|alpha;beta",
            "/pets/ab;type=cat, /pets/{id}, ab;type=cat",
            "/pets/alpha?list=gamma;delta, /pets/{id}, alpha|gamma;delta",
            "/base/pets/alpha?/visits/other, /pets/{id}/visits/{visit}, alpha",
            "https://host/pets/owner-1/visits/visit-2?x=1, /pets/{owner}/visits/{visit}, owner-1|visit-2"
    })
    void shouldAlignPathParametersWithTheEndOfTheUrl(String url, String contractPath, String expected) {
        RequestVocabulary vocabulary = RequestVocabulary.from(null, url, contractPath);

        Assertions.assertThat(vocabulary.values()).containsExactlyInAnyOrder(expected.split("\\|"));
    }

    @ParameterizedTest
    @CsvSource(value = {
            "not json | /pets | /pets",
            "{\"a\":\"xy\"} | /pets/1 | /pets/{id}",
            "{\"a\":\"false\"} | /a/b | /a/b/{c}"
    }, delimiter = '|')
    void shouldIgnoreNonJsonPayloadsAndNonIdentifyingValues(String payload, String url, String contractPath) {
        Assertions.assertThat(RequestVocabulary.from(payload, url, contractPath).values()).isEmpty();
    }

    @Test
    void shouldExtractMutatedFieldNamesAndLeavesIgnoringWholeBodyTargets() {
        RequestVocabulary vocabulary = RequestVocabulary.from(
                "{\"address\":{\"city\":\"Paris\"}}", "/pets?status=ok", "/pets",
                List.of("body.address#city", "query.status", "body", "method"));

        Assertions.assertThat(vocabulary.mutatedFieldNames())
                .containsExactlyInAnyOrder("address.city", "city", "status");
    }

    @Test
    void shouldKeepMutatedPathAndQueryEntriesOfPayloadsWiderThanTheCap() {
        String fields = IntStream.range(0, 100).mapToObj(index -> "\"field%1$03d\":\"value%1$03d\"".formatted(index)).collect(Collectors.joining(","));
        String payload = "{" + fields + ",\"zeta\":{\"target\":\"fuzzed-value\"}}";
        RequestVocabulary vocabulary = RequestVocabulary.from(payload, "/owners/owner-42/pets?status=pending-review",
                "/owners/{ownerId}/pets", List.of("body.zeta#target"));

        Assertions.assertThat(vocabulary.fieldNames()).hasSize(64).contains("zeta.target", "target", "status");
        Assertions.assertThat(vocabulary.values()).hasSize(64).contains("fuzzed-value", "owner-42", "pending-review");
    }
}
