package com.endava.cats.fuzzer.special;

import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsRandom;

import java.util.List;
import java.util.Set;

/**
 * Generates deterministic raw HTTP request-target mutations (matrix parameters, malformed percent-encoding,
 * duplicate/empty query keys, and invalid UTF-8 query escapes) on the same operation path segment to exercise
 * strict URI/query parsers in JAX-RS, Jersey, Jetty, Dropwizard, and Spring frameworks.
 */
final class RawRequestTargetMutator {
    private static final int PROBE_COUNT = 7;

    private RawRequestTargetMutator() {
    }

    static String mutate(FuzzingData data) {
        String basePath = normalizeBasePath(data.getPath());
        String queryKey = selectQueryKey(data.getQueryParams());
        return switch (CatsRandom.instance().nextInt(PROBE_COUNT)) {
            case 0 -> basePath + ";cats=1;j=%00";
            case 1 -> "%s?%s=%%ZZ&cats=%%2".formatted(basePath, queryKey);
            case 2 -> "%s?%s=1&%s=%%00".formatted(basePath, queryKey, queryKey);
            case 3 -> "%s?=1&&%s[]=cats&%%u0000=1".formatted(basePath, queryKey);
            case 4 -> "%s?%%ZZ=1&%s=%%c0%%af".formatted(basePath, queryKey);
            case 5 -> "%s?%s=%%0d%%0a&cats=%%ff%%fe".formatted(basePath, queryKey);
            default -> basePath + ";%ZZ=1;%2e%2e=2";
        };
    }

    private static String normalizeBasePath(String path) {
        if (path == null || path.isBlank()) {
            return "/";
        }
        int queryIdx = path.indexOf('?');
        return queryIdx >= 0 ? path.substring(0, queryIdx) : path;
    }

    private static String selectQueryKey(Set<String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return "cats";
        }
        List<String> sorted = queryParams.stream()
                .filter(key -> key != null && !key.isBlank())
                .sorted()
                .toList();
        return sorted.isEmpty() ? "cats" : sorted.get(CatsRandom.instance().nextInt(sorted.size()));
    }
}
