package com.endava.cats.openapi;

import com.endava.cats.util.CatsModelUtils;
import io.swagger.v3.oas.models.media.Schema;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Generates a number satisfying a conjunction of numeric schemas. */
final class NumericSchemaIntersection {
    private NumericSchemaIntersection() {
    }

    static BigDecimal generate(List<Schema<?>> constraints, boolean useDefaults) {
        if (constraints.stream().anyMatch(schema -> Boolean.FALSE.equals(schema.getBooleanSchemaValue()))) {
            return null;
        }
        boolean integer = constraints.stream().anyMatch(CatsModelUtils::isIntegerSchema);
        for (Schema<?> schema : constraints) {
            if (schema.getConst() != null || schema.getEnum() != null) {
                List<?> allowed = schema.getConst() != null ? List.of(schema.getConst()) : schema.getEnum();
                return allowed.stream().map(NumericSchemaIntersection::decimal)
                        .filter(value -> matches(value, integer, constraints))
                        .map(value -> normalize(value, integer))
                        .findFirst().orElse(null);
            }
        }
        if (useDefaults) {
            for (Schema<?> schema : constraints) {
                BigDecimal value = decimal(schema.getDefault());
                if (matches(value, integer, constraints)) {
                    return normalize(value, integer);
                }
            }
        }

        BigDecimal step = integer ? BigDecimal.ONE : null;
        for (Schema<?> schema : constraints) {
            if (schema.getMultipleOf() != null) {
                if (schema.getMultipleOf().signum() <= 0) {
                    return null;
                }
                step = commonMultiple(step, schema.getMultipleOf());
            }
        }
        if (step == null) {
            int scale = constraints.stream().flatMap(schema -> Stream.of(schema.getMinimum(), schema.getMaximum(),
                            schema.getExclusiveMinimumValue(), schema.getExclusiveMaximumValue()))
                    .filter(Objects::nonNull).mapToInt(BigDecimal::scale).max().orElse(0);
            step = BigDecimal.ONE.scaleByPowerOfTen(-Math.max(2, scale + 1));
        }

        BigDecimal lower = null;
        BigDecimal upper = null;
        for (Schema<?> schema : constraints) {
            lower = tighter(lower, stepIndex(schema.getMinimum(), step, schema.getExclusiveMinimum(), true), true);
            lower = tighter(lower, stepIndex(schema.getExclusiveMinimumValue(), step, true, true), true);
            upper = tighter(upper, stepIndex(schema.getMaximum(), step, schema.getExclusiveMaximum(), false), false);
            upper = tighter(upper, stepIndex(schema.getExclusiveMaximumValue(), step, true, false), false);
        }
        if (lower != null && upper != null && lower.compareTo(upper) > 0) {
            return null;
        }

        BigDecimal index = lower != null ? lower : tighter(BigDecimal.ONE, upper, false);
        return normalize(index.multiply(step), integer);
    }

    private static BigDecimal normalize(BigDecimal value, boolean integer) {
        return value != null && integer ? value.setScale(0, RoundingMode.UNNECESSARY) : value;
    }

    private static BigDecimal commonMultiple(BigDecimal first, BigDecimal second) {
        if (first == null) {
            return second;
        }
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
        BigDecimal step = schema.getMultipleOf();
        return !Boolean.FALSE.equals(schema.getBooleanSchemaValue())
                && (step == null || (step.signum() > 0 && value.remainder(step).signum() == 0))
                && withinBound(value, schema.getMinimum(), schema.getExclusiveMinimum())
                && withinBound(value, schema.getExclusiveMinimumValue(), true)
                && withinBound(value.negate(), negate(schema.getMaximum()), schema.getExclusiveMaximum())
                && withinBound(value.negate(), negate(schema.getExclusiveMaximumValue()), true)
                && (schema.getConst() == null || equalNumber(value, schema.getConst()))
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
