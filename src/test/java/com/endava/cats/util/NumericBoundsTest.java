package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

@QuarkusTest
class NumericBoundsTest {

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "number,1,-,-,1,false", "number,1,true,-,1,true", "number,-,-,1,1,true", "number,2,-,1,2,false", "number,1,-,2,2,true",
            "number,2,-,2,2,true", "number,2,true,1,2,true", "number,-,-,-,-,false",
            "integer,1,-,-,1,false", "integer,1,true,-,2,false", "integer,-,-,1.5,2,false", "integer,1.5,-,-,2,false", "integer,-1.5,true,-,-1,false"})
    void shouldKeepTheStricterLowerBound(String type, BigDecimal minimum, Boolean exclusive, BigDecimal exclusiveMinimum,
                                          BigDecimal expected, boolean expectedExclusive) {
        NumericBounds bounds = NumericBounds.of(new Schema<>().type(type).minimum(minimum).exclusiveMinimum(exclusive).exclusiveMinimumValue(exclusiveMinimum));

        Assertions.assertThat(bounds).isEqualTo(new NumericBounds(expected, expectedExclusive, null, false));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "number,1,-,2,1,false", "number,2,-,1,1,true", "number,1,true,-,1,true",
            "integer,1,true,-,0,false", "integer,-,-,1.5,1,false", "integer,1.5,-,-,1,false"})
    void shouldKeepTheStricterUpperBound(String type, BigDecimal maximum, Boolean exclusive, BigDecimal exclusiveMaximum,
                                          BigDecimal expected, boolean expectedExclusive) {
        NumericBounds bounds = NumericBounds.of(new Schema<>().type(type).maximum(maximum).exclusiveMaximum(exclusive).exclusiveMaximumValue(exclusiveMaximum));

        Assertions.assertThat(bounds).isEqualTo(new NumericBounds(null, false, expected, expectedExclusive));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "0,false,10,false,5,5", "0,false,10,false,-5,0", "0,false,10,false,50,10", "0,true,10,true,0,1", "0,true,10,true,10,9",
            "0,true,1,true,0,0.5", "0,true,1,true,7,0.5", "0,true,-,false,-3,1", "-,false,0,true,3,-1", "-,false,-,false,3,3"})
    void shouldFindTheClosestAcceptedValue(BigDecimal min, boolean minExclusive, BigDecimal max, boolean maxExclusive, BigDecimal preferred, BigDecimal expected) {
        Assertions.assertThat(new NumericBounds(min, minExclusive, max, maxExclusive).closestTo(preferred)).isEqualByComparingTo(expected);
    }

    @Test
    void shouldDetectContradictoryBounds() {
        Assertions.assertThat(new NumericBounds(BigDecimal.TEN, false, BigDecimal.ONE, false).isEmpty()).isTrue();
        Assertions.assertThat(new NumericBounds(BigDecimal.ONE, true, BigDecimal.ONE, false).isEmpty()).isTrue();
        Assertions.assertThat(new NumericBounds(BigDecimal.ONE, false, BigDecimal.ONE, false).isEmpty()).isFalse();
        Assertions.assertThat(new NumericBounds(null, false, BigDecimal.ONE, true).isEmpty()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "integer,1,10,true,2,9", "number,1,10,true,2,9", "number,0,1,true,0.5,0.5", "integer,1.5,3.5,false,2,3", "number,1.5,3.5,false,1.5,3.5",
            "integer,5,1,false,-,-", "integer,-,-,false,-,-"})
    void shouldFindTheSmallestAndLargestAcceptedNumbers(String type, BigDecimal min, BigDecimal max, boolean exclusive, BigDecimal smallest, BigDecimal largest) {
        NumericBounds bounds = NumericBounds.of(new Schema<>().type(type).minimum(min).maximum(max).exclusiveMinimum(exclusive).exclusiveMaximum(exclusive));

        Assertions.assertThat(bounds.smallest().map(BigDecimal::stripTrailingZeros).orElse(null)).isEqualTo(smallest);
        Assertions.assertThat(bounds.largest().map(BigDecimal::stripTrailingZeros).orElse(null)).isEqualTo(largest);
    }
}
