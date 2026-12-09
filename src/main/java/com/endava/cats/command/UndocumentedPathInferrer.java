package com.endava.cats.command;

import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Deterministically infers undocumented partial/ancestor and previous-version API paths from an OpenAPI contract.
 */
final class UndocumentedPathInferrer {
    private static final String URL_PATH_SEPARATOR = "/";
    private static final Pattern PATH_PARAM_PATTERN = Pattern.compile("\\{[^}]+}");
    private static final Pattern VERSION_SEGMENT = Pattern.compile("^v(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> BOILERPLATE_SEGMENTS = Set.of(
            "api", "rest", "public", "internal", "service", "services");

    enum InferenceKind {
        ANCESTOR_PATH,
        PREVIOUS_VERSION
    }

    record InferredPathCandidate(String path, String sourcePath, InferenceKind kind,
                                 List<Parameter> inheritedParameters) {
        InferredPathCandidate {
            inheritedParameters = inheritedParameters == null ? List.of() : List.copyOf(inheritedParameters);
        }

        boolean hasPathParameters() {
            return path.contains("{");
        }
    }

    private UndocumentedPathInferrer() {
        // Utility class
    }

    static List<InferredPathCandidate> infer(OpenAPI openAPI, List<String> scopePaths, int maxCandidates) {
        if (openAPI == null || openAPI.getPaths() == null || openAPI.getPaths().isEmpty() || maxCandidates <= 0) {
            return List.of();
        }
        Set<String> documentedNormalized = openAPI.getPaths().keySet().stream()
                .map(UndocumentedPathInferrer::normalizeTemplate)
                .collect(Collectors.toSet());
        int ignoredBasePrefixDepth = computeBoilerplateBasePrefixDepth(openAPI.getPaths().keySet());
        List<String> sourcePaths = resolveScopePaths(openAPI, scopePaths);

        Map<String, InferredPathCandidate> ancestors = new LinkedHashMap<>();
        Map<String, InferredPathCandidate> previousVersions = new LinkedHashMap<>();
        for (String sourcePath : sourcePaths) {
            PathItem sourceItem = openAPI.getPaths().get(sourcePath);
            if (sourceItem == null) {
                continue;
            }
            collectAncestors(openAPI, sourcePath, sourceItem, documentedNormalized, ignoredBasePrefixDepth, ancestors);
            collectPreviousVersion(openAPI, sourcePath, sourceItem, documentedNormalized, previousVersions);
        }
        List<InferredPathCandidate> sortedAncestors = ancestors.values().stream()
                .sorted(Comparator.comparingInt((InferredPathCandidate c) -> splitSegments(c.path()).size()).reversed())
                .toList();
        return Stream.concat(sortedAncestors.stream(), previousVersions.values().stream())
                .limit(maxCandidates)
                .toList();
    }

    static String normalizeTemplate(String path) {
        if (StringUtils.isBlank(path)) {
            return URL_PATH_SEPARATOR;
        }
        String trimmed = path.trim();
        String withSlash = trimmed.startsWith(URL_PATH_SEPARATOR) ? trimmed : URL_PATH_SEPARATOR + trimmed;
        String withoutTrailing = withSlash.length() > 1 && withSlash.endsWith(URL_PATH_SEPARATOR)
                ? withSlash.substring(0, withSlash.length() - 1) : withSlash;
        return PATH_PARAM_PATTERN.matcher(withoutTrailing).replaceAll("{}");
    }

    private static List<String> resolveScopePaths(OpenAPI openAPI, List<String> scopePaths) {
        if (scopePaths == null || scopePaths.isEmpty()) {
            return List.copyOf(openAPI.getPaths().keySet());
        }
        return scopePaths.stream().filter(openAPI.getPaths()::containsKey).toList();
    }

    private static void collectAncestors(OpenAPI openAPI, String sourcePath, PathItem sourceItem,
                                         Set<String> documentedNormalized, int ignoredBasePrefixDepth,
                                         Map<String, InferredPathCandidate> target) {
        List<String> segments = splitSegments(sourcePath);
        for (int len = segments.size() - 1; len >= 1; len--) {
            List<String> prefix = segments.subList(0, len);
            if (len <= ignoredBasePrefixDepth || isBoilerplateOnly(prefix)) {
                continue;
            }
            String candidatePath = URL_PATH_SEPARATOR + String.join(URL_PATH_SEPARATOR, prefix);
            addIfUndocumented(openAPI, candidatePath, sourcePath, sourceItem, InferenceKind.ANCESTOR_PATH,
                    documentedNormalized, target);
        }
    }

    private static void collectPreviousVersion(OpenAPI openAPI, String sourcePath, PathItem sourceItem,
                                               Set<String> documentedNormalized,
                                               Map<String, InferredPathCandidate> target) {
        List<String> segments = splitSegments(sourcePath);
        for (int i = 0; i < segments.size(); i++) {
            Optional<String> previousSegment = decrementVersionSegment(segments.get(i));
            if (previousSegment.isEmpty()) {
                continue;
            }
            List<String> mutated = new ArrayList<>(segments);
            mutated.set(i, previousSegment.get());
            String candidatePath = URL_PATH_SEPARATOR + String.join(URL_PATH_SEPARATOR, mutated);
            addIfUndocumented(openAPI, candidatePath, sourcePath, sourceItem, InferenceKind.PREVIOUS_VERSION,
                    documentedNormalized, target);
            return;
        }
    }

    private static void addIfUndocumented(OpenAPI openAPI, String candidatePath, String sourcePath,
                                          PathItem sourceItem, InferenceKind kind,
                                          Set<String> documentedNormalized,
                                          Map<String, InferredPathCandidate> target) {
        String normalized = normalizeTemplate(candidatePath);
        if (documentedNormalized.contains(normalized) || target.containsKey(normalized)) {
            return;
        }
        List<Parameter> inherited = extractInheritedParameters(openAPI, candidatePath, sourceItem);
        target.put(normalized, new InferredPathCandidate(candidatePath, sourcePath, kind, inherited));
    }

    private static List<Parameter> extractInheritedParameters(OpenAPI openAPI, String candidatePath, PathItem sourceItem) {
        Set<String> requiredPathVars = OpenApiUtils.getPathVariables(candidatePath);
        Map<String, Parameter> pathParams = new LinkedHashMap<>();
        Map<String, Parameter> headerParams = new LinkedHashMap<>();

        collectParameters(openAPI, sourceItem).forEach(param -> {
            if ("path".equalsIgnoreCase(param.getIn()) && requiredPathVars.contains(param.getName())) {
                pathParams.putIfAbsent(param.getName(), param);
            } else if ("header".equalsIgnoreCase(param.getIn()) && StringUtils.isNotBlank(param.getName())) {
                headerParams.putIfAbsent(param.getName(), param);
            }
        });
        requiredPathVars.forEach(varName -> pathParams.computeIfAbsent(varName, UndocumentedPathInferrer::fallbackPathParameter));
        return Stream.concat(pathParams.values().stream(), headerParams.values().stream()).toList();
    }

    private static List<Parameter> collectParameters(OpenAPI openAPI, PathItem item) {
        Stream<Parameter> pathLevel = Optional.ofNullable(item.getParameters()).orElse(List.of()).stream();
        Stream<Parameter> opLevel = Optional.ofNullable(item.readOperations()).orElse(List.of()).stream()
                .map(Operation::getParameters)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream);
        return Stream.concat(pathLevel, opLevel)
                .map(param -> resolveParameterRef(openAPI, param))
                .filter(Objects::nonNull)
                .toList();
    }

    private static Parameter resolveParameterRef(OpenAPI openAPI, Parameter parameter) {
        if (parameter == null || parameter.get$ref() == null) {
            return parameter;
        }
        if (openAPI.getComponents() == null || openAPI.getComponents().getParameters() == null) {
            return parameter;
        }
        String refName = CatsModelUtils.getSimpleRef(parameter.get$ref());
        return Optional.ofNullable(openAPI.getComponents().getParameters().get(refName)).orElse(parameter);
    }

    private static Parameter fallbackPathParameter(String name) {
        Schema<?> schema = new Schema<>();
        schema.setType("string");
        return new Parameter().name(name).in("path").required(true).schema(schema);
    }

    private static int computeBoilerplateBasePrefixDepth(Set<String> paths) {
        if (paths.size() < 2) {
            return 0;
        }
        List<List<String>> segmented = paths.stream().map(UndocumentedPathInferrer::splitSegments).toList();
        List<String> common = findCommonStaticPrefix(segmented);
        int depth = 0;
        for (int i = 0; i < common.size(); i++) {
            if (isBoilerplateSegment(common.get(i))) {
                depth = i + 1;
            }
        }
        return depth;
    }

    private static List<String> findCommonStaticPrefix(List<List<String>> segmentedPaths) {
        List<String> first = segmentedPaths.getFirst();
        int maxLen = segmentedPaths.stream().mapToInt(List::size).min().orElse(0);
        List<String> prefix = new ArrayList<>();
        for (int i = 0; i < maxLen; i++) {
            String segment = first.get(i);
            int index = i;
            if (segment.contains("{") || !segmentedPaths.stream().allMatch(segs -> segment.equals(segs.get(index)))) {
                break;
            }
            prefix.add(segment);
        }
        return prefix;
    }

    private static boolean isBoilerplateOnly(List<String> segments) {
        return segments.stream().allMatch(UndocumentedPathInferrer::isBoilerplateSegment);
    }

    private static boolean isBoilerplateSegment(String segment) {
        if (StringUtils.isBlank(segment) || segment.contains("{")) {
            return false;
        }
        String lower = segment.toLowerCase(Locale.ROOT);
        return BOILERPLATE_SEGMENTS.contains(lower) || VERSION_SEGMENT.matcher(lower).matches();
    }

    private static Optional<String> decrementVersionSegment(String segment) {
        var matcher = VERSION_SEGMENT.matcher(segment);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        try {
            int version = Integer.parseInt(matcher.group(1));
            if (version < 2) {
                return Optional.empty();
            }
            char prefix = segment.charAt(0);
            return Optional.of(prefix + String.valueOf(version - 1));
        } catch (NumberFormatException _) {
            return Optional.empty();
        }
    }

    static List<String> splitSegments(String path) {
        if (StringUtils.isBlank(path)) {
            return List.of();
        }
        return Arrays.stream(path.trim().split(URL_PATH_SEPARATOR))
                .filter(StringUtils::isNotBlank)
                .toList();
    }
}
