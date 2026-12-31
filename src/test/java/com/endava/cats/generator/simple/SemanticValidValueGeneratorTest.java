package com.endava.cats.generator.simple;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

@QuarkusTest
class SemanticValidValueGeneratorTest {

    @Test
    void shouldReturnIntegralLongValuesForIntegerSchemasIncludingOas31TypeSets() {
        Schema<?> oas30Int = new Schema<>();
        oas30Int.setType("integer");
        oas30Int.setMinimum(BigDecimal.ONE);
        oas30Int.setMaximum(BigDecimal.TEN);

        Schema<?> oas31NullableInt = new Schema<>();
        oas31NullableInt.setTypes(Set.of("integer", "null"));
        oas31NullableInt.setExclusiveMinimumValue(BigDecimal.ONE);
        oas31NullableInt.setMaximum(BigDecimal.valueOf(20));

        Number first = SemanticValidValueGenerator.clampToSchema(5.0, oas30Int);
        Number second = SemanticValidValueGenerator.clampToSchema(3.0, oas31NullableInt);

        Assertions.assertThat(first).isInstanceOf(Long.class).isEqualTo(5L);
        Assertions.assertThat(second).isInstanceOf(Long.class).isEqualTo(3L);

        List<List<Number>> tuples = SemanticValidValueGenerator.coVaryingNumericTuples(List.of(oas30Int, oas31NullableInt));
        Assertions.assertThat(tuples).isNotEmpty();
        for (List<Number> tuple : tuples) {
            Assertions.assertThat(tuple.get(0)).isInstanceOf(Long.class);
            Assertions.assertThat(tuple.get(1)).isInstanceOf(Long.class);
            Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(tuple.get(0), oas30Int)).isTrue();
            Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(tuple.get(1), oas31NullableInt)).isTrue();
        }
    }

    @Test
    void shouldSnapNumericValuesToDeclaredMultipleOfWithinSchemaBounds() {
        Schema<?> evenNumber = new Schema<>();
        evenNumber.setType("number");
        evenNumber.setMinimum(BigDecimal.ZERO);
        evenNumber.setMaximum(BigDecimal.valueOf(100));
        evenNumber.setMultipleOf(new BigDecimal("2.0"));

        Schema<?> quarterNumber = new Schema<>();
        quarterNumber.setType("number");
        quarterNumber.setMinimum(BigDecimal.ZERO);
        quarterNumber.setMaximum(BigDecimal.TEN);
        quarterNumber.setMultipleOf(new BigDecimal("0.25"));

        Schema<?> multipleInt = new Schema<>();
        multipleInt.setType("integer");
        multipleInt.setMinimum(BigDecimal.valueOf(5));
        multipleInt.setMaximum(BigDecimal.valueOf(25));
        multipleInt.setMultipleOf(BigDecimal.valueOf(5));

        List<List<Number>> tuples = SemanticValidValueGenerator.coVaryingNumericTuples(
                List.of(evenNumber, quarterNumber, multipleInt));
        Assertions.assertThat(tuples).isNotEmpty();
        for (List<Number> tuple : tuples) {
            Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(tuple.get(0), evenNumber)).isTrue();
            Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(tuple.get(1), quarterNumber)).isTrue();
            Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(tuple.get(2), multipleInt)).isTrue();
            Assertions.assertThat(tuple.get(2)).isInstanceOf(Long.class);
        }

        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(1.0, evenNumber)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(2.0, evenNumber)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(7L, multipleInt)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(10L, multipleInt)).isTrue();
    }

    @Test
    void shouldHonorConstExclusionTightExclusiveIntervalsAndInt32Bounds() {
        Schema<?> constInt = new Schema<>();
        constInt.setType("integer");
        constInt.setConst(42);
        Assertions.assertThat(SemanticValidValueGenerator.isNumericSchema(constInt)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(42L, constInt)).isFalse();

        Schema<?> tightInterval = new Schema<>();
        tightInterval.setType("number");
        tightInterval.setExclusiveMinimumValue(BigDecimal.ZERO);
        tightInterval.setMaximum(new BigDecimal("0.05"));
        tightInterval.setMultipleOf(new BigDecimal("0.01"));

        Number clamped = SemanticValidValueGenerator.clampToSchema(1.0, tightInterval);
        Assertions.assertThat(clamped.doubleValue()).isGreaterThan(0.0).isLessThanOrEqualTo(0.05);
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(clamped, tightInterval)).isTrue();

        Schema<?> tinyOpenInterval = new Schema<>();
        tinyOpenInterval.setType("number");
        tinyOpenInterval.setExclusiveMinimumValue(BigDecimal.ZERO);
        tinyOpenInterval.setMaximum(new BigDecimal("0.005"));
        Number tinyClamped = SemanticValidValueGenerator.clampToSchema(1.0, tinyOpenInterval);
        Assertions.assertThat(tinyClamped.doubleValue()).isGreaterThan(0.0).isLessThanOrEqualTo(0.005);
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(tinyClamped, tinyOpenInterval)).isTrue();

        Schema<?> int32 = new Schema<>();
        int32.setType("integer");
        int32.setFormat("int32");
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(Long.valueOf(Integer.MAX_VALUE) + 1L, int32)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(42L, int32)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "integer, 1000000000000000001, 1000000000000000003,",
            "integer, -9007199254740995, -9007199254740993,",
            "integer, 0.5, 1.5,",
            "number, 0.0001, 0.0002,",
            "number, 1.115, 1.116,",
            "number, 0.1, 0.35, 0.05"
    })
    void shouldFindExactValuesInsideNarrowOrLargeLimits(String type, BigDecimal minimum, BigDecimal maximum, BigDecimal multipleOf) {
        Schema<?> schema = new Schema<>().type(type).minimum(minimum).maximum(maximum).multipleOf(multipleOf);

        List<List<Number>> tuples = SemanticValidValueGenerator.coVaryingNumericTuples(List.of(schema, schema));

        Assertions.assertThat(tuples).isNotEmpty().allSatisfy(tuple -> Assertions.assertThat(tuple).allSatisfy(value -> {
            BigDecimal exact = new BigDecimal(value.toString());
            Assertions.assertThat(exact).isBetween(minimum, maximum);
            Assertions.assertThat(multipleOf == null || exact.remainder(multipleOf).signum() == 0).isTrue();
        }));
    }

    @Test
    void shouldNotAcceptValuesWhichAreOnlyValidAfterRounding() {
        Schema<?> schema = new Schema<>().type("integer").minimum(new BigDecimal("9007199254740993"));

        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(9007199254740992L, schema)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(9007199254740993L, schema)).isTrue();
    }

    @Test
    void shouldNotReturnTuplesWhenNoValueIsValid() {
        Schema<?> schema = new Schema<>().type("integer").minimum(BigDecimal.valueOf(6)).maximum(BigDecimal.valueOf(9)).multipleOf(BigDecimal.TEN);

        Assertions.assertThat(SemanticValidValueGenerator.coVaryingNumericTuples(List.of(schema, schema))).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.coVaryingNumericTuples(null)).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.coVaryingNumericTuples(List.of(schema))).isEmpty();
    }

    @Test
    void shouldCoverProseMatchingLengthBoundsStratifiedSelectionAndSchemaChecks() {
        Schema<?> str = new Schema<>().type("string");
        Assertions.assertThat(SemanticValidValueGenerator.isProseField(null, str)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("   ", str)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("order#summary", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("user.displayTitle", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("customSentence", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("searchQuery", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("bodyContent", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("userComment", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("itemDescription", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("errorMessage", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("plainText", str)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isProseField("id", str)).isFalse();

        Schema<String> enumStr = new Schema<>();
        enumStr.setType("string");
        enumStr.setEnum(List.of("A"));
        Schema<?> patternStr = new Schema<>().type("string").pattern("^[a-z]+$");
        Schema<?> constStr = new Schema<>().type("string");
        constStr.setConst("fixed");
        Schema<?> badRegexStr = new Schema<>().type("string").pattern("[unclosed");
        Schema<?> markdownStr = new Schema<>().type("string").format("markdown");
        Schema<?> dateStr = new Schema<>().type("string").format("date");
        Schema<?> boolSchema = new Schema<>().type("boolean");

        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(null)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(boolSchema)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(enumStr)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(patternStr)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(constStr)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(markdownStr)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.isUnconstrainedFreeTextSchema(dateStr)).isFalse();

        Assertions.assertThat(SemanticValidValueGenerator.proseSamplesFor(null)).isNotEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.proseSamplesFor(new Schema<>().type("string").maxLength(2))).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.proseSamplesFor(new Schema<>().type("string").minLength(10).maxLength(5))).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.proseSamplesFor(new Schema<>().type("string").maxLength(5)))
                .isNotEmpty()
                .allSatisfy(s -> Assertions.assertThat(s.length()).isLessThanOrEqualTo(5));
        Assertions.assertThat(SemanticValidValueGenerator.proseSamplesFor(new Schema<>().type("string").minLength(44).maxLength(44)))
                .isNotEmpty()
                .allSatisfy(s -> Assertions.assertThat(s).hasSize(44));

        Assertions.assertThat(SemanticValidValueGenerator.randomDomainNumber(null)).isNotNull();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(null, null)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("x", null)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("x", boolSchema)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(123, new Schema<>().type("string"))).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("a", new Schema<>().type("string").minLength(3))).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("abcd", new Schema<>().type("string").maxLength(2))).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("2025-01-01", dateStr)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("abc", patternStr)).isTrue();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("abc", badRegexStr)).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema(Double.NaN, new Schema<>().type("number"))).isFalse();
        Assertions.assertThat(SemanticValidValueGenerator.matchesSchema("not-num", new Schema<>().type("number"))).isFalse();

        Assertions.assertThat(SemanticValidValueGenerator.selectStratified(null, 2)).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.selectStratified(List.of(), 2)).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.selectStratified(List.of("a", "b"), 0)).isEmpty();
        Assertions.assertThat(SemanticValidValueGenerator.selectStratified(List.of("a", "b"), 5)).containsExactly("a", "b");
        Assertions.assertThat(SemanticValidValueGenerator.selectStratified(List.of("a", "b", "c", "d", "e"), 3))
                .containsExactly("a", "c", "e");
    }
}
