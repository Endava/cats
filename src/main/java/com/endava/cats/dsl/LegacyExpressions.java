package com.endava.cats.dsl;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Detects reflective {@code T(fully.qualified.Type).method()} expressions. They are no longer evaluated by
 * {@link CatsDSLParser} and are passed through as literal values, so configuration still containing them
 * needs to be migrated to {@code #(...)} shorthand functions.
 */
public final class LegacyExpressions {
    private static final Pattern TYPE_EXPRESSION =
            Pattern.compile("^\\s*T\\(\\s*[A-Za-z_][\\w$]*(?:\\.[A-Za-z_][\\w$]*)+\\s*\\)\\s*\\.");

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
        return value instanceof String text && TYPE_EXPRESSION.matcher(text).find();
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
