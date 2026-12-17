package com.endava.cats.report.error.fields;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * Tells which {@link ErrorFieldRole} a field of a JSON error body plays, from its name.
 */
@FunctionalInterface
public interface ErrorFieldRoles {

    /**
     * Resolves the role of a field.
     *
     * @param fieldName the JSON key
     * @return the role, or empty when the field has none
     */
    Optional<ErrorFieldRole> roleOf(String fieldName);

    /**
     * Tells whether a field plays the given role.
     *
     * @param fieldName the JSON key
     * @param role      the role to test
     * @return {@code true} if {@link #roleOf(String)} is the given role
     */
    default boolean has(String fieldName, ErrorFieldRole role) {
        return roleOf(fieldName).filter(role::equals).isPresent();
    }

    /**
     * Returns a view that treats fields matching the predicate as {@link ErrorFieldRole#VARIABLE}.
     *
     * @param ignored predicate matching field names to ignore
     * @return wrapped field roles
     */
    default ErrorFieldRoles withIgnoredFields(Predicate<String> ignored) {
        return fieldName -> ignored.test(fieldName) ? Optional.of(ErrorFieldRole.VARIABLE) : roleOf(fieldName);
    }
}
