package com.endava.cats.generator.format.impl;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.OffsetDateTime;

@QuarkusTest
class DateTimeGeneratorTest {
    @Test
    void givenADateTimeFormatGeneratorStrategy_whenGettingTheAlmostValidValue_thenTheValueIsReturnedAsExpected() {
        DateTimeGenerator strategy = new DateTimeGenerator();
        Assertions.assertThat(strategy.getAlmostValidValue()).isEqualTo("2021-07-21-T10:22:1Z");
    }


    @Test
    void givenADateTimeFormatGeneratorStrategy_whenGettingTheTotallyWrongValue_thenTheValueIsReturnedAsExpected() {
        DateTimeGenerator strategy = new DateTimeGenerator();
        Assertions.assertThat(strategy.getTotallyWrongValue()).isEqualTo("1111-07-21T88:32:28Z");
    }

    @ParameterizedTest
    @CsvSource({"0, 20", "0, 23", "0, 24", "0, 25", "20, 20", "24, 24", "25, 25", "18, 23"})
    void shouldGenerateAValidDateTimeWithinTheLengthLimits(int minLength, int maxLength) {
        String generated = String.valueOf(new DateTimeGenerator().generate(new Schema<>().minLength(minLength).maxLength(maxLength)));

        Assertions.assertThat(generated).hasSizeBetween(minLength, maxLength);
        Assertions.assertThat(OffsetDateTime.parse(generated)).isNotNull();
    }

    @ParameterizedTest
    @CsvSource(value = {"null", "19", "0", "64"}, nullValues = "null")
    void shouldGenerateAValidDateTimeWhenMaxLengthIsMissingLargeOrImpossible(Integer maxLength) {
        String generated = String.valueOf(new DateTimeGenerator().generate(new Schema<>().maxLength(maxLength)));

        Assertions.assertThat(OffsetDateTime.parse(generated)).isNotNull();
    }

    @Test
    void shouldGenerateWithoutSchema() {
        Assertions.assertThat(OffsetDateTime.parse(String.valueOf(new DateTimeGenerator().generate(null)))).isNotNull();
    }
}
