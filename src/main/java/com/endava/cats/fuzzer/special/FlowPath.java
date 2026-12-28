package com.endava.cats.fuzzer.special;

import com.endava.cats.util.PathSegment;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The path of a flow step or of an operation, which can have expressions such as {@code ${orderId?}} or {@code #(replace('a/b', '/', '-'))}.
 *
 * @param path  the text before the query
 * @param query the text after the first {@code ?}, or an empty text
 */
record FlowPath(String path, String query) {
    private static final Pattern EXPRESSION = Pattern.compile("\\$|#\\(|T\\(");
    private static final Pattern QUERY_PLACEHOLDER = Pattern.compile("[^=]*=\\{[^{}]+}");

    static FlowPath of(String target) {
        List<String> parts = splitOutsideExpressions(StringUtils.defaultString(target), '?', 2);
        return new FlowPath(parts.getFirst(), parts.size() > 1 ? parts.getLast() : "");
    }

    static boolean hasExpression(String text) {
        return EXPRESSION.matcher(text).find();
    }

    List<String> segments() {
        return splitOutsideExpressions(StringUtils.strip(path, "/"), '/', Integer.MAX_VALUE);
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
        return contractPath.fixedQueryValues().stream().allMatch(pair -> queryValues().contains(pair)
                || queryValues().stream().anyMatch(own -> hasExpression(own) && nameOf(own).equals(nameOf(pair))));
    }

    int queryNamesInCommonWith(FlowPath contractPath) {
        List<String> names = queryValues().stream().map(FlowPath::nameOf).toList();
        return (int) contractPath.queryValues().stream().map(FlowPath::nameOf).filter(names::contains).count();
    }

    String withSegments(List<String> segments) {
        return "/" + String.join("/", segments) + (query.isEmpty() ? "" : "?" + query);
    }

    private static String nameOf(String queryValue) {
        return StringUtils.substringBefore(queryValue, "=");
    }

    private static List<String> splitOutsideExpressions(String text, char separator, int limit) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length() && parts.size() < limit - 1; i++) {
            char current = text.charAt(i);
            if (current == '(' || current == '{') {
                depth++;
            } else if ((current == ')' || current == '}') && depth > 0) {
                depth--;
            } else if (current == separator && depth == 0) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(text.substring(start));
        return parts;
    }
}
