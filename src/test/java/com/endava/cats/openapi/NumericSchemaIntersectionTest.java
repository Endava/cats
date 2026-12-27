package com.endava.cats.openapi;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;

@QuarkusTest
class NumericSchemaIntersectionTest {

    @Test
    void shouldNormalizeIntegerScaleForEnumConstAndDefault() {
        Schema<?> integer = new IntegerSchema();
        Schema<Object> withDecimalEnum = new Schema<>();
        withDecimalEnum.setEnum(List.of(2.5, 5.0));
        Schema<?> withSciConst = new Schema<>();
        withSciConst.setConst(new BigDecimal("1E+2"));
        Schema<?> withDecimalDefault = new Schema<>();
        withDecimalDefault.setDefault(7.0);

        BigDecimal enumValue = NumericSchemaIntersection.generate(List.of(integer, withDecimalEnum), false);
        BigDecimal constValue = NumericSchemaIntersection.generate(List.of(integer, withSciConst), false);
        BigDecimal defaultValue = NumericSchemaIntersection.generate(List.of(integer, withDecimalDefault), true);

        Assertions.assertThat(enumValue).isEqualByComparingTo("5");
        Assertions.assertThat(enumValue.scale()).isZero();
        Assertions.assertThat(constValue).isEqualByComparingTo("100");
        Assertions.assertThat(constValue.scale()).isZero();
        Assertions.assertThat(defaultValue).isEqualByComparingTo("7");
        Assertions.assertThat(defaultValue.scale()).isZero();
    }

    @Test
    void shouldRespectUseDefaultsFlagAndValidateDefaultAgainstAllConstraints() {
        Schema<?> base = new IntegerSchema().minimum(BigDecimal.TEN);
        Schema<?> withLowDefault = new Schema<>();
        withLowDefault.setDefault(3);
        Schema<?> withValidDefault = new Schema<>();
        withValidDefault.setDefault(15);

        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(base, withValidDefault), false))
                .isEqualByComparingTo("10");
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(base, withValidDefault), true))
                .isEqualByComparingTo("15");
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(base, withLowDefault), true))
                .isEqualByComparingTo("10");
    }

    @Test
    void shouldHandleNegativeBoundsAndExclusiveFlagsWithMultipleOf() {
        Schema<?> step = new IntegerSchema().multipleOf(BigDecimal.valueOf(3));
        Schema<?> exclusiveLower = new Schema<>().minimum(BigDecimal.valueOf(-6)).exclusiveMinimum(true);
        Schema<?> exclusiveUpper = new Schema<>().maximum(BigDecimal.valueOf(-3)).exclusiveMaximum(false);

        BigDecimal value = NumericSchemaIntersection.generate(List.of(step, exclusiveLower, exclusiveUpper), false);
        Assertions.assertThat(value).isEqualByComparingTo("-3");

        Schema<?> negativeUpperOnly = new IntegerSchema().maximum(BigDecimal.valueOf(-5));
        BigDecimal negativeValue = NumericSchemaIntersection.generate(List.of(negativeUpperOnly), false);
        Assertions.assertThat(negativeValue).isEqualByComparingTo("-5");
        Assertions.assertThat(NumericSchemaIntersection.matches(negativeValue, List.of(negativeUpperOnly))).isTrue();
    }

    @Test
    void shouldHandleMixedIntegerAndFractionalNumberConstraints() {
        Schema<?> integer = new IntegerSchema();
        Schema<?> fractional = new NumberSchema()
                .exclusiveMinimumValue(new BigDecimal("1.5"))
                .exclusiveMaximumValue(new BigDecimal("2.5"))
                .multipleOf(new BigDecimal("0.5"));

        BigDecimal value = NumericSchemaIntersection.generate(List.of(integer, fractional), false);
        Assertions.assertThat(value).isEqualByComparingTo("2");
        Assertions.assertThat(value.scale()).isZero();
        Assertions.assertThat(NumericSchemaIntersection.matches(value, List.of(integer, fractional))).isTrue();
        Assertions.assertThat(NumericSchemaIntersection.matches(new BigDecimal("2.0"), List.of(integer, fractional))).isTrue();
        Assertions.assertThat(NumericSchemaIntersection.matches(new BigDecimal("1.5"), List.of(integer, fractional))).isFalse();
    }

    @Test
    void shouldReturnNullWhenConstraintsAreUnsatisfiable() {
        Schema<?> inverted = new IntegerSchema().minimum(BigDecimal.TEN);
        Schema<?> maxFive = new Schema<>().maximum(BigDecimal.valueOf(5));
        Schema<?> emptyOpen = new IntegerSchema()
                .exclusiveMinimumValue(BigDecimal.ONE)
                .exclusiveMaximumValue(BigDecimal.TWO);
        Schema<?> zeroStep = new NumberSchema().multipleOf(BigDecimal.ZERO);
        Schema<?> negativeStep = new NumberSchema().multipleOf(BigDecimal.valueOf(-2));
        Schema<?> falseSchema = new Schema<>();
        falseSchema.setBooleanSchemaValue(Boolean.FALSE);

        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(inverted, maxFive), false)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(emptyOpen), false)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(zeroStep), false)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(negativeStep), false)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(new IntegerSchema(), falseSchema), false)).isNull();
    }

    @Test
    void shouldDeriveStepFromBoundScaleWhenNoMultipleOfIsDeclared() {
        Schema<?> unconstrained = new NumberSchema();
        Schema<?> decimalBounds = new NumberSchema()
                .exclusiveMinimumValue(new BigDecimal("1.25"))
                .maximum(new BigDecimal("1.3"));
        Schema<?> upperOnly = new NumberSchema().maximum(new BigDecimal("0.004"));

        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(unconstrained), false)).isEqualByComparingTo("0.01");
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(decimalBounds), false)).isEqualByComparingTo("1.251");
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(upperOnly), false)).isEqualByComparingTo("0.0001");
    }

    @Test
    void shouldCombineEveryMultipleOfIntoACommonStep() {
        Schema<?> sixths = new NumberSchema().multipleOf(new BigDecimal("0.6")).minimum(new BigDecimal("0.5"));
        Schema<?> quarters = new Schema<>().multipleOf(new BigDecimal("0.4"));
        Schema<?> integerThirds = new IntegerSchema().multipleOf(new BigDecimal("1.5")).minimum(BigDecimal.ONE);

        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(sixths, quarters), false)).isEqualByComparingTo("1.2");
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(integerThirds), false)).isEqualByComparingTo("3");
    }

    @Test
    void shouldReturnNullWhenAllowedValuesOrDefaultsCannotSatisfyTheOtherConstraints() {
        Schema<Object> enumOutOfRange = new Schema<>();
        enumOutOfRange.setEnum(List.of(1, 2, 3));
        Schema<?> minimumTen = new NumberSchema().minimum(BigDecimal.TEN);
        Schema<Object> enumWithInvalidStep = new Schema<>();
        enumWithInvalidStep.setEnum(List.of(4));
        enumWithInvalidStep.setMultipleOf(BigDecimal.ZERO);
        Schema<?> defaultWithInvalidStep = new NumberSchema().multipleOf(BigDecimal.valueOf(-1));
        defaultWithInvalidStep.setDefault(4);
        Schema<Object> firstEnum = new Schema<>();
        firstEnum.setEnum(List.of(20, 30));
        Schema<Object> secondEnum = new Schema<>();
        secondEnum.setEnum(List.of(30, 40));

        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(minimumTen, enumOutOfRange), false)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(enumWithInvalidStep), false)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(defaultWithInvalidStep), true)).isNull();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(minimumTen, firstEnum, secondEnum), false)).isEqualByComparingTo("30");
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void shouldIgnoreNonFiniteFloatingPointValuesWithoutThrowing(double nonFinite) {
        Schema<?> schema = new NumberSchema();
        schema.setDefault(nonFinite);

        Assertions.assertThat(NumericSchemaIntersection.matches(nonFinite, List.of(schema))).isFalse();
        Assertions.assertThat(NumericSchemaIntersection.generate(List.of(schema), true)).isNotNull();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "1,false,5,true,5,true",
            "5,true,1,false,5,true",
            "5,false,5,true,5,true",
            "5,true,5,false,5,true",
            "-,-,5,true,5,true",
            "5,true,-,-,5,true"})
    void shouldKeepTightestMinimumWithItsExclusiveFlag(BigDecimal first, Boolean firstExclusive, BigDecimal second, Boolean secondExclusive,
                                                       BigDecimal expected, boolean expectedExclusive) {
        Schema<?> target = new Schema<>().minimum(first).exclusiveMinimum(firstExclusive);

        NumericSchemaIntersection.tighten(target, new Schema<>().minimum(second).exclusiveMinimum(secondExclusive));

        Assertions.assertThat(target.getMinimum()).isEqualByComparingTo(expected);
        Assertions.assertThat(target.getExclusiveMinimum()).isEqualTo(expectedExclusive);
    }

    @Test
    void shouldDropExclusiveFlagWhenTighterInclusiveBoundsWin() {
        Schema<?> target = new Schema<>().minimum(BigDecimal.ONE).exclusiveMinimum(true).maximum(BigDecimal.TEN).exclusiveMaximum(true);

        NumericSchemaIntersection.tighten(target, new Schema<>().minimum(BigDecimal.TWO).maximum(BigDecimal.valueOf(9)));

        Assertions.assertThat(target.getMinimum()).isEqualByComparingTo("2");
        Assertions.assertThat(target.getExclusiveMinimum()).isNotEqualTo(true);
        Assertions.assertThat(target.getMaximum()).isEqualByComparingTo("9");
        Assertions.assertThat(target.getExclusiveMaximum()).isNotEqualTo(true);
    }

    @Test
    void shouldCombineExclusiveValuesAndMultiples() {
        Schema<?> target = new Schema<>().multipleOf(BigDecimal.valueOf(4));
        target.setExclusiveMinimumValue(BigDecimal.ONE);
        target.setExclusiveMaximumValue(BigDecimal.valueOf(50));
        Schema<?> source = new Schema<>().multipleOf(BigDecimal.valueOf(6));
        source.setExclusiveMinimumValue(BigDecimal.TWO);
        source.setExclusiveMaximumValue(BigDecimal.valueOf(60));

        NumericSchemaIntersection.tighten(target, source);
        NumericSchemaIntersection.tighten(target, new Schema<>().multipleOf(BigDecimal.ZERO));

        Assertions.assertThat(target.getMultipleOf()).isEqualByComparingTo("12");
        Assertions.assertThat(target.getExclusiveMinimumValue()).isEqualByComparingTo("2");
        Assertions.assertThat(target.getExclusiveMaximumValue()).isEqualByComparingTo("50");
    }
}
