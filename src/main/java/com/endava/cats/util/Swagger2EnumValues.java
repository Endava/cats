package com.endava.cats.util;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Converts the enum values of Swagger 2 numbers and booleans, which the library keeps as text and only converts when all of them
 * match the declared type. A single wrong value would otherwise make the whole contract unreadable.
 */
final class Swagger2EnumValues {
    private static final Set<String> CONVERTED_TYPES = Set.of("integer", "number", "boolean");
    private static final int MAX_DIGITS = 1_000;

    private final Set<String> messages = new LinkedHashSet<>();

    static boolean needsConversion(String type, List<String> values) {
        return type != null && CONVERTED_TYPES.contains(type) && !CatsUtil.isEmpty(values);
    }

    /**
     * Converts the values matching the type and records a message for each of the others.
     *
     * @param type   the declared type: integer, number or boolean
     * @param values the declared values as text
     * @return the converted values, including declared nulls, or null when there are no values other than null
     */
    List<Object> convert(String type, List<String> values) {
        List<Object> converted = new ArrayList<>();
        for (String value : values) {
            if (value == null || "null".equals(value)) {
                converted.add(null);
            } else {
                convert(type, value).ifPresentOrElse(converted::add,
                        () -> messages.add("enum value `%s` cannot be read as `%s`".formatted(value, type)));
            }
        }
        return converted.stream().allMatch(Objects::isNull) ? null : converted;
    }

    List<String> messages() {
        return List.copyOf(messages);
    }

    private static Optional<Object> convert(String type, String value) {
        if ("boolean".equals(type)) {
            return "true".equals(value) || "false".equals(value) ? Optional.of(Boolean.valueOf(value)) : Optional.empty();
        }
        Optional<BigDecimal> number = Optional.of(value).flatMap(Swagger2EnumValues::parseNumber);
        return "integer".equals(type)
                ? number.filter(parsed -> parsed.stripTrailingZeros().scale() <= 0).map(BigDecimal::toBigInteger).flatMap(Swagger2EnumValues::narrow)
                : number.map(Object.class::cast);
    }

    private static Optional<BigDecimal> parseNumber(String value) {
        try {
            BigDecimal number = new BigDecimal(value);
            return Math.abs((long) number.precision() - number.scale()) <= MAX_DIGITS ? Optional.of(number) : Optional.empty();
        } catch (NumberFormatException _) {
            return Optional.empty();
        }
    }

    /** Swagger Parser reads integers outside the {@code int64} range as null, so they are left out. */
    private static Optional<Object> narrow(BigInteger value) {
        if (value.bitLength() < Integer.SIZE) {
            return Optional.of(value.intValue());
        }
        return value.bitLength() < Long.SIZE ? Optional.of(value.longValue()) : Optional.empty();
    }
}
