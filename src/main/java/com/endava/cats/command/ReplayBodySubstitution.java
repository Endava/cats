package com.endava.cats.command;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.google.gson.JsonPrimitive;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.text.StringEscapeUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the value of a field in a recorded JSON, XML, form or multipart body without rewriting the rest of it.
 *
 * @param field    the name of the field, using {@code #} or {@code .} as the nesting separator, or blank for the whole body
 * @param oldValue the value to replace
 */
record ReplayBodySubstitution(String field, String oldValue) {
    private static final JsonFactory JSON = new JsonFactory();
    private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]*)");
    private static final Pattern XML_TOKEN = Pattern.compile(
            "<!--.*?-->|<!\\[CDATA\\[.*?]]>|<[?!].*?>|</[^>]*>|<(?<open>[^\\s/>]+)(?<attributes>[^>]*?)(?<empty>/?)>|(?<text>[^<]+)", Pattern.DOTALL);
    private static final Pattern XML_ATTRIBUTE = Pattern.compile("(?<name>[^\\s=]+)\\s*=\\s*([\"'])(?<value>.*?)\\2", Pattern.DOTALL);
    private static final Pattern MULTIPART_FIELD = Pattern.compile(
            "(?i)Content-Disposition:[^\\r\\n]*?;\\s*name=\"(?<name>[^\"]*)\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n(?<value>.*?)(?=\\r\\n--)", Pattern.DOTALL);

    /** A part of the body and the text which replaces it. */
    private record Edit(int start, int end, String text) {
    }

    String replace(String body, String replacement) {
        String content = body.strip();
        if (content.startsWith("<")) {
            return edit(body, allXmlEdits(body, WireText.isFlowVariable(replacement) ? replacement : StringEscapeUtils.escapeXml10(replacement)));
        }
        List<Edit> edits = jsonEdits(body, replacement);
        if (!edits.isEmpty() || Strings.CS.startsWithAny(content, "{", "[", "\"")) {
            return edit(body, edits);
        }
        return field.isEmpty() && content.equals(oldValue) ? body.replace(oldValue, replacement)
                : new WireText(field, oldValue).replacePairs(body, WireText.encode(replacement), false);
    }

    /** Multipart bodies are recorded as bytes, because the payload of the report only describes their files. */
    String replaceInMultipart(String encodedBody, String replacement) {
        if (StringUtils.isBlank(encodedBody) || field.isEmpty()) {
            return encodedBody;
        }
        // Latin-1 keeps every byte of the files unchanged
        String body = new String(Base64.getDecoder().decode(encodedBody), StandardCharsets.ISO_8859_1);
        String updated = edit(body, multipartEdits(body, asBytes(replacement)));
        return Base64.getEncoder().encodeToString(updated.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String asBytes(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    private static String edit(String body, List<Edit> edits) {
        StringBuilder edited = new StringBuilder(body);
        edits.reversed().forEach(edit -> edited.replace(edit.start(), edit.end(), edit.text()));
        return edited.toString();
    }

    private boolean isField(String path) {
        return WireText.fieldPath(field).equals(path);
    }

    private List<Edit> multipartEdits(String body, String replacement) {
        return MULTIPART_FIELD.matcher(body).results()
                .filter(part -> isField(WireText.fieldPath(part.group("name"))) && part.group("value").equals(asBytes(oldValue)))
                .map(part -> new Edit(part.start("value"), part.end("value"), replacement))
                .toList();
    }

    private List<Edit> jsonEdits(String body, String replacement) {
        List<Edit> edits = new ArrayList<>();
        try (JsonParser parser = JSON.createParser(body)) {
            while (parser.nextToken() != null) {
                if (parser.currentToken().isScalarValue() && oldValue.equals(parser.getText()) && isField(jsonPath(parser.getParsingContext()))) {
                    edits.add(new Edit(Math.toIntExact(parser.currentTokenLocation().getCharOffset()),
                            Math.toIntExact(parser.currentLocation().getCharOffset()), jsonValue(parser, replacement)));
                }
            }
        } catch (IOException _) {
            // The rest of a deliberately malformed body is kept as it is.
        }
        return edits;
    }

    /** Array positions are left out, because correlated fields are recorded without them. */
    private static String jsonPath(JsonStreamContext context) {
        Deque<String> names = new ArrayDeque<>();
        for (JsonStreamContext current = context; current != null; current = current.getParent()) {
            if (current.inObject() && current.getCurrentName() != null) {
                names.addFirst(current.getCurrentName());
            }
        }
        return WireText.fieldPath(String.join("#", names));
    }

    private static String jsonValue(JsonParser parser, String replacement) {
        return parser.currentToken().isNumeric() && (INTEGER.matcher(replacement).matches() || WireText.isFlowVariable(replacement))
                ? replacement : new JsonPrimitive(replacement).toString();
    }

    /** Contracts can give elements other names than the fields have, so a value which is only in one place is also replaced. */
    private List<Edit> allXmlEdits(String body, String replacement) {
        List<Edit> edits = xmlEdits(body, replacement, this::isField);
        if (!edits.isEmpty() || field.isEmpty()) {
            return edits;
        }
        List<Edit> sameValue = xmlEdits(body, replacement, _ -> true);
        return sameValue.size() == 1 ? sameValue : List.of();
    }

    private List<Edit> xmlEdits(String body, String replacement, Predicate<String> matchingField) {
        List<Edit> edits = new ArrayList<>();
        Deque<String> elements = new ArrayDeque<>();
        Matcher token = XML_TOKEN.matcher(body);
        while (token.find()) {
            if (token.group("open") != null) {
                elements.addLast(token.group("open"));
                edits.addAll(attributeEdits(elements, token, replacement, matchingField));
            }
            if (token.group("text") != null && matchingField.test(xmlPath(elements, null)) && isOldValue(token.group("text"))) {
                edits.add(new Edit(token.start("text"), token.end("text"), replacement));
            }
            if (token.group().startsWith("</") || "/".equals(token.group("empty"))) {
                elements.pollLast();
            }
        }
        return edits;
    }

    private List<Edit> attributeEdits(Deque<String> elements, Matcher token, String replacement, Predicate<String> matchingField) {
        int offset = token.start("attributes");
        return XML_ATTRIBUTE.matcher(token.group("attributes")).results()
                .filter(attribute -> matchingField.test(xmlPath(elements, attribute.group("name"))) && isOldValue(attribute.group("value")))
                .map(attribute -> new Edit(offset + attribute.start("value"), offset + attribute.end("value"), replacement)).toList();
    }

    private boolean isOldValue(String xmlText) {
        return oldValue.equals(StringEscapeUtils.unescapeXml(xmlText.strip()));
    }

    /** The root element has no field name, and the items of an array repeat the name of the array. */
    private static String xmlPath(Deque<String> elements, String attribute) {
        List<String> names = new ArrayList<>(elements.stream().skip(1).map(ReplayBodySubstitution::localName).toList());
        if (attribute != null) {
            names.add(localName(attribute));
        }
        for (int i = names.size() - 1; i > 0; i--) {
            if (names.get(i).equals(names.get(i - 1))) {
                names.remove(i);
            }
        }
        return WireText.fieldPath(String.join("#", names));
    }

    private static String localName(String name) {
        return name.substring(name.indexOf(':') + 1);
    }
}
