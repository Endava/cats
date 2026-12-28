package com.endava.cats.fuzzer.special;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FunctionalFlowStep;
import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.PathSegment;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Finds the steps of a flow which can never run because the contract does not declare their operation, usually due to a typo.
 *
 * @param openAPI   the contract
 * @param constants the variables with the same value during the entire flow
 */
record FlowOperationsValidator(OpenAPI openAPI, Map<String, String> constants) {
    static void validate(FunctionalFlowDocument document, List<FunctionalFlowStep> steps, Map<String, String> environmentVariables, OpenAPI openAPI) {
        FlowOperationsValidator validator = new FlowOperationsValidator(openAPI, constantsOf(document, environmentVariables));
        List<String> unknown = steps.stream().flatMap(validator::unknownOperations).toList();
        if (!unknown.isEmpty()) {
            throw new CatsUsageException("The contract does not declare the operations of all flow steps: %s. Check the path and the HTTP method of these steps."
                    .formatted(String.join(", ", unknown)));
        }
    }

    static List<String> targetPaths(FunctionalFlowStep step) {
        return step.targetPaths().isEmpty() ? List.of(StringUtils.defaultString(step.rawTarget())) : step.targetPaths();
    }

    static boolean hasMethod(PathItem pathItem, FunctionalFlowStep step) {
        return step.allMethods() || step.method() == null || pathItem.get$ref() != null
                || pathItem.readOperationsMap().keySet().stream().anyMatch(method -> step.method().matches(method.name()));
    }

    private static Map<String, String> constantsOf(FunctionalFlowDocument document, Map<String, String> environmentVariables) {
        Map<String, String> constants = new HashMap<>(Optional.ofNullable(environmentVariables).orElse(Map.of()));
        Optional.ofNullable(document.variables()).orElse(Map.of()).forEach((name, value) -> constants.put(name, Objects.toString(value, "")));
        document.steps().stream().flatMap(FlowOperationsValidator::changedVariables).forEach(constants::remove);
        constants.values().removeIf(value -> value == null || FlowPath.hasExpression(value));
        return constants;
    }

    private static Stream<String> changedVariables(FunctionalFlowStep step) {
        return Stream.concat(Optional.ofNullable(step.save()).orElse(Map.of()).keySet().stream(),
                Optional.ofNullable(step.forEach()).orElse(List.of()).stream().flatMap(row -> row.keySet().stream()));
    }

    private Stream<String> unknownOperations(FunctionalFlowStep step) {
        return targetPaths(step).stream()
                .filter(path -> !CatsDSLWords.ALL.equalsIgnoreCase(path) && !isDeclared(step, path))
                .map(path -> "%s [%s %s]".formatted(step.name(), step.allMethods() || step.method() == null ? "ALL" : step.method(), path));
    }

    boolean isDeclared(FunctionalFlowStep step, String path) {
        FlowPath target = FlowPath.of(path).withQuery(step.query());
        return isDeclared(step, new FlowPath(target.path(), replaceConstants(target.query())), target.segments().stream().map(this::replaceConstants).toList());
    }

    /**
     * Checks if the contract has the operation of a step.
     *
     * @param step   the step to check
     * @param target one of the paths of the step, and its query
     * @param values the segments of the path, with the values which are already known
     * @return {@code false} only when no value of the remaining expressions leads to an operation
     */
    boolean isDeclared(FunctionalFlowStep step, FlowPath target, List<String> values) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return true;
        }
        List<List<String>> alternatives = withEmptyExpressions(values).flatMap(segments -> Stream.of(segments, FlowPath.splitValues(segments))).distinct().toList();
        return openAPI.getPaths().entrySet().stream()
                .filter(contractPath -> hasMethod(contractPath.getValue(), step))
                .map(contractPath -> FlowPath.of(contractPath.getKey()))
                .filter(target::hasFixedQueryValuesOf)
                .map(FlowPath::templateSegments)
                .anyMatch(template -> alternatives.stream().anyMatch(segments -> matches(segments, template)));
    }

    /** The first and the last segments can be missing, when the path starts with a base path or ends with optional values which are empty. */
    private static Stream<List<String>> withEmptyExpressions(List<String> segments) {
        int size = segments.size();
        int leading = (int) segments.stream().takeWhile(FlowPath::canBeEmpty).count();
        int trailing = (int) segments.reversed().stream().takeWhile(FlowPath::canBeEmpty).count();
        return IntStream.rangeClosed(0, leading).boxed()
                .flatMap(from -> IntStream.rangeClosed(0, Math.min(trailing, size - from)).mapToObj(missing -> segments.subList(from, size - missing)));
    }

    private String replaceConstants(String path) {
        return FunctionalFlowValidator.VAR_IDENTIFIER_PATTERN.matcher(path)
                .replaceAll(variable -> Matcher.quoteReplacement(constants.getOrDefault(variable.group(1), variable.group())));
    }

    /** The value of an expression is only known when the step runs and can have several segments. */
    private static boolean matches(List<String> segments, List<PathSegment> template) {
        if (segments.isEmpty() || template.isEmpty()) {
            return segments.isEmpty() && template.isEmpty();
        }
        List<String> nextSegments = segments.subList(1, segments.size());
        List<PathSegment> nextTemplate = template.subList(1, template.size());
        if (FlowPath.hasExpression(segments.getFirst())) {
            return matches(nextSegments, nextTemplate) || matches(segments, nextTemplate);
        }
        return template.getFirst().match(segments.getFirst()).isPresent() && matches(nextSegments, nextTemplate);
    }
}
