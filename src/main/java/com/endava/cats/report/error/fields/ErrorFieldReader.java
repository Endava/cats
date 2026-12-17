package com.endava.cats.report.error.fields;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Reads the error type and the messages of a JSON error object, by the roles of its fields
 * ({@link ErrorFieldRoles}). The messages come from the first of these that has any:
 * <ol>
 *     <li>a code array and a message array of the same size, zipped ({@code codes[i]: descriptions[i]});</li>
 *     <li>the structured messages of the common frameworks: string arrays, arrays of objects with a message and a
 *     location, and maps of field to messages ({@code errors}, {@code messages}, {@code detail}...);</li>
 *     <li>a map of field to messages that is the whole body (Django REST framework);</li>
 *     <li>every distinct message-role field: strings, arrays, and objects, which contribute their own message and
 *     location.</li>
 * </ol>
 * Every message is rendered as {@code location: message}, or as {@code code: message} for an item that has a code
 * and no location.
 */
public final class ErrorFieldReader {
    private static final List<String> STRUCTURED_KEYS = List.of("errors", "messages", "message", "detail", "details",
            "violations", "fieldErrors", "causes", "invalid-params", "invalidParams", "validationErrors");
    private static final List<String> ITEM_MESSAGE_KEYS = List.of("msg", "message", "defaultMessage", "detail", "description",
            "reason", "title", "code");
    private static final List<String> ITEM_LOCATION_KEYS = List.of("loc", "field", "path", "property", "propertyPath",
            "param", "parameter", "pointer", "location");
    private static final Pattern POINTER_PREFIX = Pattern.compile("^#?/*");
    private static final Pattern CHARACTER_AT_OFFSET = Pattern.compile(
            "(['\"`])(.)\\1(\\h+\\p{L}{1,16}\\h+(?:(?i:position|index|offset)\\h+)?(\\d{1,6})\\b)");
    private static final Set<String> TIMING_KEYS = Set.of("time", "took", "duration", "durationMs",
            "duration_ms", "elapsed", "elapsedMs", "elapsed_ms", "latency", "latencyMs", "latency_ms",
            "processingTimeMs", "processing_time_ms", "executionTime", "execution_time");
    private static final Set<String> VOLATILE_METADATA_KEYS = Set.of("timestamp", "requestid", "traceid", "correlationid",
            "spanid", "nonce", "hostname", "host", "pod", "podname", "servernode", "instanceid");
    public static final int MAX_MESSAGES = 20;

    private final ErrorFieldRoles roles;

    public ErrorFieldReader(ErrorFieldRoles roles) {
        this.roles = roles;
    }

    @SafeVarargs
    public static List<String> firstNonEmpty(Supplier<List<String>>... candidates) {
        return Stream.of(candidates).map(Supplier::get).filter(messages -> !messages.isEmpty()).findFirst().orElse(List.of());
    }

    public ErrorTypeFields.ErrorType type(JsonObject obj) {
        return ErrorTypeFields.choose(obj, roles);
    }

    public List<String> messages(JsonObject obj) {
        return firstNonEmpty(() -> parallelMessages(obj), () -> structuredMessages(obj), () -> fieldMapMessages(obj),
                () -> roleMessages(obj));
    }

    /**
     * An object without any known error field is described by its leaves in document order
     * ({@code msg: Bad credentials; status: BAD_REQUEST}), so its values are masked like message text instead of as
     * quoted JSON strings. Fields the contract declares variable are left out.
     */
    public String leaves(JsonObject obj) {
        return leaves("", obj).limit(MAX_MESSAGES).collect(Collectors.joining("; "));
    }

    private Stream<String> leaves(String path, JsonElement element) {
        if (element.isJsonObject()) {
            return objectLeaves(path, element.getAsJsonObject());
        }
        if (element.isJsonArray()) {
            return element.getAsJsonArray().asList().stream().flatMap(item -> leaves(path + "[]", item));
        }
        return Stream.of(path + ": " + (element.isJsonNull() ? "null" : element.getAsString()));
    }

    private Stream<String> objectLeaves(String path, JsonObject obj) {
        List<Map.Entry<String, JsonElement>> nonVariable = obj.entrySet().stream()
                .filter(entry -> !roles.has(entry.getKey(), ErrorFieldRole.VARIABLE))
                .filter(entry -> !path.isEmpty() || !isTiming(entry, obj))
                .toList();
        List<Map.Entry<String, JsonElement>> filtered = nonVariable.stream()
                .filter(entry -> !isVolatileMetadata(entry, nonVariable.size()))
                .toList();
        List<Map.Entry<String, JsonElement>> selected = filtered.isEmpty() ? nonVariable : filtered;
        return selected.stream()
                .flatMap(entry -> leaves(path.isEmpty() ? entry.getKey() : path + "." + entry.getKey(), entry.getValue()));
    }

    private boolean isTiming(Map.Entry<String, JsonElement> entry, JsonObject root) {
        return root.size() > 1 && TIMING_KEYS.contains(entry.getKey()) && entry.getValue().isJsonPrimitive()
                && entry.getValue().getAsJsonPrimitive().isNumber() && roles.roleOf(entry.getKey()).isEmpty();
    }

    private boolean isVolatileMetadata(Map.Entry<String, JsonElement> entry, int siblingCount) {
        return siblingCount > 1 && entry.getValue().isJsonPrimitive() && roles.roleOf(entry.getKey()).isEmpty()
                && VOLATILE_METADATA_KEYS.contains(normalizedKey(entry.getKey()));
    }

    private static String normalizedKey(String key) {
        return key.replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
    }

    private List<String> parallelMessages(JsonObject obj) {
        List<String> codes = primitiveArray(obj, ErrorFieldRole.TYPE);
        List<String> texts = primitiveArray(obj, ErrorFieldRole.MESSAGE);
        if (codes.isEmpty() || codes.size() != texts.size()) {
            return List.of();
        }
        return IntStream.range(0, codes.size()).mapToObj(index -> codes.get(index) + ": " + texts.get(index)).limit(MAX_MESSAGES).toList();
    }

    private List<String> primitiveArray(JsonObject obj, ErrorFieldRole role) {
        return obj.entrySet().stream().filter(entry -> roles.has(entry.getKey(), role)).map(Map.Entry::getValue)
                .filter(JsonElement::isJsonArray).map(value -> primitives(value.getAsJsonArray()))
                .filter(values -> !values.isEmpty()).findFirst().orElse(List.of());
    }

    private static List<String> primitives(JsonArray array) {
        boolean allPrimitives = array.asList().stream().allMatch(JsonElement::isJsonPrimitive);
        return allPrimitives ? array.asList().stream().map(JsonElement::getAsString).filter(StringUtils::isNotBlank).toList() : List.of();
    }

    private List<String> structuredMessages(JsonObject obj) {
        return STRUCTURED_KEYS.stream()
                .filter(key -> !roles.has(key, ErrorFieldRole.VARIABLE))
                .map(obj::get).map(this::structuredMessages)
                .filter(messages -> !messages.isEmpty()).findFirst().orElse(List.of());
    }

    private List<String> structuredMessages(JsonElement value) {
        if (value != null && value.isJsonArray()) {
            return arrayMessages(value.getAsJsonArray());
        }
        return value != null && value.isJsonObject() ? fieldMapMessages(value.getAsJsonObject()) : List.of();
    }

    public List<String> arrayMessages(JsonArray array) {
        return array.asList().stream().map(this::itemMessage).filter(StringUtils::isNotBlank).limit(MAX_MESSAGES).toList();
    }

    private List<String> roleMessages(JsonObject obj) {
        return obj.entrySet().stream().filter(entry -> roles.has(entry.getKey(), ErrorFieldRole.MESSAGE))
                .flatMap(entry -> valueMessages(entry.getValue())).map(String::strip).filter(StringUtils::isNotEmpty)
                .distinct().limit(MAX_MESSAGES).toList();
    }

    private Stream<String> valueMessages(JsonElement value) {
        if (value.isJsonArray()) {
            return arrayMessages(value.getAsJsonArray()).stream();
        }
        return value.isJsonPrimitive() || value.isJsonObject() ? Stream.of(itemMessage(value)) : Stream.empty();
    }

    private String itemMessage(JsonElement item) {
        if (item.isJsonPrimitive()) {
            return item.getAsString();
        }
        return item.isJsonObject() ? objectMessage(item.getAsJsonObject()) : "";
    }

    private String objectMessage(JsonObject obj) {
        String direct = directMessage(obj);
        String message = direct.isEmpty() ? nestedMessage(obj) : maskIndexedCharacter(obj, direct);
        String location = location(obj);
        String code = code(obj);
        String label = StringUtils.defaultIfEmpty(location, code);
        if (!location.isEmpty() && !code.isEmpty() && !code.equals(message)) {
            message = "code='" + code + "': " + message;
        }
        return label.isEmpty() || message.isEmpty() || label.equals(message) ? message : label + ": " + message;
    }

    /** A quoted character can name a rule. Require the same item's input and exact character offset as evidence. */
    private static String maskIndexedCharacter(JsonObject item, String message) {
        JsonElement input = item.get("input");
        if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()) {
            return message;
        }
        String value = input.getAsString();
        return CHARACTER_AT_OFFSET.matcher(message).replaceAll(match ->
                value.startsWith(match.group(2), Integer.parseInt(match.group(4)))
                        ? match.group(1) + "<INPUT>" + match.group(1) + match.group(3) : Matcher.quoteReplacement(match.group()));
    }

    private String directMessage(JsonObject obj) {
        List<String> allowedKeys = ITEM_MESSAGE_KEYS.stream()
                .filter(key -> !roles.has(key, ErrorFieldRole.VARIABLE)).toList();
        String known = firstPrimitive(obj, allowedKeys);
        return known.isEmpty() ? firstPrimitive(obj, fieldsWithRole(obj, ErrorFieldRole.MESSAGE)) : known;
    }

    private String nestedMessage(JsonObject obj) {
        return obj.asMap().values().stream().filter(JsonElement::isJsonObject).map(this::itemMessage)
                .filter(StringUtils::isNotBlank).findFirst().orElse("");
    }

    private String code(JsonObject obj) {
        String direct = directCode(obj);
        if (!direct.isEmpty()) {
            return direct;
        }
        JsonElement extensions = obj.get("extensions");
        return extensions != null && extensions.isJsonObject() ? directCode(extensions.getAsJsonObject()) : "";
    }

    private String directCode(JsonObject obj) {
        List<String> codeFields = fieldsWithRole(obj, ErrorFieldRole.TYPE).stream()
                .filter(field -> ErrorFieldRoleResolver.lastWord(field).startsWith("code"))
                .filter(field -> !ErrorFieldRoleResolver.isTransportCode(field)).toList();
        return firstPrimitive(obj, codeFields);
    }

    private List<String> fieldsWithRole(JsonObject obj, ErrorFieldRole role) {
        return obj.keySet().stream().filter(field -> roles.has(field, role)).toList();
    }

    public static String firstPrimitive(JsonObject obj, List<String> keys) {
        return keys.stream().map(obj::get).filter(value -> value != null && value.isJsonPrimitive())
                .map(JsonElement::getAsString).filter(StringUtils::isNotBlank).findFirst().orElse("");
    }

    /**
     * A location such as FastAPI's {@code ["body", "name"]} or the JSON pointer {@code #/profile/color} becomes a
     * dotted path ({@code body.name}, {@code profile.color}), whose last segment the masker recognizes as a field name.
     */
    private String location(JsonObject item) {
        String direct = firstLocation(item);
        if (!direct.isEmpty()) {
            return direct;
        }
        JsonElement source = item.get("source");
        return source != null && source.isJsonObject() ? firstLocation(source.getAsJsonObject()) : "";
    }

    private String firstLocation(JsonObject obj) {
        return ITEM_LOCATION_KEYS.stream()
                .filter(key -> !roles.has(key, ErrorFieldRole.VARIABLE))
                .map(obj::get).filter(value -> value != null && !value.isJsonNull())
                .map(ErrorFieldReader::dottedPath).filter(StringUtils::isNotBlank).findFirst().orElse("");
    }

    private static String dottedPath(JsonElement location) {
        if (location.isJsonArray()) {
            return location.getAsJsonArray().asList().stream().filter(JsonElement::isJsonPrimitive)
                    .map(JsonElement::getAsString).collect(Collectors.joining("."));
        }
        if (!location.isJsonPrimitive() || location.getAsString().contains("://")) {
            return "";
        }
        return POINTER_PREFIX.matcher(location.getAsString()).replaceFirst("").replace('/', '.');
    }

    private List<String> fieldMapMessages(JsonObject obj) {
        return isFieldMap(obj) ? fieldMapMessages("", obj).limit(MAX_MESSAGES).toList() : List.of();
    }

    private Stream<String> fieldMapMessages(String prefix, JsonObject obj) {
        return obj.entrySet().stream()
                .filter(entry -> !roles.has(entry.getKey(), ErrorFieldRole.VARIABLE))
                .flatMap(entry -> fieldMessages(prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey(), entry.getValue()));
    }

    private Stream<String> fieldMessages(String field, JsonElement value) {
        if (value.isJsonObject()) {
            return fieldMapMessages(field, value.getAsJsonObject());
        }
        JsonArray messages = value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
        return messages.asList().stream().map(JsonElement::getAsString).map(message -> field.isEmpty() ? message : field + ": " + message);
    }

    /**
     * A map of field names to message arrays, possibly nested ({@code {"address": {"city": ["required"]}}}).
     */
    private boolean isFieldMap(JsonObject obj) {
        List<Map.Entry<String, JsonElement>> active = obj.entrySet().stream()
                .filter(entry -> !roles.has(entry.getKey(), ErrorFieldRole.VARIABLE)).toList();
        return !active.isEmpty() && active.stream().map(Map.Entry::getValue).allMatch(this::isFieldMessages);
    }

    private boolean isFieldMessages(JsonElement value) {
        if (value.isJsonObject()) {
            return isFieldMap(value.getAsJsonObject());
        }
        return value.isJsonArray() && !value.getAsJsonArray().isEmpty()
                && value.getAsJsonArray().asList().stream().allMatch(item -> item.isJsonPrimitive() && item.getAsJsonPrimitive().isString());
    }
}
