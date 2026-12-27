package com.endava.cats.command;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.KeyValuePair;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replaces only the recorded request coordinate, preserving the original wire representation elsewhere. */
record ReplaySubstitution(RequestTarget target, String oldValue, String contractPath) {
    private static final Pattern ORIGIN = Pattern.compile("^(?:https?:)?//[^/?#]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATH_PARAMETER = Pattern.compile("\\{([^{}]+)}");

    void apply(CatsRequest request, String value) {
        String encoded = WireText.encode(value);
        request.setUrl(url(request.getUrl(), encoded));
        request.setRawRequestTarget(url(request.getRawRequestTarget(), encoded));
        request.setHeaders(headers(request.getHeaders(), value));
        request.setPayload(payload(request.getPayload(), value));
        request.setEncodedBody(body().map(body -> body.replaceInMultipart(request.getEncodedBody(), value)).orElse(request.getEncodedBody()));
    }

    String url(String url, String replacement) {
        if (StringUtils.isBlank(url)) {
            return url;
        }
        Matcher origin = ORIGIN.matcher(url);
        int start = origin.find() ? origin.end() : 0;
        int end = StringUtils.indexOfAny(url, '?', '#');
        end = end < 0 ? url.length() : end;
        String path = url.substring(start, end);
        String suffix = url.substring(end);
        return switch (target.location()) {
            case PATH -> url.substring(0, start) + replacePath(path, replacement) + suffix;
            case QUERY -> url.substring(0, end) + replaceQuery(suffix, replacement);
            default -> url;
        };
    }

    private String replacePath(String path, String replacement) {
        if (StringUtils.isBlank(contractPath)) {
            return path;
        }
        String[] template = StringUtils.stripEnd(contractPath, "/").split("/", -1);
        String[] segments = StringUtils.stripEnd(path, "/").split("/", -1);
        int offset = segments.length - template.length;
        for (int i = Math.max(0, -offset); i < template.length; i++) {
            segments[i + offset] = replaceSegment(template[i], segments[i + offset], replacement);
        }
        return String.join("/", segments) + path.substring(StringUtils.stripEnd(path, "/").length());
    }

    /**
     * A segment can have text around its parameters, such as {@code {orderId}:cancel} or {@code {from}-{to}}.
     */
    private String replaceSegment(String template, String segment, String replacement) {
        if (!template.contains("{" + target.name() + "}")) {
            return segment;
        }
        Matcher value = segmentPattern(template).matcher(segment);
        return value.matches() && WireText.decodePath(value.group("value")).equals(oldValue)
                ? segment.substring(0, value.start("value")) + replacement + segment.substring(value.end("value")) : segment;
    }

    private Pattern segmentPattern(String template) {
        StringBuilder regex = new StringBuilder();
        Matcher parameter = PATH_PARAMETER.matcher(template);
        int copied = 0;
        while (parameter.find()) {
            regex.append(Pattern.quote(template.substring(copied, parameter.start())))
                    .append(parameter.group(1).equals(target.name()) ? "(?<value>.+)" : ".+?");
            copied = parameter.end();
        }
        return Pattern.compile(regex.append(Pattern.quote(template.substring(copied))).toString());
    }

    private String replaceQuery(String suffix, String replacement) {
        String query = StringUtils.substringBefore(suffix, "#");
        return query.isEmpty() ? suffix
                : "?" + new WireText(target.name(), oldValue).replacePairs(query.substring(1), replacement, true) + suffix.substring(query.length());
    }

    private List<KeyValuePair<String, Object>> headers(List<KeyValuePair<String, Object>> headers, String value) {
        if (target.location() != RequestTarget.Location.HEADER || headers == null) {
            return headers;
        }
        return headers.stream().map(header -> header.getKey().equalsIgnoreCase(target.name()) && oldValue.equals(String.valueOf(header.getValue()))
                ? new KeyValuePair<String, Object>(header.getKey(), value) : header).toList();
    }

    String payload(String payload, String replacement) {
        return StringUtils.isBlank(payload) ? payload : body().map(body -> body.replace(payload, replacement)).orElse(payload);
    }

    /** A path ID may also be mirrored in the body under its parameter name. */
    private java.util.Optional<ReplayBodySubstitution> body() {
        return switch (target.location()) {
            case BODY, PATH -> java.util.Optional.of(new ReplayBodySubstitution(target.name(), oldValue));
            case REQUEST_BODY -> java.util.Optional.of(new ReplayBodySubstitution("", oldValue));
            default -> java.util.Optional.empty();
        };
    }
}
