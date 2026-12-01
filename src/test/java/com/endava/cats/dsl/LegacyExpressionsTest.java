package com.endava.cats.dsl;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

@QuarkusTest
class LegacyExpressionsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "T(java.util.UUID).randomUUID().toString() | true",
            "'  T( java.time.LocalDate ).now()' | true",
            "T(org.apache.commons.lang3.RandomStringUtils).random(5,true,false) | true",
            "T(com.example.Inner$1).create() | true",
            "#(uuid) | false",
            "T(est) value | false",
            "T(java.util.UUID) | false",
            "T(java..UUID).randomUUID() | false",
            "T(1bad.UUID).randomUUID() | false",
            "T(java.U!ID).randomUUID() | false",
            "T(incomplete | false",
            "Bearer T(java.util.UUID).randomUUID() | false",
            "${token} | false"
    })
    void shouldDetectOnlyReflectiveTypeExpressions(String value, boolean expected) {
        Assertions.assertThat(LegacyExpressions.isTypeExpression(value)).isEqualTo(expected);
    }

    @Test
    void shouldIgnoreNonStringValues() {
        Assertions.assertThat(LegacyExpressions.isTypeExpression(null)).isFalse();
        Assertions.assertThat(LegacyExpressions.isTypeExpression(42)).isFalse();
        Assertions.assertThat(LegacyExpressions.findTypeExpressions(null)).isEmpty();
    }

    @Test
    void shouldCollectDistinctExpressionsFromNestedMapsAndCollections() {
        Map<String, Object> refData = Map.of(
                "all", Map.of("id", "T(java.util.UUID).randomUUID()", "name", "plain"),
                "/pets", Map.of("tags", List.of("T(java.time.LocalDate).now()", "T(java.util.UUID).randomUUID()"), "age", 3));

        Assertions.assertThat(LegacyExpressions.findTypeExpressions(Arrays.asList(refData, null, "literal")))
                .containsExactlyInAnyOrder("T(java.util.UUID).randomUUID()", "T(java.time.LocalDate).now()");
    }
}
