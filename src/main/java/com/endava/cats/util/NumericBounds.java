package com.endava.cats.util;

import io.swagger.v3.oas.models.media.Schema;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The range of numbers accepted by a schema, combining {@code minimum} and {@code maximum} with both forms of
 * {@code exclusiveMinimum} and {@code exclusiveMaximum}: a boolean in OpenAPI 3.0 and a number in OpenAPI 3.1.
 *
 * @param min          the lower bound, or null when there is none
 * @param minExclusive whether the lower bound itself is not accepted
 * @param max          the upper bound, or null when there is none
 * @param maxExclusive whether the upper bound itself is not accepted
 */
public record NumericBounds(BigDecimal min, boolean minExclusive, BigDecimal max, boolean maxExclusive) {

    /**
     * Reads the effective bounds of a schema. The bounds of integers are the smallest and largest accepted integers.
     *
     * @param schema the schema declaring the bounds
     * @return the bounds, keeping the stricter ones when a schema declares more
     */
    public static NumericBounds of(Schema<?> schema) {
        boolean exclusiveMinWins = schema.getExclusiveMinimumValue() != null
                && (schema.getMinimum() == null || schema.getExclusiveMinimumValue().compareTo(schema.getMinimum()) >= 0);
        boolean exclusiveMaxWins = schema.getExclusiveMaximumValue() != null
                && (schema.getMaximum() == null || schema.getExclusiveMaximumValue().compareTo(schema.getMaximum()) <= 0);
        NumericBounds bounds = new NumericBounds(
                exclusiveMinWins ? schema.getExclusiveMinimumValue() : schema.getMinimum(),
                exclusiveMinWins || Boolean.TRUE.equals(schema.getExclusiveMinimum()),
                exclusiveMaxWins ? schema.getExclusiveMaximumValue() : schema.getMaximum(),
                exclusiveMaxWins || Boolean.TRUE.equals(schema.getExclusiveMaximum()));
        return CatsModelUtils.isIntegerSchema(schema) ? bounds.asIntegers() : bounds;
    }

    /**
     * Narrows the bounds to the smallest and largest integers they accept.
     *
     * @return the bounds, which are never exclusive
     */
    public NumericBounds asIntegers() {
        return new NumericBounds(min == null ? null : smallestInteger(), false, max == null ? null : largestInteger(), false);
    }

    private BigDecimal smallestInteger() {
        return minExclusive ? min.setScale(0, RoundingMode.FLOOR).add(BigDecimal.ONE) : min.setScale(0, RoundingMode.CEILING);
    }

    private BigDecimal largestInteger() {
        return maxExclusive ? max.setScale(0, RoundingMode.CEILING).subtract(BigDecimal.ONE) : max.setScale(0, RoundingMode.FLOOR);
    }

    /**
     * Returns the smallest accepted number, or one close to it for exclusive bounds.
     *
     * @return the number, or empty when there is no lower bound or no number is accepted
     */
    public Optional<BigDecimal> smallest() {
        return isEmpty() ? Optional.empty() : Optional.ofNullable(min).map(this::closestTo);
    }

    /**
     * Returns the largest accepted number, or one close to it for exclusive bounds.
     *
     * @return the number, or empty when there is no upper bound or no number is accepted
     */
    public Optional<BigDecimal> largest() {
        return isEmpty() ? Optional.empty() : Optional.ofNullable(max).map(this::closestTo);
    }

    /**
     * Returns the largest number accepted by a schema, respecting {@code multipleOf}.
     *
     * @param schema the schema declaring the constraints
     * @return the number, or empty when there is no upper bound or no number is accepted
     */
    public static Optional<BigDecimal> largestOf(Schema<?> schema) {
        NumericBounds bounds = of(schema);
        return bounds.largest().flatMap(value -> bounds.respectingStep(value, schema.getMultipleOf()));
    }

    /**
     * Returns the smallest number accepted by a schema, respecting {@code multipleOf}.
     *
     * @param schema the schema declaring the constraints
     * @return the number, or empty when there is no lower bound or no number is accepted
     */
    public static Optional<BigDecimal> smallestOf(Schema<?> schema) {
        NumericBounds bounds = of(schema);
        return bounds.smallest().flatMap(value -> bounds.respectingStep(value, schema.getMultipleOf()));
    }

    private Optional<BigDecimal> respectingStep(BigDecimal value, BigDecimal step) {
        return step == null || step.signum() <= 0 ? Optional.of(value) : multipleNextTo(value, step);
    }

    /**
     * Describes a lower or upper bound in messages.
     *
     * @param bound     the bound, possibly null
     * @param exclusive whether the bound itself is not accepted
     * @return the text of the bound
     */
    public static String describe(BigDecimal bound, boolean exclusive) {
        return bound != null && exclusive ? "exclusive " + bound : String.valueOf(bound);
    }

    public boolean contains(BigDecimal value) {
        return !isBelow(value) && !isAbove(value);
    }

    /**
     * Checks if the bounds contradict each other.
     *
     * @return true if no number is within the bounds
     */
    public boolean isEmpty() {
        return min != null && max != null
                && (min.compareTo(max) > 0 || (min.compareTo(max) == 0 && (minExclusive || maxExclusive)));
    }

    /**
     * Returns the preferred value when it is within the bounds, or an accepted value next to the bound it exceeds.
     *
     * @param preferred the preferred value
     * @return a value within the bounds, unless they are contradictory
     */
    public BigDecimal closestTo(BigDecimal preferred) {
        if (contains(preferred)) {
            return preferred;
        }
        BigDecimal exceeded = isBelow(preferred) ? min : max;
        BigDecimal opposite = isBelow(preferred) ? max : min;
        BigDecimal next = isBelow(preferred) ? exceeded.add(BigDecimal.ONE) : exceeded.subtract(BigDecimal.ONE);
        return Stream.of(exceeded, next, opposite).filter(Objects::nonNull).filter(this::contains).findFirst().orElseGet(this::middle);
    }

    /**
     * Finds a multiple of the given step which is within the bounds.
     *
     * @param value the value to start from
     * @param step  the positive step
     * @return the multiple next to the value, or empty when none of the closest multiples is within the bounds
     */
    public Optional<BigDecimal> multipleNextTo(BigDecimal value, BigDecimal step) {
        BigDecimal multiple = value.divide(step, 0, RoundingMode.DOWN).multiply(step);
        return Stream.of(multiple, multiple.add(step), multiple.subtract(step)).filter(this::contains).findFirst();
    }

    /**
     * Returns the number halfway between the bounds.
     *
     * @return the middle of the range, which must have both bounds
     */
    public BigDecimal middle() {
        return min.add(max).multiply(new BigDecimal("0.5"));
    }

    /**
     * Checks if values accepted by the lower bound of other bounds are not accepted anymore.
     *
     * @param other the bounds to compare with
     * @return true if this lower bound is higher, or exclusive while the other one is not
     */
    public boolean isMinStricterThan(NumericBounds other) {
        return min != null && (other.min == null || min.compareTo(other.min) > 0 || (min.compareTo(other.min) == 0 && minExclusive && !other.minExclusive));
    }

    /**
     * Checks if values accepted by the upper bound of other bounds are not accepted anymore.
     *
     * @param other the bounds to compare with
     * @return true if this upper bound is lower, or exclusive while the other one is not
     */
    public boolean isMaxStricterThan(NumericBounds other) {
        return max != null && (other.max == null || max.compareTo(other.max) < 0 || (max.compareTo(other.max) == 0 && maxExclusive && !other.maxExclusive));
    }

    private boolean isBelow(BigDecimal value) {
        return min != null && value.compareTo(min) < (minExclusive ? 1 : 0);
    }

    private boolean isAbove(BigDecimal value) {
        return max != null && value.compareTo(max) > (maxExclusive ? -1 : 0);
    }
}
