package com.endava.cats.io;

import com.endava.cats.util.JsonUtils;
import org.apache.commons.text.StringEscapeUtils;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Escapes literal whitespace in refData field names before they reach the shared JSONPath helpers. */
final class RefDataPath {
    static final Pattern ARRAY_SELECTOR = Pattern.compile("\\[(?:\\d+|\\*)]");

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
        int suffixStart = arraySuffixStart(segment);
        return suffixStart < segment.length()
                ? quoteKey(segment.substring(0, suffixStart)) + segment.substring(suffixStart)
                : quoteKey(segment);
    }

    private static int arraySuffixStart(String segment) {
        int pos = segment.length();
        while (pos >= 3 && segment.charAt(pos - 1) == ']') {
            int open = findMatchingSelectorStart(segment, pos - 2);
            if (open < 0) {
                break;
            }
            pos = open;
        }
        return pos;
    }

    private static int findMatchingSelectorStart(String segment, int lastContentIndex) {
        if (segment.charAt(lastContentIndex) == '*') {
            return lastContentIndex > 0 && segment.charAt(lastContentIndex - 1) == '[' ? lastContentIndex - 1 : -1;
        }
        int cursor = lastContentIndex;
        while (cursor >= 0 && isAsciiDigit(segment.charAt(cursor))) {
            cursor--;
        }
        return cursor < lastContentIndex && cursor >= 0 && segment.charAt(cursor) == '[' ? cursor : -1;
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static String quoteKey(String key) {
        String encoded = StringEscapeUtils.escapeJson(key).replace(" ", "\\u0020");
        return "[\"" + encoded + "\"]";
    }
}
