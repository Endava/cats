package com.endava.cats.report.wfc;

import com.endava.cats.http.HttpMethod;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Expected and permitted HTTP methods for a contract path's {@code Allow} header (RFC 9110 §10.2.1).
 * Implicit methods ({@code HEAD} and {@code OPTIONS}) are ignored because servers commonly implement them implicitly.
 */
public record PathAllowContract(Set<String> requiredMethods, Set<String> permittedMethods, boolean known) {
    private static final Set<String> IMPLICIT_METHODS = Set.of(HttpMethod.HEAD.name(), HttpMethod.OPTIONS.name());

    /** Sentinel used when OpenAPI path metadata is unavailable. */
    public static final PathAllowContract UNKNOWN = new PathAllowContract(Set.of(), Set.of(), false);

    public PathAllowContract {
        requiredMethods = requiredMethods == null ? Set.of() : Set.copyOf(requiredMethods);
        permittedMethods = permittedMethods == null ? Set.of() : Set.copyOf(permittedMethods);
    }

    /**
     * Checks whether the returned {@code Allow} header methods conform to the documented contract for this path.
     *
     * @param allowedMethods uppercase HTTP method tokens parsed from {@code Allow} response headers
     * @return {@code true} if no undocumented methods are listed and no documented methods are omitted
     */
    public boolean matches(Set<String> allowedMethods) {
        if (!known || allowedMethods == null) {
            return true;
        }
        Set<String> normalized = allowedMethods.stream()
                .map(method -> method.trim().toUpperCase(Locale.ROOT))
                .filter(Predicate.not(String::isEmpty))
                .collect(Collectors.toCollection(TreeSet::new));
        boolean hasUndocumented = normalized.stream()
                .filter(Predicate.not(permittedMethods::contains))
                .anyMatch(Predicate.not(IMPLICIT_METHODS::contains));
        boolean hasMissing = requiredMethods.stream()
                .filter(Predicate.not(normalized::contains))
                .anyMatch(Predicate.not(IMPLICIT_METHODS::contains));
        return !hasUndocumented && !hasMissing;
    }
}
