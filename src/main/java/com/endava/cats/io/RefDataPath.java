package com.endava.cats.io;

import com.endava.cats.util.JsonUtils;
import org.apache.commons.text.StringEscapeUtils;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Escapes literal whitespace in refData field names before they reach the shared JSONPath helpers. */
final class RefDataPath {
    static final Pattern ARRAY_SELECTOR = Pattern.compile("\\[(?:\\d+|\\*)]");
    private static final Pattern ARRAY_SUFFIX = Pattern.compile("(?:\\[(?:\\d+|\\*)])+$");

    private RefDataPath() {
    }

    static String selector(Object root, String field) {
        String path = root instanceof List<?> ? "$[*]" : "$";
        if (startsWithArraySelector(field)) {
            path = "$" + field;
        } else if (!field.isEmpty()) {
            path += "#" + field;
        }
        return JsonUtils.sanitizeToJsonPath(escapeWhitespaceKeys(path));
    }

    static boolean startsWithArraySelector(String field) {
        return ARRAY_SELECTOR.matcher(field).lookingAt();
    }

    static String escapeWhitespaceKeys(String path) {
        if (path.chars().noneMatch(Character::isWhitespace)) {
            return path;
        }
        return Arrays.stream(path.split("#", -1)).map(RefDataPath::escapeSegment).collect(Collectors.joining("#"));
    }

    private static String escapeSegment(String segment) {
        if (segment.chars().noneMatch(Character::isWhitespace)) {
            return segment;
        }
        Matcher suffix = ARRAY_SUFFIX.matcher(segment);
        return suffix.find() ? quoteKey(segment.substring(0, suffix.start())) + suffix.group() : quoteKey(segment);
    }

    private static String quoteKey(String key) {
        String encoded = StringEscapeUtils.escapeJson(key).replace(" ", "\\u0020");
        return "[\"" + encoded + "\"]";
    }
}
