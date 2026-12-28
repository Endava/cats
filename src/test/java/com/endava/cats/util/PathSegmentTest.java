package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class PathSegmentTest {

    @ParameterizedTest
    @CsvSource(nullValues = "-", delimiter = '|', value = {
            "{id}|7|{id=7}", "{id}:cancel|7:cancel|{id=7}", "{id}:cancel|7:CANCEL|{id=7}", "{id}:cancel|7|-", "{from}-{to}|1-2|{from=1, to=2}",
            "{id}.json|a.b.json|{id=a.b}", "{id}.json|axjson|-", "orders|Orders|{}", "orders|order|-", "{id}:cancel|${orderId}:cancel|{id=${orderId}}", "''|''|{}"})
    void shouldReadTheValuesOfParameters(String template, String segment, String expected) {
        Assertions.assertThat(new PathSegment(template).match(segment).map(Object::toString).orElse(null)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"{id}:cancel,7:cancel,id,9:cancel", "{id}:cancel,8:cancel,id,8:cancel", "{a}-{b},7-7,b,7-9", "{id},7,other,7", "orders,7,id,7"})
    void shouldReplaceOnlyTheAcceptedValueOfTheParameter(String template, String segment, String parameter, String expected) {
        Assertions.assertThat(new PathSegment(template).replace(segment, parameter, "7"::equals, "9")).isEqualTo(expected);
    }

    @Test
    void shouldPreferTemplatesWithMoreText() {
        Assertions.assertThat(new PathSegment("{id}:cancel").literalLength()).isEqualTo(7).isGreaterThan(new PathSegment("{id}").literalLength());
    }
}
