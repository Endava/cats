package com.endava.cats.util;

import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A segment of a contract path, which can have text around its parameters, such as {@code {orderId}:cancel} or {@code {from}-{to}}.
 *
 * @param template the segment as declared by the contract
 */
public record PathSegment(String template) {
    private static final Pattern PARAMETER = Pattern.compile("\\{([^{}]+)}");

    /**
     * Reads the values of the parameters from a segment of a request path.
     *
     * @param segment the segment sent to the API
     * @return the values by parameter name, or empty when the segment does not match the template
     */
    public Optional<Map<String, String>> match(String segment) {
        Matcher matcher = compile(_ -> "(.+?)").matcher(segment);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        List<String> names = parameters();
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            values.put(names.get(i), matcher.group(i + 1));
        }
        return Optional.of(values);
    }

    /**
     * Replaces the value of a parameter, keeping the text around it.
     *
     * @param segment     the segment sent to the API
     * @param parameter   the name of the parameter
     * @param replaced    accepts the current value of the parameter when it has to be replaced
     * @param replacement the new value
     * @return the changed segment, or the same one when it does not have the parameter or its value is not accepted
     */
    public String replace(String segment, String parameter, Predicate<String> replaced, String replacement) {
        if (!parameters().contains(parameter)) {
            return segment;
        }
        Matcher value = compile(name -> name.equals(parameter) ? "(?<value>.+)" : ".+?").matcher(segment);
        return value.matches() && replaced.test(value.group("value"))
                ? segment.substring(0, value.start("value")) + replacement + segment.substring(value.end("value")) : segment;
    }

    /**
     * Counts the characters outside parameters. Templates with more of them are more specific.
     *
     * @return the number of characters which have to be the same in all requests
     */
    public int literalLength() {
        return PARAMETER.matcher(template).replaceAll("").length();
    }

    private List<String> parameters() {
        return PARAMETER.matcher(template).results().map(parameter -> parameter.group(1)).toList();
    }

    private Pattern compile(UnaryOperator<String> parameterExpression) {
        StringBuilder regex = new StringBuilder();
        Matcher parameter = PARAMETER.matcher(template);
        int copied = 0;
        while (parameter.find()) {
            regex.append(literal(template.substring(copied, parameter.start()))).append(parameterExpression.apply(parameter.group(1)));
            copied = parameter.end();
        }
        return Pattern.compile(regex.append(literal(template.substring(copied))).toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    }

    private static String literal(String text) {
        return StringUtils.isEmpty(text) ? "" : Pattern.quote(text);
    }
}
