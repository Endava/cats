package com.endava.cats.dsl;

import com.endava.cats.dsl.impl.EnvVariableParser;
import com.endava.cats.dsl.impl.ShorthandFunctionParser;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves dynamic values supplied through CATS configuration files.
 *
 * <p>Unlike {@link CatsDSLParser}, this resolver also expands placeholders embedded
 * in larger values, such as {@code Bearer ${token}} or {@code Bearer $$API_TOKEN}, before evaluating a CATS DSL
 * expression.</p>
 */
public final class DynamicValueResolver {
    private static final ShorthandFunctionParser SHORTHAND_PARSER = new ShorthandFunctionParser();
    private static final EnvVariableParser ENV_PARSER = new EnvVariableParser();
    private static final Pattern EMBEDDED_ENV_PLACEHOLDER = Pattern.compile("\\$\\$[A-Za-z_]\\w*");
    private static final Pattern EXPLICIT_STRING_CAST = Pattern.compile("(?i)^#\\(\\s*(?:str|string|tostring)\\s*\\(.*");

    private DynamicValueResolver() {
        // Utility class.
    }

    /**
     * Replaces known output variables and evaluates any remaining CATS DSL expression.
     *
     * @param value   value to resolve
     * @param context variables available to the resolver
     * @return the value returned by the CATS DSL parser
     */
    public static String resolve(String value, Map<String, String> context) {
        if (value == null) {
            return null;
        }

        String result = value;
        if (context != null) {
            for (Map.Entry<String, String> variable : context.entrySet()) {
                result = result.replace("${" + variable.getKey() + "}", variable.getValue());
            }
        }
        if (result.contains("$$") && !result.trim().startsWith("$$")) {
            result = expandEmbeddedEnvVariables(result, context);
        }
        if (result.contains("#(") && !result.trim().startsWith("#(")) {
            result = SHORTHAND_PARSER.parse(result, context);
        }
        return CatsDSLParser.parseAndGetResult(result, context);
    }

    /**
     * Resolves a dynamic value and preserves scalar boolean/numeric types when the original expression
     * is a standalone {@code #(...)} call.
     *
     * @param rawExpr the raw expression string
     * @param context variables available to the resolver
     * @return a Boolean, Long, Double, or String result
     */
    public static Object resolveAsTypedValue(String rawExpr, Map<String, String> context) {
        String resolved = resolve(rawExpr, context);
        return coerceScalarIfOriginalWasTyped(rawExpr, resolved);
    }

    public static Object coerceScalarIfOriginalWasTyped(String rawExpr, String resolved) {
        if (resolved == null || !isCoercibleShorthand(rawExpr)) {
            return resolved;
        }
        if (isBooleanLiteral(resolved)) {
            return Boolean.valueOf(resolved);
        }
        if (resolved.matches("-?\\d+")) {
            return coerceLong(resolved);
        }
        if (isFloatingPointLiteral(resolved)) {
            return coerceFiniteDouble(resolved);
        }
        return resolved;
    }

    private static boolean isCoercibleShorthand(String rawExpr) {
        if (rawExpr == null) {
            return false;
        }
        String trimmed = rawExpr.trim();
        return trimmed.startsWith("#(") && !EXPLICIT_STRING_CAST.matcher(trimmed).matches();
    }

    private static boolean isBooleanLiteral(String value) {
        return "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value);
    }

    private static boolean isFloatingPointLiteral(String value) {
        return value.matches("-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?")
                && (value.contains(".") || value.contains("e") || value.contains("E"));
    }

    private static Object coerceLong(String resolved) {
        try {
            return Long.parseLong(resolved);
        } catch (NumberFormatException _) {
            return resolved;
        }
    }

    private static Object coerceFiniteDouble(String resolved) {
        try {
            double parsed = Double.parseDouble(resolved);
            return Double.isFinite(parsed) ? parsed : resolved;
        } catch (NumberFormatException _) {
            return resolved;
        }
    }

    private static String expandEmbeddedEnvVariables(String input, Map<String, String> context) {
        Matcher matcher = EMBEDDED_ENV_PLACEHOLDER.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String resolved = ENV_PARSER.parse(matcher.group(), context);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(resolved));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
