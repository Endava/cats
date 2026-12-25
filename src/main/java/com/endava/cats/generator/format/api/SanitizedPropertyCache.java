package com.endava.cats.generator.format.api;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Bounded cache of sanitized property names and formats. While selecting a format generator, every generator
 * sanitizes the same property name and format, so caching avoids repeating that work once per generator.
 */
final class SanitizedPropertyCache {
    private static final int MAX_ENTRIES = 4096;
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private SanitizedPropertyCache() {
    }

    static String computeIfAbsent(String input, UnaryOperator<String> sanitizer) {
        String cached = CACHE.get(input);
        if (cached != null) {
            return cached;
        }
        if (CACHE.size() >= MAX_ENTRIES) {
            CACHE.clear();
        }
        return CACHE.computeIfAbsent(input, sanitizer);
    }
}
