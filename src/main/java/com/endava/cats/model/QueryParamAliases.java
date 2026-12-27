package com.endava.cats.model;

import java.util.Map;
import java.util.Set;

/**
 * Maps internal synthetic payload keys to wire query parameter names when an operation
 * declares both a {@code path} and a {@code query} parameter with the same name.
 */
public final class QueryParamAliases {
    private static final String COLLIDING_QUERY_PREFIX = "__cats_query_";

    private QueryParamAliases() {
    }

    public static String allocate(String wireName, Set<String> existingKeys) {
        String candidate = COLLIDING_QUERY_PREFIX + wireName;
        if (existingKeys == null || !existingKeys.contains(candidate)) {
            return candidate;
        }
        int suffix = 2;
        while (existingKeys.contains(candidate + "_" + suffix)) {
            suffix++;
        }
        return candidate + "_" + suffix;
    }

    public static boolean isAliasedKey(Map<String, String> aliases, String fieldPath) {
        if (aliases == null || aliases.isEmpty() || fieldPath == null) {
            return false;
        }
        return aliases.containsKey(rootSegment(fieldPath));
    }

    public static boolean hasCollidingWireName(Map<String, String> aliases, String wireName) {
        if (aliases == null || aliases.isEmpty() || wireName == null) {
            return false;
        }
        return aliases.containsValue(wireName);
    }

    public static String toWireName(Map<String, String> aliases, String fieldPath) {
        if (aliases == null || aliases.isEmpty() || fieldPath == null) {
            return fieldPath;
        }
        String root = rootSegment(fieldPath);
        String wireRoot = aliases.get(root);
        if (wireRoot == null) {
            return fieldPath;
        }
        return root.length() == fieldPath.length()
                ? wireRoot
                : wireRoot + fieldPath.substring(root.length());
    }

    public static String toPayloadKey(Map<String, String> aliases, String wireName) {
        if (aliases == null || aliases.isEmpty() || wireName == null) {
            return wireName;
        }
        return aliases.entrySet().stream()
                .filter(entry -> wireName.equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(wireName);
    }

    /**
     * Replaces the name of the parameter at the start of a field path with its payload key.
     *
     * @param aliases  wire names by payload key
     * @param wirePath the field path starting with a query parameter name, using {@code #} as the nesting separator
     * @return the path of the same field inside the payload
     */
    public static String toPayloadPath(Map<String, String> aliases, String wirePath) {
        String root = rootSegment(wirePath);
        return toPayloadKey(aliases, root) + wirePath.substring(root.length());
    }

    public static boolean isQueryParamKey(Set<String> queryParams, Map<String, String> aliases, String key) {
        if (key == null) {
            return false;
        }
        if (aliases != null && aliases.containsKey(key)) {
            return true;
        }
        if (hasCollidingWireName(aliases, key)) {
            return false;
        }
        return queryParams != null && queryParams.contains(key);
    }

    public static String resolveLocationSelector(Map<String, String> aliases, String selector) {
        if (selector == null || aliases == null || aliases.isEmpty()) {
            return selector;
        }
        if (selector.startsWith("query#")) {
            return toPayloadPath(aliases, selector.substring("query#".length()));
        }
        if (selector.startsWith("path#")) {
            String rest = selector.substring("path#".length());
            return hasCollidingWireName(aliases, rest) ? rest : selector;
        }
        return selector;
    }

    public static boolean matchesFieldSelector(Map<String, String> aliases, String fieldName, String selector) {
        if (fieldName == null || selector == null) {
            return false;
        }
        if (selector.startsWith("query#") || selector.startsWith("path#")) {
            String resolved = resolveLocationSelector(aliases, selector);
            return fieldName.equals(resolved) || fieldName.startsWith(resolved + "#");
        }
        if (fieldName.equals(selector) || fieldName.startsWith(selector + "#")) {
            return true;
        }
        String wireName = toWireName(aliases, fieldName);
        return !wireName.equals(fieldName) && (wireName.equals(selector) || wireName.startsWith(selector + "#"));
    }

    private static String rootSegment(String fieldPath) {
        int hash = fieldPath.indexOf('#');
        return hash < 0 ? fieldPath : fieldPath.substring(0, hash);
    }
}
