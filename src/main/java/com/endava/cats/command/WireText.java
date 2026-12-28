package com.endava.cats.command;

import org.apache.commons.lang3.StringUtils;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Replaces a value in the {@code name=value} pairs of query strings and form bodies, however the name of the field is written.
 *
 * @param field    the name of the field, using {@code #} or {@code .} as the nesting separator
 * @param oldValue the decoded value to replace
 */
record WireText(String field, String oldValue) {
    private static final Pattern LIST_SEPARATOR = Pattern.compile("(?i)[,|+]|%2C|%7C|%20");
    private static final Pattern ARRAY_INDEX = Pattern.compile("\\[(?:\\d*|\\*)]");

    /**
     * Encodes a value for a URL or a form body. Variables of exported flows are kept, because they are resolved later.
     */
    static String encode(String value) {
        return isFlowVariable(value) ? value : URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static boolean isFlowVariable(String value) {
        return value.startsWith("${");
    }

    static String decodePath(String text) {
        return decode(text.replace("+", "%2B"));
    }

    /**
     * Writes the path of a field the same way for {@code items[0][id]}, {@code items[*].id} and {@code items#id}.
     */
    static String fieldPath(String name) {
        return StringUtils.strip(ARRAY_INDEX.matcher(name).replaceAll("").replace('[', '#').replace("]", "").replace('.', '#'), "#");
    }

    /**
     * @param pairs           the pairs, separated by {@code &}
     * @param replacement     the encoded value to write
     * @param explodedObjects whether the properties of an object can be sent as separate pairs
     * @return the pairs, with the value replaced where it belongs to the field
     */
    String replacePairs(String pairs, String replacement, boolean explodedObjects) {
        return Arrays.stream(pairs.split("&", -1)).map(pair -> replacePair(pair, replacement, explodedObjects)).collect(Collectors.joining("&"));
    }

    private String replacePair(String pair, String replacement, boolean explodedObjects) {
        int separator = pair.indexOf('=');
        if (explodedObjects && separator > 0 && isObjectWithField(decode(pair.substring(0, separator)))) {
            return pair.substring(0, separator + 1) + replaceProperty(pair.substring(separator + 1), replacement);
        }
        if (separator < 0 || !isField(fieldPath(decode(pair.substring(0, separator))), explodedObjects)) {
            return pair;
        }
        return pair.substring(0, separator + 1) + replaceValue(pair.substring(separator + 1), replacement);
    }

    /** Query objects can be sent as separate parameters which only have the name of the property. */
    private boolean isField(String name, boolean explodedObjects) {
        String path = fieldPath(field);
        return name.equals(path) || (explodedObjects && name.equals(StringUtils.substringAfterLast(path, "#")));
    }

    private boolean isObjectWithField(String name) {
        return fieldPath(field).contains("#") && name.equals(StringUtils.substringBeforeLast(fieldPath(field), "#"));
    }

    /** Query objects can also be sent as a list with the name of each property followed by its value. */
    private String replaceProperty(String value, String replacement) {
        String property = StringUtils.substringAfterLast(fieldPath(field), "#");
        String[] parts = LIST_SEPARATOR.splitWithDelimiters(value, -1);
        for (int i = 2; i < parts.length; i += 4) {
            if (decode(parts[i - 2]).equals(property) && decode(parts[i]).equals(oldValue)) {
                parts[i] = replacement;
            }
        }
        return String.join("", parts);
    }

    private String replaceValue(String value, String replacement) {
        if (decode(value).equals(oldValue)) {
            return replacement;
        }
        return Arrays.stream(LIST_SEPARATOR.splitWithDelimiters(value, -1))
                .map(part -> decode(part).equals(oldValue) ? replacement : part).collect(Collectors.joining());
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            // fuzzed values can contain invalid escape sequences
            return text;
        }
    }
}
