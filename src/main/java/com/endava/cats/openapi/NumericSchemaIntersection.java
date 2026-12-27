package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.media.Schema;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** Generates a number satisfying a conjunction of numeric schemas. */
final class NumericSchemaIntersection {
    private NumericSchemaIntersection() {
    }

    static BigDecimal generate(List<Schema<?>> constraints, boolean useDefaults) {
        if (isUnsatisfiable(constraints)) {
            return null;
        }
        boolean integer = constraints.stream().anyMatch(CatsModelUtils::isIntegerSchema);
        List<?> allowedValues = firstAllowedValues(constraints).orElse(null);
        if (allowedValues != null) {
            return firstMatching(allowedValues.stream(), integer, constraints);
        }
        BigDecimal validDefault = useDefaults
                ? firstMatching(constraints.stream().map(Schema::getDefault), integer, constraints) : null;
        return validDefault != null ? validDefault : generateWithinBounds(constraints, integer);
    }

    private static boolean isUnsatisfiable(List<Schema<?>> constraints) {
        return constraints.stream().anyMatch(schema -> Boolean.FALSE.equals(schema.getBooleanSchemaValue()))
                || constraints.stream().map(Schema::getMultipleOf).filter(Objects::nonNull).anyMatch(step -> step.signum() <= 0);
    }

    private static Optional<List<?>> firstAllowedValues(List<Schema<?>> constraints) {
        return constraints.stream()
                .filter(schema -> schema.getConst() != null || schema.getEnum() != null)
                .findFirst()
                .map(NumericSchemaIntersection::allowedValues);
    }

    private static List<?> allowedValues(Schema<?> schema) {
        return schema.getConst() != null ? List.of(schema.getConst()) : schema.getEnum();
    }

    private static BigDecimal firstMatching(Stream<?> candidates, boolean integer, List<Schema<?>> constraints) {
        return candidates.map(NumericSchemaIntersection::decimal)
                .filter(value -> matches(value, integer, constraints))
                .map(value -> normalize(value, integer))
                .findFirst()
                .orElse(null);
    }

    private static BigDecimal generateWithinBounds(List<Schema<?>> constraints, boolean integer) {
        BigDecimal step = resolveStep(constraints, integer);
        BigDecimal lower = tightestIndex(constraints.stream().flatMap(schema -> lowerIndexes(schema, step)), true);
        BigDecimal upper = tightestIndex(constraints.stream().flatMap(schema -> upperIndexes(schema, step)), false);
        if (lower != null && upper != null && lower.compareTo(upper) > 0) {
            return null;
        }
        BigDecimal index = lower != null ? lower : tighter(BigDecimal.ONE, upper, false);
        return normalize(index.multiply(step), integer);
    }

    private static BigDecimal resolveStep(List<Schema<?>> constraints, boolean integer) {
        Stream<BigDecimal> integerStep = integer ? Stream.of(BigDecimal.ONE) : Stream.empty();
        return Stream.concat(integerStep, constraints.stream().map(Schema::getMultipleOf).filter(Objects::nonNull))
                .reduce(NumericSchemaIntersection::commonMultiple)
                .orElseGet(() -> stepFromBoundScale(constraints));
    }

    private static BigDecimal stepFromBoundScale(List<Schema<?>> constraints) {
        int scale = constraints.stream().flatMap(NumericSchemaIntersection::bounds)
                .filter(Objects::nonNull).mapToInt(BigDecimal::scale).max().orElse(0);
        return BigDecimal.ONE.scaleByPowerOfTen(-Math.max(2, scale + 1));
    }

    private static Stream<BigDecimal> bounds(Schema<?> schema) {
        return Stream.of(schema.getMinimum(), schema.getMaximum(),
                schema.getExclusiveMinimumValue(), schema.getExclusiveMaximumValue());
    }

    private static Stream<BigDecimal> lowerIndexes(Schema<?> schema, BigDecimal step) {
        return Stream.of(stepIndex(schema.getMinimum(), step, schema.getExclusiveMinimum(), true),
                stepIndex(schema.getExclusiveMinimumValue(), step, true, true));
    }

    private static Stream<BigDecimal> upperIndexes(Schema<?> schema, BigDecimal step) {
        return Stream.of(stepIndex(schema.getMaximum(), step, schema.getExclusiveMaximum(), false),
                stepIndex(schema.getExclusiveMaximumValue(), step, true, false));
    }

    private static BigDecimal tightestIndex(Stream<BigDecimal> indexes, boolean greater) {
        return indexes.filter(Objects::nonNull)
                .reduce((first, second) -> tighter(first, second, greater))
                .orElse(null);
    }

    private static BigDecimal normalize(BigDecimal value, boolean integer) {
        return value != null && integer ? value.setScale(0, RoundingMode.UNNECESSARY) : value;
    }

    /**
     * Narrows the numeric keywords of a schema so that it accepts only values also accepted by another schema.
     *
     * @param target the schema to narrow
     * @param source the schema whose numeric keywords are added
     */
    static void tighten(Schema<?> target, Schema<?> source) {
        if (isTighter(source.getMinimum(), target.getMinimum(), source.getExclusiveMinimum(), true)) {
            target.minimum(source.getMinimum()).exclusiveMinimum(source.getExclusiveMinimum());
        }
        if (isTighter(source.getMaximum(), target.getMaximum(), source.getExclusiveMaximum(), false)) {
            target.maximum(source.getMaximum()).exclusiveMaximum(source.getExclusiveMaximum());
        }
        target.setExclusiveMinimumValue(tighter(target.getExclusiveMinimumValue(), source.getExclusiveMinimumValue(), true));
        target.setExclusiveMaximumValue(tighter(target.getExclusiveMaximumValue(), source.getExclusiveMaximumValue(), false));
        BigDecimal step = source.getMultipleOf();
        if (step != null && step.signum() > 0) {
            target.setMultipleOf(target.getMultipleOf() == null ? step : commonMultiple(target.getMultipleOf(), step));
        }
    }

    private static boolean isTighter(BigDecimal candidate, BigDecimal current, Boolean candidateExclusive, boolean lower) {
        if (candidate == null || current == null) {
            return candidate != null;
        }
        int order = lower ? candidate.compareTo(current) : current.compareTo(candidate);
        return order > 0 || (order == 0 && Boolean.TRUE.equals(candidateExclusive));
    }

    private static BigDecimal commonMultiple(BigDecimal first, BigDecimal second) {
        int scale = Math.max(first.scale(), second.scale());
        BigInteger a = first.setScale(scale).unscaledValue();
        BigInteger b = second.setScale(scale).unscaledValue();
        return new BigDecimal(a.divide(a.gcd(b)).multiply(b), scale);
    }

    private static BigDecimal stepIndex(BigDecimal bound, BigDecimal step, Boolean exclusive, boolean lower) {
        if (bound == null) {
            return null;
        }
        BigDecimal index = bound.divide(step, 0, lower ? RoundingMode.CEILING : RoundingMode.FLOOR);
        return Boolean.TRUE.equals(exclusive) && index.multiply(step).compareTo(bound) == 0
                ? index.add(lower ? BigDecimal.ONE : BigDecimal.ONE.negate()) : index;
    }

    private static BigDecimal tighter(BigDecimal first, BigDecimal second, boolean greater) {
        if (first == null || second == null) {
            return first == null ? second : first;
        }
        return greater ? first.max(second) : first.min(second);
    }

    private static boolean matches(BigDecimal value, boolean integer, List<Schema<?>> constraints) {
        return value != null && (!integer || value.stripTrailingZeros().scale() <= 0)
                && constraints.stream().allMatch(schema -> matches(value, schema));
    }

    static boolean matches(Object candidate, List<Schema<?>> constraints) {
        return matches(decimal(candidate), constraints.stream().anyMatch(CatsModelUtils::isIntegerSchema), constraints);
    }

    private static boolean matches(BigDecimal value, Schema<?> schema) {
        return !Boolean.FALSE.equals(schema.getBooleanSchemaValue())
                && matchesMultipleOf(value, schema.getMultipleOf())
                && matchesBounds(value, schema)
                && matchesAllowedValues(value, schema);
    }

    private static boolean matchesMultipleOf(BigDecimal value, BigDecimal step) {
        return step == null || (step.signum() > 0 && value.remainder(step).signum() == 0);
    }

    private static boolean matchesBounds(BigDecimal value, Schema<?> schema) {
        return withinBound(value, schema.getMinimum(), schema.getExclusiveMinimum())
                && withinBound(value, schema.getExclusiveMinimumValue(), true)
                && withinBound(value.negate(), negate(schema.getMaximum()), schema.getExclusiveMaximum())
                && withinBound(value.negate(), negate(schema.getExclusiveMaximumValue()), true);
    }

    private static boolean matchesAllowedValues(BigDecimal value, Schema<?> schema) {
        return (schema.getConst() == null || equalNumber(value, schema.getConst()))
                && (schema.getEnum() == null || schema.getEnum().stream().anyMatch(candidate -> equalNumber(value, candidate)));
    }

    private static boolean withinBound(BigDecimal value, BigDecimal bound, Boolean exclusive) {
        return bound == null || value.compareTo(bound) >= (Boolean.TRUE.equals(exclusive) ? 1 : 0);
    }

    private static BigDecimal negate(BigDecimal value) {
        return value == null ? null : value.negate();
    }

    private static boolean equalNumber(BigDecimal value, Object candidate) {
        BigDecimal number = decimal(candidate);
        return number != null && value.compareTo(number) == 0;
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (!(value instanceof Number number)) {
            return null;
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException _) {
            return null;
        }
    }
}
