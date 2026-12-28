package com.endava.cats.fuzzer.special;

import com.endava.cats.util.PathSegment;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The path of a flow step or of an operation, which can have expressions such as {@code ${orderId?}} or {@code #(replace('a/b', '/', '-'))}.
 *
 * @param path  the text before the query
 * @param query the text after the first {@code ?}, or an empty text
 */
record FlowPath(String path, String query) {
    private static final Pattern EXPRESSION = Pattern.compile("\\$|#\\(|T\\(");
    private static final List<String> EXPRESSION_STARTS = List.of("${", "#(", "T(");
    private static final Pattern QUERY_PLACEHOLDER = Pattern.compile("[^=]*=\\{[^{}]+}");

    static FlowPath of(String target) {
        List<String> parts = splitOutsideExpressions(StringUtils.defaultString(target), '?', 2);
        return new FlowPath(parts.getFirst(), parts.size() > 1 ? parts.getLast() : "");
    }

    /** Query parameters can be part of the path, or of the {@code query:} map of a step. */
    FlowPath withQuery(Map<String, Object> parameters) {
        Stream<String> pairs = parameters.entrySet().stream().map(parameter -> parameter.getKey() + "=" + parameter.getValue());
        return new FlowPath(path, Stream.concat(queryValues().stream(), pairs).collect(Collectors.joining("&")));
    }

    static boolean hasExpression(String text) {
        return EXPRESSION.matcher(text).find();
    }

    /** Names such as {@code $filter} are plain text, although {@code $prev} is an expression in other places. */
    static boolean hasNameExpression(String queryValue) {
        return EXPRESSION_STARTS.stream().anyMatch(nameOf(queryValue)::contains);
    }

    /** Text such as {@code ${basePath}} can have an empty value, while {@code v-${version}} always has some text. */
    static boolean canBeEmpty(String segment) {
        return hasExpression(segment) && replaceExpressions(segment, _ -> "").isEmpty();
    }

    List<String> segments() {
        return splitOutsideExpressions(StringUtils.strip(path, "/"), '/', Integer.MAX_VALUE);
    }

    /** Values of expressions, such as {@code api/v1} or {@code /orders/7}, can have several segments. */
    static List<String> splitValues(List<String> values) {
        return new FlowPath(String.join("/", values), "").segments();
    }

    List<PathSegment> templateSegments() {
        return Arrays.stream(StringUtils.strip(path, "/").split("/", -1)).map(PathSegment::new).toList();
    }

    /** Paths can only differ by the fixed values of their query, such as {@code /files?op=LIST} and {@code /files?op=READ}. */
    List<String> fixedQueryValues() {
        return queryValues().stream().filter(pair -> pair.contains("=") && !isPlaceholder(pair)).toList();
    }

    List<String> queryValues() {
        return query.isBlank() ? List.of() : List.of(query.split("&", -1));
    }

    private static boolean isPlaceholder(String queryValue) {
        return QUERY_PLACEHOLDER.matcher(queryValue).matches();
    }

    boolean hasFixedQueryValuesOf(FlowPath contractPath) {
        return contractPath.fixedQueryValues().stream().allMatch(pair -> queryValues().stream()
                .anyMatch(own -> own.equals(pair) || hasNameExpression(own) || (hasExpression(own) && nameOf(own).equals(nameOf(pair)))));
    }

    int queryNamesInCommonWith(FlowPath contractPath) {
        List<String> names = queryValues().stream().map(FlowPath::nameOf).toList();
        return (int) contractPath.queryValues().stream().map(FlowPath::nameOf).filter(names::contains).count();
    }

    static String nameOf(String queryValue) {
        return StringUtils.substringBefore(queryValue, "=");
    }

    /**
     * Replaces each expression of a text on its own.
     *
     * @param text     a text such as {@code ${id}.json}
     * @param replacer receives each expression
     * @return the text with the replaced expressions
     */
    static String replaceExpressions(String text, UnaryOperator<String> replacer) {
        StringBuilder result = new StringBuilder();
        int position = 0;
        while (position < text.length()) {
            int end = expressionEnd(text, position);
            result.append(end > 0 ? replacer.apply(text.substring(position, end)) : text.charAt(position));
            position = Math.max(position + 1, end);
        }
        return result.toString();
    }

    private static List<String> splitOutsideExpressions(String text, char separator, int limit) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        int position = 0;
        while (position < text.length() && parts.size() < limit - 1) {
            if (text.charAt(position) == separator) {
                parts.add(text.substring(start, position));
                start = position + 1;
            }
            position = Math.max(position + 1, expressionEnd(text, position));
        }
        parts.add(text.substring(start));
        return parts;
    }

    /** Brackets which are not closed, or do not belong to an expression, are plain text. */
    private static int expressionEnd(String text, int start) {
        if (EXPRESSION_STARTS.stream().noneMatch(expression -> text.startsWith(expression, start))) {
            return -1;
        }
        int depth = 0;
        boolean quoted = false;
        for (int i = start + 1; i < text.length(); i++) {
            char current = text.charAt(i);
            quoted ^= current == '\'';
            if (!quoted && (current == '(' || current == '{')) {
                depth++;
            } else if (!quoted && (current == ')' || current == '}') && --depth == 0) {
                return i + 1;
            }
        }
        return -1;
    }
}
