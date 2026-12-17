package com.endava.cats.model;

import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.XmlUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import org.apache.commons.lang3.StringUtils;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The field names and free-text values sent in a request. Error template mining uses it to mask request data
 * echoed back in error responses, which generic log parsers can only guess at.
 *
 * @param fieldNames        JSON keys (at any depth), query parameter and form field names
 * @param values            primitive JSON, query, form, path and targeted header values that are long enough to
 *                          identify reflected input
 * @param singleMutation    whether exactly one explicit request target was changed
 * @param mutatedFieldNames field/parameter names explicitly targeted by the fuzzer, used to prioritize masking over
 *                          incidental payload keys
 */
public record RequestVocabulary(Set<String> fieldNames, Set<String> values, Set<String> mutatedFieldNames, boolean singleMutation) {
    public static final RequestVocabulary EMPTY = new RequestVocabulary(Set.of(), Set.of(), Set.of());
    private static final int MAX_ENTRIES = 64;
    private static final int MAX_DEPTH = 16;
    private static final int MIN_VALUE_LENGTH = 3;
    private static final int MAX_VALUE_LENGTH = 4096;
    private static final Set<String> NON_IDENTIFYING_VALUES = Set.of("true", "false", "null");
    private static final Pattern FORM_BODY = Pattern.compile("[\\w.\\[\\]%-]+=[^&\\s]*(?:&[\\w.\\[\\]%-]+=[^&\\s]*)*+");
    private static final Pattern MUTATED_TARGET_PREFIX = Pattern.compile("^(?:body|query|path|header)\\.");

    public RequestVocabulary(Set<String> fieldNames, Set<String> values, Set<String> mutations) {
        this(fieldNames, values, mutations, mutations.size() == 1);
    }

    public RequestVocabulary(Set<String> fieldNames, Set<String> values) {
        this(fieldNames, values, Set.of());
    }

    /**
     * Builds the vocabulary of a request from its JSON or form payload, its query string and its path parameter values.
     *
     * @param payload      the request payload; payloads that are neither JSON nor form-urlencoded contribute nothing
     * @param url          the request URL
     * @param contractPath the contract path (e.g. {@code /pets/{id}}) used to locate path parameter values in the URL,
     *                     or {@code null} to ignore path parameters
     * @return the request vocabulary
     */
    public static RequestVocabulary from(String payload, String url, String contractPath) {
        return from(payload, url, contractPath, Set.of());
    }

    /**
     * Builds the vocabulary of a request including the field/parameter labels mutated by the fuzzer.
     *
     * @param payload       the request payload; payloads that are neither JSON nor form-urlencoded contribute nothing
     * @param url           the request URL
     * @param contractPath  the contract path (e.g. {@code /pets/{id}}), or {@code null} to ignore path parameters
     * @param mutatedFields compact target labels such as {@code body.name} or {@code query.status}
     * @return the request vocabulary
     */
    public static RequestVocabulary from(String payload, String url, String contractPath, Collection<String> mutatedFields) {
        JsonElement root = parseJson(payload);
        Set<String> mutatedNames = extractMutatedFieldNames(mutatedFields);
        String form = formPayload(payload, root);
        XmlEntries xml = xmlPayload(payload, root, form);
        Set<String> names = Stream.of(mutatedNames.stream(), queryParts(url, 0), names(root, 0), formParts(form, 0), xml.names().stream())
                .flatMap(Function.identity())
                .filter(StringUtils::isNotBlank).limit(MAX_ENTRIES).collect(Collectors.toUnmodifiableSet());
        Set<String> values = Stream.of(mutatedValues(root, mutatedNames, 0), pathParameterValues(url, contractPath), queryParts(url, 1),
                        values(root, 0), formParts(form, 1), xml.values().stream())
                .flatMap(Function.identity())
                .filter(RequestVocabulary::isIdentifyingValue)
                .limit(MAX_ENTRIES).collect(Collectors.toUnmodifiableSet());
        return new RequestVocabulary(names, values, mutatedNames, mutatedFields != null && mutatedFields.size() == 1);
    }

    /** Only targeted headers can contribute values. The vocabulary is transient, never part of a report. */
    public static RequestVocabulary fromRequest(CatsRequest request, String path, Collection<String> targets) {
        RequestVocabulary base = from(request.getPayload(), request.getUrl(), path, targets);
        if (request.getHeaders() == null || targets == null) {
            return base;
        }
        var names = targets.stream().filter(Objects::nonNull).filter(label -> label.startsWith("header."))
                .map(label -> label.substring("header.".length()).toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        if (names.isEmpty()) {
            return base;
        }
        Stream<String> headers = request.getHeaders().stream().filter(Objects::nonNull)
                .filter(header -> header.getKey() != null && names.contains(header.getKey().toLowerCase(Locale.ROOT)))
                .map(KeyValuePair::getValue).filter(Objects::nonNull).map(Object::toString)
                .filter(RequestVocabulary::isIdentifyingValue);
        var combined = Stream.concat(headers, base.values.stream().sorted()).limit(MAX_ENTRIES).collect(Collectors.toUnmodifiableSet());
        return new RequestVocabulary(base.fieldNames, combined, base.mutatedFieldNames, base.singleMutation);
    }

    private static Set<String> extractMutatedFieldNames(Collection<String> mutatedFields) {
        if (mutatedFields == null || mutatedFields.isEmpty()) {
            return Set.of();
        }
        return mutatedFields.stream()
                .filter(StringUtils::isNotBlank)
                .filter(label -> MUTATED_TARGET_PREFIX.matcher(label).find())
                .map(label -> MUTATED_TARGET_PREFIX.matcher(label).replaceFirst(""))
                .flatMap(RequestVocabulary::fieldAndLeaf)
                .filter(StringUtils::isNotBlank)
                .limit(MAX_ENTRIES)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static Stream<String> fieldAndLeaf(String field) {
        String normalized = field.replace('#', '.');
        String leaf = StringUtils.substringAfterLast(normalized, ".");
        return StringUtils.isBlank(leaf) ? Stream.of(normalized) : Stream.of(normalized, leaf);
    }

    /**
     * Aligns the contract path with the end of the URL path (the URL may carry a base path) and returns the URL
     * segments sitting at {@code {parameter}} positions.
     */
    private static Stream<String> pathParameterValues(String url, String contractPath) {
        String[] templateSegments = StringUtils.split(StringUtils.defaultString(contractPath), '/');
        String[] urlSegments = StringUtils.split(urlPath(url), '/');
        if (!StringUtils.contains(contractPath, '{')) {
            return Stream.empty();
        }
        int offset = pathOffset(templateSegments, urlSegments, StringUtils.contains(url, '?'));
        if (offset < 0) {
            return Stream.empty();
        }
        return IntStream.range(0, Math.min(templateSegments.length, urlSegments.length - offset))
                .filter(index -> templateSegments[index].startsWith("{"))
                .mapToObj(index -> urlSegments[offset + index])
                .flatMap(RequestVocabulary::pathValues);
    }

    // Routers may strip matrix parameters. Split before decoding so an encoded semicolon stays part of the value.
    private static Stream<String> pathValues(String segment) {
        String full = decodeQuietly(segment);
        int separator = segment.indexOf(';');
        return separator > 0 ? Stream.of(full, decodeQuietly(segment.substring(0, separator)).strip()) : Stream.of(full);
    }

    // A literal '?' in a fuzzed segment can truncate the path. Only trust a matching static prefix.
    private static int pathOffset(String[] template, String[] path, boolean hasQuery) {
        int offset = path.length - template.length;
        if (offset >= 0 && matchesPath(template, path, offset)) {
            return offset;
        }
        if (!hasQuery || template[0].startsWith("{")) {
            return -1;
        }
        return IntStream.range(Math.max(0, offset + 1), path.length)
                .filter(i -> matchesPath(template, path, i)).findFirst().orElse(-1);
    }

    private static boolean matchesPath(String[] template, String[] path, int offset) {
        return IntStream.range(0, path.length - offset)
                .allMatch(i -> template[i].startsWith("{") || template[i].equals(path[offset + i]));
    }

    private static String urlPath(String url) {
        String withoutQuery = StringUtils.substringBefore(StringUtils.defaultString(url), "?");
        return withoutQuery.contains("://")
                ? StringUtils.substringAfter(StringUtils.substringAfter(withoutQuery, "://"), "/")
                : withoutQuery;
    }

    private static JsonElement parseJson(String payload) {
        try {
            return JsonUtils.JSON_STRICT_PARSER.fromJson(payload, JsonElement.class);
        } catch (JsonParseException _) {
            return null;
        }
    }

    private static Stream<String> names(JsonElement element, int depth) {
        if (element == null || depth > MAX_DEPTH) {
            return Stream.empty();
        }
        if (element.isJsonObject()) {
            return element.getAsJsonObject().asMap().entrySet().stream()
                    .flatMap(entry -> Stream.concat(Stream.of(entry.getKey()), names(entry.getValue(), depth + 1)));
        }
        return children(element).flatMap(child -> names(child, depth + 1));
    }

    private static Stream<String> values(JsonElement element, int depth) {
        if (element == null || depth > MAX_DEPTH) {
            return Stream.empty();
        }
        if (element.isJsonPrimitive()) {
            return Stream.of(element.getAsString());
        }
        return children(element).flatMap(child -> values(child, depth + 1));
    }

    // Wide payloads must not push the values a fuzzer changed past the entry cap.
    private static Stream<String> mutatedValues(JsonElement element, Set<String> mutatedNames, int depth) {
        if (element == null || mutatedNames.isEmpty() || depth > MAX_DEPTH) {
            return Stream.empty();
        }
        if (element.isJsonObject()) {
            return element.getAsJsonObject().asMap().entrySet().stream().flatMap(entry -> mutatedNames.contains(entry.getKey())
                    ? values(entry.getValue(), depth + 1) : mutatedValues(entry.getValue(), mutatedNames, depth + 1));
        }
        return children(element).flatMap(child -> mutatedValues(child, mutatedNames, depth + 1));
    }

    private static Stream<JsonElement> children(JsonElement element) {
        if (element.isJsonObject()) {
            return element.getAsJsonObject().asMap().values().stream();
        }
        return element.isJsonArray() ? element.getAsJsonArray().asList().stream() : Stream.empty();
    }

    /**
     * Returns the payload when it is an {@code application/x-www-form-urlencoded} body ({@code a=1&b=x%20y}), whose
     * fields servers echo back just like query parameters.
     */
    private static String formPayload(String payload, JsonElement root) {
        return root == null && payload != null && FORM_BODY.matcher(payload.strip()).matches() ? payload.strip() : "";
    }

    private static Stream<String> queryParts(String url, int partIndex) {
        return formParts(StringUtils.substringAfter(StringUtils.defaultString(url), "?"), partIndex);
    }

    private static Stream<String> formParts(String query, int partIndex) {
        return Arrays.stream(StringUtils.split(query, '&'))
                .map(pair -> StringUtils.split(pair, "=", 2))
                .filter(parts -> parts.length > partIndex)
                .map(parts -> parts[partIndex])
                .map(RequestVocabulary::decodeQuietly);
    }

    private static String decodeQuietly(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            return value;
        }
    }

    private record XmlEntries(List<String> names, List<String> values) {
        static final XmlEntries EMPTY = new XmlEntries(List.of(), List.of());
    }

    private static XmlEntries xmlPayload(String payload, JsonElement root, String form) {
        if (root != null || !form.isEmpty() || !XmlUtils.isParsableXml(payload)) {
            return XmlEntries.EMPTY;
        }
        try {
            XMLStreamReader reader = XmlUtils.safeReader(payload);
            try {
                return readXmlEntries(reader);
            } finally {
                reader.close();
            }
        } catch (XMLStreamException | IllegalArgumentException | MissingResourceException _) {
            return XmlEntries.EMPTY;
        }
    }

    private static XmlEntries readXmlEntries(XMLStreamReader reader) throws XMLStreamException {
        List<String> names = new ArrayList<>();
        List<String> values = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        while (reader.hasNext() && names.size() < MAX_ENTRIES && values.size() < MAX_ENTRIES) {
            switch (reader.next()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    names.add(reader.getLocalName());
                    text.setLength(0);
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> text.append(reader.getText());
                case XMLStreamConstants.END_ELEMENT -> addValue(values, text);
                default -> { /* Ignore comments and processing instructions. */ }
            }
        }
        return new XmlEntries(List.copyOf(names), List.copyOf(values));
    }

    private static void addValue(List<String> values, StringBuilder text) {
        String value = text.toString().strip();
        if (!value.isEmpty()) {
            values.add(value);
        }
        text.setLength(0);
    }

    private static boolean isIdentifyingValue(String value) {
        return value.length() <= MAX_VALUE_LENGTH && value.strip().length() >= MIN_VALUE_LENGTH
                && !NON_IDENTIFYING_VALUES.contains(value.strip());
    }
}
