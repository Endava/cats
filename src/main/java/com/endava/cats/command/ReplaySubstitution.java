package com.endava.cats.command;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.RequestTarget;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replaces only the recorded request coordinate, preserving the original wire representation elsewhere. */
record ReplaySubstitution(RequestTarget target, String oldValue, String contractPath) {
    private static final JsonFactory JSON = new JsonFactory();
    private static final Pattern ORIGIN = Pattern.compile("^(?:https?:)?//[^/?#]*", Pattern.CASE_INSENSITIVE);

    void apply(CatsRequest request, String value) {
        String encoded = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
        request.setUrl(url(request.getUrl(), encoded));
        request.setRawRequestTarget(url(request.getRawRequestTarget(), encoded));
        request.setPayload(payload(request.getPayload(), value));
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
        String parameter = "{" + target.name() + "}";
        for (int i = 0; i < template.length; i++) {
            if (i + offset >= 0 && template[i].equals(parameter) && segments[i + offset].equals(oldValue)) {
                segments[i + offset] = replacement;
            }
        }
        return String.join("/", segments) + path.substring(StringUtils.stripEnd(path, "/").length());
    }

    private String replaceQuery(String suffix, String replacement) {
        String query = StringUtils.substringBefore(suffix, "#");
        if (query.isEmpty()) {
            return suffix;
        }
        String pair = target.name() + "=" + oldValue;
        String[] parts = query.substring(1).split("&", -1);
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].equals(pair)) {
                parts[i] = target.name() + "=" + replacement;
            }
        }
        return "?" + String.join("&", parts) + suffix.substring(query.length());
    }

    String payload(String payload, String replacement) {
        if (StringUtils.isBlank(payload) || (target.location() != RequestTarget.Location.BODY
                && target.location() != RequestTarget.Location.PATH)) {
            return payload;
        }
        // A path ID may also be mirrored in the body under its parameter name.
        String pointer = "/" + target.name().replace('#', '/').replace('.', '/').replace('[', '/').replace("]", "");
        try (JsonParser parser = JSON.createParser(payload)) {
            while (parser.nextToken() != null) {
                if (parser.currentToken().isScalarValue() && parser.getParsingContext().pathAsPointer().toString().equals(pointer)
                        && oldValue.equals(parser.getText())) {
                    return replaceToken(payload, parser, replacement);
                }
            }
        } catch (IOException _) {
            // Leave non-JSON and deliberately malformed payloads untouched.
        }
        return payload;
    }

    private static String replaceToken(String payload, JsonParser parser, String replacement) {
        int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
        int end = Math.toIntExact(parser.currentLocation().getCharOffset());
        String value = parser.currentToken().isNumeric() && (replacement.matches("-?(0|[1-9][0-9]*)") || replacement.startsWith("${"))
                ? replacement : new JsonPrimitive(replacement).toString();
        return payload.substring(0, start) + value + payload.substring(end);
    }
}
