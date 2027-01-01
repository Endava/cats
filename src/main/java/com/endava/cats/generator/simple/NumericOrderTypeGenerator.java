package com.endava.cats.generator.simple;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.NumericBounds;
import io.swagger.v3.oas.models.media.Schema;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Generates schema-relative numeric anchor points and order-type boundary tuples
 * (all-equal, strictly ascending/descending, partial ties, zero/sign-crossing, and fractional interior)
 * while strictly honoring declared OpenAPI 3.0/3.1 numeric constraints.
 */
final class NumericOrderTypeGenerator {
    private static final int MAX_TUPLES = 12;
    private static final BigDecimal TENTH = new BigDecimal("0.1");
    private static final BigDecimal QUARTER = new BigDecimal("0.25");
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal THREE_QUARTERS = new BigDecimal("0.75");
    private static final BigDecimal NINE_TENTHS = new BigDecimal("0.9");
    private static final List<BigDecimal> FRACTIONAL_WEIGHTS = List.of(
            new BigDecimal("0.375"), new BigDecimal("0.33"), new BigDecimal("0.125"), new BigDecimal("0.625"));
    private static final BigDecimal LONG_MIN = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal LONG_MAX = BigDecimal.valueOf(Long.MAX_VALUE);
    private static final BigDecimal INT_MIN = BigDecimal.valueOf(Integer.MIN_VALUE);
    private static final BigDecimal INT_MAX = BigDecimal.valueOf(Integer.MAX_VALUE);

    private record RawScale(BigDecimal lo, BigDecimal q1, BigDecimal mid, BigDecimal q3, BigDecimal hi, BigDecimal frac) {
    }

    private record Anchors(Number lo, Number q1, Number mid, Number q3, Number hi,
                           Number zero, Number neg, Number negAlt, Number pos, Number frac,
                           List<Number> domainValues) {
        Number[] orderedScale() {
            return new Number[]{lo, q1, mid, q3, hi};
        }
    }

    private NumericOrderTypeGenerator() {
    }

    static List<List<Number>> generateTuples(List<Schema<?>> schemas) {
        if (schemas == null || schemas.size() < 2) {
            return List.of();
        }
        List<Anchors> anchors = new ArrayList<>(schemas.size());
        for (Schema<?> schema : schemas) {
            Optional<Anchors> resolved = deriveAnchors(schema);
            if (resolved.isEmpty()) {
                return List.of();
            }
            anchors.add(resolved.get());
        }
        return assembleTuples(anchors, schemas);
    }

    static Number randomDomainNumber(Schema<?> schema) {
        return deriveAnchors(schema)
                .map(Anchors::domainValues)
                .filter(values -> !values.isEmpty())
                .map(values -> values.get(CatsRandom.instance().nextInt(values.size())))
                .orElseGet(() -> SemanticValidValueGenerator.clampToSchema(1.0, schema));
    }

    private static List<List<Number>> assembleTuples(List<Anchors> anchors, List<Schema<?>> schemas) {
        int count = anchors.size();
        LinkedHashSet<List<Number>> tuples = new LinkedHashSet<>();

        addTuple(tuples, schemas, i -> anchors.get(i).lo());
        addTuple(tuples, schemas, i -> anchors.get(i).mid());
        addTuple(tuples, schemas, i -> anchors.get(i).hi());
        addTuple(tuples, schemas, i -> spread(anchors.get(i), i, count, false));
        addTuple(tuples, schemas, i -> spreadInterior(anchors.get(i), i, count));
        addTuple(tuples, schemas, i -> spread(anchors.get(i), i, count, true));
        addTuple(tuples, schemas, i -> partialTiePrefix(anchors.get(i), i, count));
        addTuple(tuples, schemas, i -> partialTieSuffix(anchors.get(i), i));

        addZeroAndSignTuples(tuples, anchors, schemas);
        addFractionalTuple(tuples, anchors, schemas);

        return tuples.stream().limit(MAX_TUPLES).toList();
    }

    private static void addZeroAndSignTuples(LinkedHashSet<List<Number>> tuples, List<Anchors> anchors,
                                             List<Schema<?>> schemas) {
        addZeroPositiveTuple(tuples, anchors, schemas);
        addAlternatingSignTuple(tuples, anchors, schemas, true);
        addAlternatingSignTuple(tuples, anchors, schemas, false);
        addAllNegativeTuple(tuples, anchors, schemas);
    }

    private static void addZeroPositiveTuple(LinkedHashSet<List<Number>> tuples, List<Anchors> anchors,
                                             List<Schema<?>> schemas) {
        if (anchors.getFirst().zero() != null && anchors.stream().skip(1).allMatch(a -> a.pos() != null)) {
            addTuple(tuples, schemas, i -> pickZeroOrPos(anchors.get(i), i));
        }
    }

    private static void addAlternatingSignTuple(LinkedHashSet<List<Number>> tuples, List<Anchors> anchors,
                                                List<Schema<?>> schemas, boolean negFirst) {
        if (supportsAlternatingSigns(anchors, negFirst)) {
            addTuple(tuples, schemas, i -> pickAlternatingSign(anchors.get(i), i, negFirst));
        }
    }

    private static void addAllNegativeTuple(LinkedHashSet<List<Number>> tuples, List<Anchors> anchors,
                                            List<Schema<?>> schemas) {
        if (anchors.stream().allMatch(a -> a.neg() != null)) {
            addTuple(tuples, schemas, i -> pickNegative(anchors.get(i), i));
        }
    }

    private static Number pickZeroOrPos(Anchors anchor, int index) {
        return index == 0 ? anchor.zero() : anchor.pos();
    }

    private static Number pickAlternatingSign(Anchors anchor, int index, boolean negFirst) {
        boolean wantNeg = negFirst ? (index % 2 == 0) : (index % 2 != 0);
        return wantNeg ? anchor.neg() : anchor.pos();
    }

    private static Number pickNegative(Anchors anchor, int index) {
        return index == 0 && anchor.negAlt() != null ? anchor.negAlt() : anchor.neg();
    }

    private static boolean supportsAlternatingSigns(List<Anchors> anchors, boolean negFirst) {
        return IntStream.range(0, anchors.size()).allMatch(i -> {
            boolean wantNeg = negFirst ? (i % 2 == 0) : (i % 2 != 0);
            return wantNeg ? anchors.get(i).neg() != null : anchors.get(i).pos() != null;
        });
    }

    private static void addFractionalTuple(LinkedHashSet<List<Number>> tuples, List<Anchors> anchors,
                                           List<Schema<?>> schemas) {
        if (anchors.stream().anyMatch(a -> a.frac() != null)) {
            addTuple(tuples, schemas, i -> anchors.get(i).frac() != null ? anchors.get(i).frac() : anchors.get(i).mid());
        }
    }

    private static Number spread(Anchors anchor, int index, int count, boolean reverse) {
        Number[] scale = anchor.orderedScale();
        int scaled = count <= 1 ? 0 : (int) Math.round((double) index * (scale.length - 1) / (count - 1));
        return scale[reverse ? scale.length - 1 - scaled : scaled];
    }

    private static Number spreadInterior(Anchors anchor, int index, int count) {
        Number[] interior = {anchor.lo(), anchor.q1(), anchor.mid(), anchor.q3()};
        int scaled = count <= 1 ? 0 : Math.min(interior.length - 1, (int) Math.round((double) index * (interior.length - 1) / (count - 1)));
        return interior[scaled];
    }

    private static Number partialTiePrefix(Anchors anchor, int index, int count) {
        boolean same = Objects.equals(anchor.q1(), anchor.q3());
        Number low = same ? anchor.lo() : anchor.q1();
        Number high = same ? anchor.hi() : anchor.q3();
        return index < count - 1 ? low : high;
    }

    private static Number partialTieSuffix(Anchors anchor, int index) {
        boolean same = Objects.equals(anchor.q1(), anchor.q3());
        Number low = same ? anchor.lo() : anchor.q1();
        Number high = same ? anchor.hi() : anchor.q3();
        return index == 0 ? low : high;
    }

    private static void addTuple(LinkedHashSet<List<Number>> tuples, List<Schema<?>> schemas,
                                 IntFunction<Number> picker) {
        List<Number> tuple = IntStream.range(0, schemas.size()).mapToObj(picker).toList();
        if (tuple.stream().allMatch(Objects::nonNull)
                && IntStream.range(0, tuple.size()).allMatch(i -> SemanticValidValueGenerator.matchesSchema(tuple.get(i), schemas.get(i)))) {
            tuples.add(tuple);
        }
    }

    private static Optional<Anchors> deriveAnchors(Schema<?> schema) {
        if (schema == null) {
            return unboundedAnchors(null, new NumericBounds(null, false, null, false));
        }
        NumericBounds bounds = NumericBounds.of(schema);
        if (bounds.isEmpty()) {
            return Optional.empty();
        }
        if (bounds.min() != null && bounds.max() != null) {
            return bothBoundedAnchors(schema, bounds);
        }
        if (bounds.min() != null) {
            return lowerBoundedAnchors(schema, bounds);
        }
        if (bounds.max() != null) {
            return upperBoundedAnchors(schema, bounds);
        }
        return unboundedAnchors(schema, bounds);
    }

    private static Optional<Anchors> bothBoundedAnchors(Schema<?> schema, NumericBounds bounds) {
        BigDecimal loVal = NumericBounds.smallestOf(schema).orElse(null);
        BigDecimal hiVal = NumericBounds.largestOf(schema).orElse(null);
        if (loVal == null || hiVal == null || loVal.compareTo(hiVal) > 0) {
            return Optional.empty();
        }
        if (loVal.compareTo(hiVal) == 0 && !CatsModelUtils.isIntegerSchema(schema)) {
            BigDecimal rawSpan = bounds.max().subtract(bounds.min());
            if (rawSpan.signum() > 0) {
                loVal = snap(bounds.min().add(rawSpan.multiply(TENTH)), schema, bounds).orElse(loVal);
                hiVal = snap(bounds.min().add(rawSpan.multiply(NINE_TENTHS)), schema, bounds).orElse(hiVal);
            }
        }
        BigDecimal span = hiVal.subtract(loVal);
        BigDecimal q1Val = snap(loVal.add(span.multiply(QUARTER)), schema, bounds).orElse(loVal);
        BigDecimal midVal = snap(loVal.add(span.multiply(HALF)), schema, bounds).orElse(loVal);
        BigDecimal q3Val = snap(loVal.add(span.multiply(THREE_QUARTERS)), schema, bounds).orElse(hiVal);
        BigDecimal fracVal = findFractionalInRange(loVal, span, schema, bounds).orElse(null);
        return buildAnchors(schema, bounds, new RawScale(loVal, q1Val, midVal, q3Val, hiVal, fracVal));
    }

    private static Optional<Anchors> lowerBoundedAnchors(Schema<?> schema, NumericBounds bounds) {
        BigDecimal loVal = NumericBounds.smallestOf(schema).orElse(null);
        if (loVal == null) {
            return Optional.empty();
        }
        BigDecimal unit = stepUnit(schema);
        BigDecimal q1Val = snap(loVal.add(unit), schema, bounds).orElse(loVal);
        BigDecimal midVal = snap(loVal.add(unit.multiply(BigDecimal.valueOf(3))), schema, bounds).orElse(q1Val);
        BigDecimal q3Val = snap(loVal.add(unit.multiply(BigDecimal.valueOf(5))), schema, bounds).orElse(midVal);
        BigDecimal hiVal = snap(loVal.add(unit.multiply(BigDecimal.TEN)), schema, bounds).orElse(q3Val);
        BigDecimal fracVal = CatsModelUtils.isIntegerSchema(schema) ? null
                : snap(loVal.add(unit.multiply(HALF)), schema, bounds).filter(NumericOrderTypeGenerator::hasFraction).orElse(null);
        return buildAnchors(schema, bounds, new RawScale(loVal, q1Val, midVal, q3Val, hiVal, fracVal));
    }

    private static Optional<Anchors> upperBoundedAnchors(Schema<?> schema, NumericBounds bounds) {
        BigDecimal hiVal = NumericBounds.largestOf(schema).orElse(null);
        if (hiVal == null) {
            return Optional.empty();
        }
        BigDecimal unit = stepUnit(schema);
        BigDecimal q3Val = snap(hiVal.subtract(unit), schema, bounds).orElse(hiVal);
        BigDecimal midVal = snap(hiVal.subtract(unit.multiply(BigDecimal.valueOf(3))), schema, bounds).orElse(q3Val);
        BigDecimal q1Val = snap(hiVal.subtract(unit.multiply(BigDecimal.valueOf(5))), schema, bounds).orElse(midVal);
        BigDecimal loVal = snap(hiVal.subtract(unit.multiply(BigDecimal.TEN)), schema, bounds).orElse(q1Val);
        BigDecimal fracVal = CatsModelUtils.isIntegerSchema(schema) ? null
                : snap(hiVal.subtract(unit.multiply(HALF)), schema, bounds).filter(NumericOrderTypeGenerator::hasFraction).orElse(null);
        return buildAnchors(schema, bounds, new RawScale(loVal, q1Val, midVal, q3Val, hiVal, fracVal));
    }

    private static Optional<Anchors> unboundedAnchors(Schema<?> schema, NumericBounds bounds) {
        BigDecimal unit = stepUnit(schema);
        BigDecimal loVal = unit;
        BigDecimal q1Val = unit.multiply(BigDecimal.valueOf(2));
        BigDecimal midVal = unit.multiply(BigDecimal.valueOf(3));
        BigDecimal q3Val = unit.multiply(BigDecimal.valueOf(5));
        BigDecimal hiVal = unit.multiply(BigDecimal.TEN);
        BigDecimal fracVal = schema != null && CatsModelUtils.isIntegerSchema(schema) ? null
                : snap(HALF, schema, bounds).filter(NumericOrderTypeGenerator::hasFraction).orElse(null);
        return buildAnchors(schema, bounds, new RawScale(loVal, q1Val, midVal, q3Val, hiVal, fracVal));
    }

    private static Optional<Anchors> buildAnchors(Schema<?> schema, NumericBounds bounds, RawScale scale) {
        Number zero = validExact(BigDecimal.ZERO, schema, bounds).orElse(null);
        Number lo = toValidNumber(scale.lo(), schema).orElse(zero);
        if (lo == null) {
            return Optional.empty();
        }
        Number hi = toValidNumber(scale.hi(), schema).orElse(lo);
        Number q1 = toValidNumber(scale.q1(), schema).orElse(lo);
        Number mid = toValidNumber(scale.mid(), schema).orElse(q1);
        Number q3 = toValidNumber(scale.q3(), schema).orElse(hi);
        Number neg = pickSignValue(schema, bounds, scale.lo(), true, false).orElse(null);
        Number negAlt = pickSignValue(schema, bounds, scale.lo(), true, true).orElse(neg);
        Number pos = pickSignValue(schema, bounds, scale.hi(), false, false).orElse(null);
        Number frac = scale.frac() == null ? null : toValidNumber(scale.frac(), schema).orElse(null);
        List<Number> domain = Stream.of(lo, q1, mid, q3, hi, zero, neg, negAlt, pos, frac)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return Optional.of(new Anchors(lo, q1, mid, q3, hi, zero, neg, negAlt, pos, frac, domain));
    }

    private static Optional<Number> pickSignValue(Schema<?> schema, NumericBounds bounds, BigDecimal boundary,
                                                  boolean negative, boolean alternate) {
        BigDecimal unit = stepUnit(schema);
        BigDecimal primary = negative ? unit.negate() : unit;
        BigDecimal secondary = negative ? unit.multiply(BigDecimal.valueOf(-3)) : unit.multiply(BigDecimal.valueOf(2));
        List<BigDecimal> probes = alternate ? List.of(secondary, primary, boundary) : List.of(primary, secondary, boundary);
        return probes.stream()
                .filter(v -> negative ? v.signum() < 0 : v.signum() > 0)
                .map(v -> validExact(v, schema, bounds))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private static Optional<Number> validExact(BigDecimal candidate, Schema<?> schema, NumericBounds bounds) {
        if (schema == null) {
            return Optional.of(candidate.doubleValue());
        }
        if (!bounds.contains(candidate) || !CatsModelUtils.isWithinNumericConstraints(schema, candidate)) {
            return Optional.empty();
        }
        return toValidNumber(candidate, schema);
    }

    private static Optional<BigDecimal> findFractionalInRange(BigDecimal loVal, BigDecimal span,
                                                              Schema<?> schema, NumericBounds bounds) {
        if (CatsModelUtils.isIntegerSchema(schema) || span.signum() <= 0) {
            return Optional.empty();
        }
        for (BigDecimal weight : FRACTIONAL_WEIGHTS) {
            Optional<BigDecimal> candidate = snap(loVal.add(span.multiply(weight)), schema, bounds)
                    .filter(NumericOrderTypeGenerator::hasFraction);
            if (candidate.isPresent()) {
                return candidate;
            }
        }
        return Optional.empty();
    }

    private static Optional<BigDecimal> snap(BigDecimal raw, Schema<?> schema, NumericBounds bounds) {
        if (schema == null) {
            return Optional.of(raw);
        }
        BigDecimal clamped = bounds.closestTo(raw);
        if (CatsModelUtils.isIntegerSchema(schema)) {
            clamped = snapInteger(clamped, bounds).orElse(clamped);
        }
        BigDecimal step = schema.getMultipleOf();
        if (step != null && step.signum() > 0) {
            return bounds.multipleNextTo(clamped, step);
        }
        return bounds.contains(clamped) ? Optional.of(clamped) : Optional.empty();
    }

    private static Optional<BigDecimal> snapInteger(BigDecimal value, NumericBounds bounds) {
        BigDecimal floor = value.setScale(0, RoundingMode.FLOOR);
        if (bounds.contains(floor)) {
            return Optional.of(floor);
        }
        BigDecimal ceil = value.setScale(0, RoundingMode.CEILING);
        return bounds.contains(ceil) ? Optional.of(ceil) : Optional.empty();
    }

    private static Optional<Number> toValidNumber(BigDecimal value, Schema<?> schema) {
        if (schema == null) {
            double dbl = value.doubleValue();
            return Double.isFinite(dbl) ? Optional.of(dbl) : Optional.empty();
        }
        Function<BigDecimal, Optional<Number>> converter = CatsModelUtils.isIntegerSchema(schema)
                ? v -> toIntegral(v, schema) : NumericOrderTypeGenerator::toDouble;
        return converter.apply(value).filter(num -> SemanticValidValueGenerator.matchesSchema(num, schema));
    }

    private static Optional<Number> toIntegral(BigDecimal value, Schema<?> schema) {
        BigDecimal rounded = value.setScale(0, RoundingMode.DOWN);
        BigDecimal minLimit = CatsModelUtils.isShortIntegerSchema(schema) ? INT_MIN : LONG_MIN;
        BigDecimal maxLimit = CatsModelUtils.isShortIntegerSchema(schema) ? INT_MAX : LONG_MAX;
        if (rounded.compareTo(minLimit) < 0 || rounded.compareTo(maxLimit) > 0) {
            return Optional.empty();
        }
        return Optional.of(rounded.longValue());
    }

    private static Optional<Number> toDouble(BigDecimal value) {
        double dbl = value.doubleValue();
        return Double.isFinite(dbl) ? Optional.of(dbl) : Optional.empty();
    }

    private static BigDecimal stepUnit(Schema<?> schema) {
        if (schema != null && schema.getMultipleOf() != null && schema.getMultipleOf().signum() > 0) {
            return schema.getMultipleOf();
        }
        return BigDecimal.ONE;
    }

    private static boolean hasFraction(BigDecimal value) {
        return value.stripTrailingZeros().scale() > 0;
    }
}
