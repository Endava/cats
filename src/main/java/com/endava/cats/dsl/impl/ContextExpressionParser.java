package com.endava.cats.dsl.impl;

import com.endava.cats.dsl.api.Parser;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.jayway.jsonpath.JsonPath;

import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-reflection parser resolving context variables and JSONPath expressions
 * ({@code request.*}, {@code path.*}, {@code response.*}, direct context keys,
 * and embedded {@code ${...}} placeholders). Unprefixed field paths are read from the
 * response first and fall back to the request.
 * <p>
 * Fail-soft: unresolved references or malformed JSONPath expressions return the
 * original expression unchanged.
 */
public class ContextExpressionParser implements Parser {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]*)}");
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(getClass());

    @Override
    public String parse(String expression, Map<String, String> context) {
        if (expression == null) {
            return null;
        }
        Map<String, String> safeContext = context == null ? Map.of() : context;
        String trimmed = expression.trim();
        if (expression.contains("${")) {
            return interpolatePlaceholders(expression, safeContext);
        }
        String resolved = resolveReference(normalizePrefix(trimmed), safeContext);
        return resolved != null ? resolved : expression;
    }

    private String interpolatePlaceholders(String expression, Map<String, String> context) {
        Matcher matcher = PLACEHOLDER.matcher(expression);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String key = normalizePrefix(matcher.group(1).trim());
            String resolved = resolveReference(key, context);
            String replacement = resolved != null ? resolved : matcher.group(0);
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private String resolveReference(String key, Map<String, String> context) {
        if (key.isEmpty()) {
            return null;
        }
        if (context.containsKey(key)) {
            return context.get(key);
        }
        if (key.startsWith("request.")) {
            return readJsonPath(firstPresent(context, Parser.REQUEST, "request"), key.substring("request.".length()));
        }
        if (key.startsWith("path.")) {
            return readJsonPath(firstPresent(context, Parser.PATH, "path"), key.substring("path.".length()));
        }
        if (key.startsWith("response.")) {
            return readJsonPath(firstPresent(context, Parser.RESPONSE, "response"), key.substring("response.".length()));
        }
        return Optional.ofNullable(readJsonPath(firstPresent(context, Parser.RESPONSE, "response"), key))
                .orElseGet(() -> readJsonPath(firstPresent(context, Parser.REQUEST, "request"), key));
    }

    private String readJsonPath(String json, String fieldPath) {
        if (json == null || json.isBlank() || fieldPath.isBlank()) {
            return null;
        }
        try {
            Object value = JsonPath.read(json, "$." + fieldPath);
            return value == null ? null : String.valueOf(value);
        } catch (Exception e) {
            log.trace("Could not resolve JSONPath $.{}: {}", fieldPath, e.getMessage());
            return null;
        }
    }

    private static String firstPresent(Map<String, String> context, String primaryKey, String fallbackKey) {
        String primary = context.get(primaryKey);
        return primary != null ? primary : context.get(fallbackKey);
    }

    private static String normalizePrefix(String expression) {
        return expression
                .replace("$request", "request")
                .replace("request#", "request.")
                .replace("$path", "path")
                .replace("path#", "path.")
                .replace("$response", "response");
    }
}
