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
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the steps of a flow which can never run because the contract does not declare their operation, usually due to a typo.
 *
 * @param openAPI   the contract
 * @param constants the variables with the same value during the entire flow
 */
record FlowOperationsValidator(OpenAPI openAPI, Map<String, String> constants) {
    private static final Pattern EXPRESSION = Pattern.compile("\\$|#\\(|T\\(");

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

    private static boolean hasMethod(PathItem pathItem, FunctionalFlowStep step) {
        return step.allMethods() || step.method() == null || pathItem.get$ref() != null
                || pathItem.readOperationsMap().keySet().stream().anyMatch(method -> step.method().matches(method.name()));
    }

    private static Map<String, String> constantsOf(FunctionalFlowDocument document, Map<String, String> environmentVariables) {
        Map<String, String> constants = new HashMap<>(Optional.ofNullable(environmentVariables).orElse(Map.of()));
        Optional.ofNullable(document.variables()).orElse(Map.of()).forEach((name, value) -> constants.put(name, String.valueOf(value)));
        document.steps().stream().flatMap(FlowOperationsValidator::changedVariables).forEach(constants::remove);
        constants.values().removeIf(value -> value == null || EXPRESSION.matcher(value).find());
        return constants;
    }

    private static Stream<String> changedVariables(FunctionalFlowStep step) {
        return Stream.concat(Optional.ofNullable(step.save()).orElse(Map.of()).keySet().stream(),
                Optional.ofNullable(step.forEach()).orElse(List.of()).stream().flatMap(row -> row.keySet().stream()));
    }

    private Stream<String> unknownOperations(FunctionalFlowStep step) {
        return targetPaths(step).stream()
                .filter(path -> !CatsDSLWords.ALL.equalsIgnoreCase(path) && !isDeclared(step, path))
                .map(path -> "%s [%s %s]".formatted(step.name(), step.allMethods() ? "ALL" : step.method(), path));
    }

    /**
     * Checks if the contract has the operation of a step.
     *
     * @param step the step to check
     * @param path one of the paths of the step
     * @return {@code false} only when no value of the expressions from the path leads to an operation
     */
    boolean isDeclared(FunctionalFlowStep step, String path) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return true;
        }
        List<String> segments = segments(replaceConstants(StringUtils.substringBefore(path, "?")));
        return openAPI.getPaths().entrySet().stream()
                .filter(contractPath -> hasMethod(contractPath.getValue(), step))
                .anyMatch(contractPath -> matches(segments, segments(contractPath.getKey())));
    }

    private String replaceConstants(String path) {
        return FunctionalFlowValidator.VAR_IDENTIFIER_PATTERN.matcher(path)
                .replaceAll(variable -> Matcher.quoteReplacement(constants.getOrDefault(variable.group(1), variable.group())));
    }

    private static List<String> segments(String path) {
        return List.of(StringUtils.strip(path, "/").split("/", -1));
    }

    /** The value of an expression is only known when the step runs and can have several segments. */
    private static boolean matches(List<String> segments, List<String> template) {
        if (segments.isEmpty() || template.isEmpty()) {
            return segments.isEmpty() && template.isEmpty();
        }
        List<String> nextSegments = segments.subList(1, segments.size());
        List<String> nextTemplate = template.subList(1, template.size());
        if (EXPRESSION.matcher(segments.getFirst()).find()) {
            return matches(nextSegments, nextTemplate) || matches(segments, nextTemplate);
        }
        return new PathSegment(template.getFirst()).match(segments.getFirst()).isPresent() && matches(nextSegments, nextTemplate);
    }
}
