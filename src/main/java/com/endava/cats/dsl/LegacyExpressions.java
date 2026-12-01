package com.endava.cats.dsl;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Detects reflective {@code T(fully.qualified.Type).method()} expressions. They are no longer evaluated by
 * {@link CatsDSLParser} and are passed through as literal values, so configuration still containing them
 * needs to be migrated to {@code #(...)} shorthand functions.
 */
public final class LegacyExpressions {
    private LegacyExpressions() {
        // Static helpers only.
    }

    /**
     * Checks whether the given configuration value is a legacy reflective type expression.
     *
     * @param value a configuration value of any type
     * @return {@code true} if the value is a string starting with {@code T(fully.qualified.Type).}
     */
    public static boolean isTypeExpression(Object value) {
        if (!(value instanceof String text)) {
            return false;
        }
        String trimmed = text.trim();
        if (!trimmed.startsWith("T(")) {
            return false;
        }
        int closeParen = trimmed.indexOf(')', 2);
        if (closeParen < 0 || !trimmed.substring(closeParen + 1).trim().startsWith(".")) {
            return false;
        }
        String typeName = trimmed.substring(2, closeParen).trim();
        return isQualifiedJavaTypeName(typeName);
    }

    private static boolean isQualifiedJavaTypeName(String typeName) {
        if (!typeName.contains(".")) {
            return false;
        }
        String[] segments = typeName.split("\\.", -1);
        return Arrays.stream(segments).allMatch(LegacyExpressions::isJavaIdentifierSegment);
    }

    private static boolean isJavaIdentifierSegment(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        char first = segment.charAt(0);
        if (!isAsciiLetterOrUnderscore(first)) {
            return false;
        }
        for (int i = 1; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (!isAsciiLetterOrUnderscore(c) && !isAsciiDigit(c) && c != '$') {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiLetterOrUnderscore(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Collects the distinct legacy reflective type expressions found anywhere inside the given configuration,
     * descending into nested maps and collections.
     *
     * @param configuration a configuration value, map, or collection; may be {@code null}
     * @return the distinct legacy expressions in encounter order
     */
    public static List<String> findTypeExpressions(Object configuration) {
        return flatten(configuration)
                .filter(LegacyExpressions::isTypeExpression)
                .map(String.class::cast)
                .distinct()
                .toList();
    }

    private static Stream<Object> flatten(Object value) {
        return switch (value) {
            case null -> Stream.empty();
            case Map<?, ?> map -> map.values().stream().flatMap(LegacyExpressions::flatten);
            case Collection<?> collection -> collection.stream().flatMap(LegacyExpressions::flatten);
            default -> Stream.of(value);
        };
    }
}
