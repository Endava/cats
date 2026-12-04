package com.endava.cats.report.wfc;

import com.endava.cats.http.HttpMethod;
import com.google.common.base.Splitter;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds a per-path lookup table of {@link PathAllowContract} entries from an {@link OpenAPI} specification.
 */
public final class PathAllowContractIndex {

    private PathAllowContractIndex() {
        // Utility class
    }

    /**
     * Indexes all documented paths in {@code openAPI}.
     *
     * @param openAPI the parsed OpenAPI specification (may be {@code null})
     * @return an unmodifiable map from contract path to its {@link PathAllowContract}
     */
    public static Map<String, PathAllowContract> from(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null || openAPI.getPaths().isEmpty()) {
            return Map.of();
        }
        Map<String, PathItem> paths = openAPI.getPaths();
        Map<String, PathAllowContract> index = new LinkedHashMap<>();
        paths.forEach((path, item) -> {
            if (StringUtils.isNotBlank(path) && item != null) {
                Set<String> required = declaredMethods(item).collect(Collectors.toCollection(TreeSet::new));
                Set<String> permitted = Stream.concat(Stream.of(item), overlappingPathItems(path, paths))
                        .flatMap(PathAllowContractIndex::declaredMethods)
                        .collect(Collectors.toCollection(TreeSet::new));
                index.put(path.trim(), new PathAllowContract(required, permitted, true));
            }
        });
        return Map.copyOf(index);
    }

    private static Stream<PathItem> overlappingPathItems(String path, Map<String, PathItem> paths) {
        String normalizedPath = withoutTrailingSlash(path.trim());
        return paths.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getValue() != null)
                .filter(entry -> matchesTemplate(withoutTrailingSlash(entry.getKey().trim()), normalizedPath))
                .map(Map.Entry::getValue);
    }

    private static Stream<String> declaredMethods(PathItem pathItem) {
        return HttpMethod.OPERATIONS.entrySet().stream()
                .filter(entry -> entry.getValue().apply(pathItem) != null)
                .map(entry -> entry.getKey().name());
    }

    private static final Splitter SLASH_SPLITTER = Splitter.on('/');

    private static boolean matchesTemplate(String template, String concreteOrTemplate) {
        List<String> expected = SLASH_SPLITTER.splitToList(template);
        List<String> actual = SLASH_SPLITTER.splitToList(concreteOrTemplate);
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            String expectedSeg = expected.get(i);
            String actualSeg = actual.get(i);
            if (isTemplateSegment(expectedSeg)) {
                if (actualSeg.isBlank()) {
                    return false;
                }
            } else if (!expectedSeg.equals(actualSeg)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTemplateSegment(String segment) {
        return segment.matches("\\{[^/]+}");
    }

    private static String withoutTrailingSlash(String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
