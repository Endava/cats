package com.endava.cats.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable configuration for resolving an effective HTTP status code from a JSON response body field
 * (for APIs that return HTTP 200 envelopes containing an internal status or error code).
 *
 * @param field          dot-separated JSON path to extract (e.g. {@code result.providerCode})
 * @param whenHttpStatus wire HTTP status codes eligible for remapping (defaults to {@code [200]})
 * @param values         optional mapping from extracted field values to HTTP status codes
 * @param valuesSupplied whether the value table was explicitly supplied, even if it is empty
 */
public record ResponseStatusMappingConfig(
        String field,
        Set<Integer> whenHttpStatus,
        Map<String, Integer> values,
        boolean valuesSupplied) {

    public static final int MIN_HTTP_STATUS = 100;
    public static final int MAX_HTTP_STATUS = 599;
    public static final Set<Integer> DEFAULT_WHEN_HTTP_STATUS = Set.of(200);
    public static final ResponseStatusMappingConfig EMPTY =
            new ResponseStatusMappingConfig(null, DEFAULT_WHEN_HTTP_STATUS, Map.of());

    public ResponseStatusMappingConfig {
        field = normalizeField(field);
        whenHttpStatus = copyStatusSet(whenHttpStatus);
        values = copyValueMap(values);
        valuesSupplied = valuesSupplied || !values.isEmpty();
    }

    public ResponseStatusMappingConfig(String field, Set<Integer> whenHttpStatus, Map<String, Integer> values) {
        this(field, whenHttpStatus, values, false);
    }

    public static ResponseStatusMappingConfig forField(String field) {
        return new ResponseStatusMappingConfig(field, DEFAULT_WHEN_HTTP_STATUS, Map.of());
    }

    public boolean isEnabled() {
        return field != null;
    }

    public boolean matchesWireStatus(int wireStatusCode) {
        return whenHttpStatus.contains(wireStatusCode);
    }

    /**
     * Returns a copy with {@code fieldOverride} applied when non-blank, preserving any configured
     * {@code whenHttpStatus} and {@code values} mappings.
     *
     * @param fieldOverride explicit field override (for example from {@code --responseStatusField})
     * @return effective configuration
     */
    public ResponseStatusMappingConfig withFieldOverride(String fieldOverride) {
        String normalized = normalizeField(fieldOverride);
        if (normalized == null || normalized.equals(field)) {
            return this;
        }
        return new ResponseStatusMappingConfig(normalized, whenHttpStatus, values, valuesSupplied);
    }

    public static boolean isValidHttpStatus(int code) {
        return code >= MIN_HTTP_STATUS && code <= MAX_HTTP_STATUS;
    }

    private static String normalizeField(String rawField) {
        if (rawField == null) {
            return null;
        }
        String trimmed = rawField.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Set<Integer> copyStatusSet(Set<Integer> source) {
        if (source == null || source.isEmpty()) {
            return DEFAULT_WHEN_HTTP_STATUS;
        }
        Set<Integer> valid = new LinkedHashSet<>();
        source.stream()
                .filter(Objects::nonNull)
                .filter(ResponseStatusMappingConfig::isValidHttpStatus)
                .forEach(valid::add);
        return valid.isEmpty() ? DEFAULT_WHEN_HTTP_STATUS : Collections.unmodifiableSet(valid);
    }

    private static Map<String, Integer> copyValueMap(Map<String, Integer> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> valid = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key != null && value != null && isValidHttpStatus(value)) {
                valid.put(key, value);
            }
        });
        return valid.isEmpty() ? Map.of() : Collections.unmodifiableMap(valid);
    }
}
