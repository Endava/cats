package com.endava.cats.util;

import com.endava.cats.model.ann.ExcludeTestCaseStrategy;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.InvalidPathException;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.JsonPathException;
import com.jayway.jsonpath.ParseContext;
import com.jayway.jsonpath.internal.ParseContextImpl;
import com.jayway.jsonpath.spi.json.GsonJsonProvider;
import com.jayway.jsonpath.spi.json.JacksonJsonNodeJsonProvider;
import com.jayway.jsonpath.spi.mapper.GsonMappingProvider;
import com.jayway.jsonpath.spi.mapper.JacksonMappingProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import net.minidev.json.JSONArray;
import net.minidev.json.JSONValue;
import net.minidev.json.parser.JSONParser;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.text.StringEscapeUtils;

import java.io.IOException;
import java.io.StringReader;
import java.io.Writer;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.fasterxml.jackson.core.JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN;
import static com.fasterxml.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS;
import static com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT;
import static com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS;
import static com.fasterxml.jackson.databind.SerializationFeature.WRITE_ENUMS_USING_TO_STRING;

/**
 * Utility class for JSON objects interaction.
 */
public abstract class JsonUtils {

    private static final String ITEMS_SUFFIX = ".items";

    public static final int SELF_REF_DEPTH_MULTIPLIER = 6;

    /**
     * Used as a placeholder when a path is not found inside a given JSON
     */
    public static final String NOT_SET = "NOT_SET";

    /**
     * Used to prefix the first json element from an array when dealing with JSON arrays.
     */
    public static final String FIRST_ELEMENT_FROM_ROOT_ARRAY = "$[0]#";

    /**
     * Root array JsonPath.
     */
    public static final String ROOT_ARRAY = "$[*]";

    /**
     * Used to prefix array elements.
     */
    public static final String ALL_ELEMENTS_ROOT_ARRAY = "$[*]#";

    /**
     * A permissive JSON parser.
     */
    public static final JSONParser JSON_PERMISSIVE_PARSER = new JSONParser(JSONParser.MODE_PERMISSIVE);

    /**
     * A strict JSON parser rejecting malformed JSON syntax while still allowing unpaired UTF-16 surrogates
     * produced by Unicode fuzzing payloads.
     */
    public static final Gson JSON_STRICT_PARSER = new GsonBuilder()
            .setStrictness(Strictness.LEGACY_STRICT)
            .disableHtmlEscaping()
            .create();

    private static final Pattern JSON_SQUARE_BR_KEYS = Pattern.compile("\\w+(\\[(?>[a-zA-Z0-9_*]*[a-zA-Z][a-zA-Z0-9_*]*)])+\\w*");
    private static final Pattern EMPTY_SQUARE_BRACKETS = Pattern.compile("\\w+\\[]\\w*");
    /**
     * Represents a wildcard pattern for JSON content type with optional parameters.
     */
    public static final String JSON_WILDCARD = "(?:application|text)\\/(?:json(?:\\+[^;]+)?|[^;]+\\+json)(?:;.*)?";
    /**
     * Represents the JSON Patch content type.
     */
    public static final String JSON_PATCH = "application/merge-patch+json";

    private static final class PlainDecimalNumber extends Number {
        private final BigDecimal value;
        private final String plain;

        private PlainDecimalNumber(BigDecimal value) {
            this.value = value;
            this.plain = value.toPlainString();
        }

        @Override
        public int intValue() {
            return value.intValue();
        }

        @Override
        public long longValue() {
            return value.longValue();
        }

        @Override
        public float floatValue() {
            return value.floatValue();
        }

        @Override
        public double doubleValue() {
            return value.doubleValue();
        }

        @Override
        public String toString() {
            return plain;
        }
    }

    private static final TypeAdapter<BigDecimal> PLAIN_BIG_DECIMAL_ADAPTER = new TypeAdapter<>() {
        @Override
        public void write(JsonWriter out, BigDecimal value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(new PlainDecimalNumber(value));
            }
        }

        @Override
        public BigDecimal read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return new BigDecimal(in.nextString());
        }
    };

    private static final TypeAdapter<Double> PLAIN_DOUBLE_ADAPTER = new TypeAdapter<>() {
        private static final double MAX_PLAIN_DOUBLE = 1e21d;
        private static final double MIN_PLAIN_DOUBLE = 1e-18d;

        @Override
        public void write(JsonWriter out, Double value) throws IOException {
            if (value == null) {
                out.nullValue();
                return;
            }
            double abs = Math.abs(value);
            if (Double.isFinite(value) && abs < MAX_PLAIN_DOUBLE && (value == 0.0d || abs >= MIN_PLAIN_DOUBLE)) {
                BigDecimal stripped = BigDecimal.valueOf(value).stripTrailingZeros();
                BigDecimal plainDecimal = stripped.scale() <= 0 ? stripped.setScale(1) : stripped;
                out.value(new PlainDecimalNumber(plainDecimal));
            } else {
                out.value(value);
            }
        }

        @Override
        public Double read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return in.nextDouble();
        }
    };

    private static final TypeAdapter<Float> PLAIN_FLOAT_ADAPTER = new TypeAdapter<>() {
        private static final float MAX_PLAIN_FLOAT = 1e21f;
        private static final float MIN_PLAIN_FLOAT = 1e-18f;

        @Override
        public void write(JsonWriter out, Float value) throws IOException {
            if (value == null) {
                out.nullValue();
                return;
            }
            float abs = Math.abs(value);
            if (Float.isFinite(value) && abs < MAX_PLAIN_FLOAT && (value == 0.0f || abs >= MIN_PLAIN_FLOAT)) {
                BigDecimal stripped = new BigDecimal(Float.toString(value)).stripTrailingZeros();
                BigDecimal plainDecimal = stripped.scale() <= 0 ? stripped.setScale(1) : stripped;
                out.value(new PlainDecimalNumber(plainDecimal));
            } else {
                out.value(value);
            }
        }

        @Override
        public Float read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return (float) in.nextDouble();
        }
    };

    private static final TypeAdapter<Date> ISO_DATE_ADAPTER = new TypeAdapter<>() {
        @Override
        public void write(JsonWriter out, Date value) throws IOException {
            if (value == null) {
                out.nullValue();
                return;
            }
            Instant instant = value.toInstant();
            OffsetDateTime utc = instant.atOffset(ZoneOffset.UTC);
            boolean midnightUtc = utc.getHour() == 0 && utc.getMinute() == 0 && utc.getSecond() == 0 && utc.getNano() == 0;
            out.value(midnightUtc ? utc.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE) : instant.toString());
        }

        @Override
        public Date read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            String text = in.nextString();
            return text.length() == 10
                    ? Date.from(LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant())
                    : Date.from(Instant.parse(text));
        }
    };

    private static final TypeAdapter<LocalDate> ISO_LOCAL_DATE_ADAPTER = new TypeAdapter<>() {
        @Override
        public void write(JsonWriter out, LocalDate value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(value.format(DateTimeFormatter.ISO_LOCAL_DATE));
            }
        }

        @Override
        public LocalDate read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return LocalDate.parse(in.nextString(), DateTimeFormatter.ISO_LOCAL_DATE);
        }
    };

    /**
     * To not be used to serialize data ending in console or files. Use the TestCaseExporter serializer for that.
     */
    public static final Gson GSON = new GsonBuilder()
            .setStrictness(Strictness.LENIENT)
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .setExclusionStrategies(new ExcludeTestCaseStrategy())
            .registerTypeAdapter(OffsetDateTime.class, new OffsetDatetimeTypeAdapter())
            .registerTypeAdapter(BigDecimal.class, PLAIN_BIG_DECIMAL_ADAPTER)
            .registerTypeAdapter(Double.class, PLAIN_DOUBLE_ADAPTER)
            .registerTypeAdapter(Float.class, PLAIN_FLOAT_ADAPTER)
            .registerTypeAdapter(Date.class, ISO_DATE_ADAPTER)
            .registerTypeAdapter(LocalDate.class, ISO_LOCAL_DATE_ADAPTER)
            .serializeNulls()
            .create();

    public static final Gson GSON_NO_PRETTY_PRINTING = new GsonBuilder()
            .setStrictness(Strictness.LENIENT)
            .disableHtmlEscaping()
            .setExclusionStrategies(new ExcludeTestCaseStrategy())
            .registerTypeAdapter(OffsetDateTime.class, new OffsetDatetimeTypeAdapter())
            .registerTypeAdapter(BigDecimal.class, PLAIN_BIG_DECIMAL_ADAPTER)
            .registerTypeAdapter(Double.class, PLAIN_DOUBLE_ADAPTER)
            .registerTypeAdapter(Float.class, PLAIN_FLOAT_ADAPTER)
            .registerTypeAdapter(Date.class, ISO_DATE_ADAPTER)
            .registerTypeAdapter(LocalDate.class, ISO_LOCAL_DATE_ADAPTER)
            .serializeNulls()
            .create();

    public static final Configuration GSON_CONFIGURATION = Configuration.builder().jsonProvider(new GsonJsonProvider(GSON_NO_PRETTY_PRINTING)).mappingProvider(new GsonMappingProvider(GSON_NO_PRETTY_PRINTING)).build();

    private static final PrettyLogger LOGGER = PrettyLoggerFactory.getLogger(JsonUtils.class);
    private static final Configuration JACKSON_JSON_NODE_CONFIGURATION = Configuration.builder()
            .mappingProvider(new JacksonMappingProvider())
            .jsonProvider(new JacksonJsonNodeJsonProvider())
            .build();

    private static final ObjectMapper CUSTOM_DEPTH_MAPPER = new ObjectMapper();
    private static final ObjectMapper SIMPLE_OBJECT_MAPPER = new ObjectMapper();


    private static final ParseContext PARSE_CONTEXT = new ParseContextImpl(JACKSON_JSON_NODE_CONFIGURATION);

    private JsonUtils() {
        //ntd
    }

    static {
        configureDepthAwareJacksonMapper(3);
        configureDefaultJacksonMapper();
    }

    private static void configureDefaultJacksonMapper() {
        configureObjectMapper(SIMPLE_OBJECT_MAPPER);
    }

    private static void configureDepthAwareJacksonMapper(int selfReferenceDepth) {
        int finalDepth = selfReferenceDepth * SELF_REF_DEPTH_MULTIPLIER;
        SimpleModule module = new SimpleModule();
        module.addSerializer(Object.class, new DepthLimitingSerializer(finalDepth));
        CUSTOM_DEPTH_MAPPER.registerModule(module);

        configureObjectMapper(CUSTOM_DEPTH_MAPPER);
    }

    private static void configureObjectMapper(ObjectMapper mapper) {
        mapper.registerModule(new JavaTimeModule());
        mapper.setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL);
        mapper.disable(FAIL_ON_EMPTY_BEANS);
        mapper.enable(WRITE_ENUMS_USING_TO_STRING);
        mapper.enable(WRITE_BIGDECIMAL_AS_PLAIN);
        mapper.disable(WRITE_DATES_AS_TIMESTAMPS);
        mapper.disable(INDENT_OUTPUT);
    }

    public static ObjectMapper getCustomDepthMapper() {
        return CUSTOM_DEPTH_MAPPER;
    }

    public static ObjectMapper getSimpleObjectMapper() {
        return SIMPLE_OBJECT_MAPPER;
    }

    private static final int MAX_SERIALIZED_PAYLOAD_CHARS = 512 * 1024;

    public static String serialize(Object obj) {
        try {
            return serializeBounded(SIMPLE_OBJECT_MAPPER, obj);
        } catch (IOException | OutOfMemoryError e) {
            LOGGER.debug("Error serializing object: {}", e.getMessage());
            return null;
        }
    }

    public static String serializeWithDepthAwareSerializer(Object exampleObject) {
        return Objects.requireNonNullElse(serializeAtLimitedDepth(exampleObject), "{}");
    }

    /**
     * Serializes a generated sample and reports why a depth-limited fallback was needed and what it produced.
     *
     * @param sample the example to serialize
     * @param reportFallback consumer of the diagnostic when normal serialization fails
     * @return the serialized sample, or an empty object when both serializers fail
     */
    public static String serializeSample(Object sample, Consumer<String> reportFallback) {
        try {
            return serializeBounded(SIMPLE_OBJECT_MAPPER, sample);
        } catch (IOException | OutOfMemoryError e) {
            return serializeAtLimitedDepth(sample, e, reportFallback);
        }
    }

    /**
     * Serializes a generated sample like {@link #serializeSample(Object, Consumer)}, except that a sample too large to
     * serialize is not replaced by a depth-limited fallback, so the caller can generate a smaller sample instead.
     *
     * @param sample the example to serialize
     * @param reportFallback consumer of the diagnostic when serialization fails for a reason other than size
     * @return the serialized sample, or empty when it exceeds the serialization size limit
     */
    public static Optional<String> serializeSampleWithinLimit(Object sample, Consumer<String> reportFallback) {
        try {
            return Optional.of(serializeBounded(SIMPLE_OBJECT_MAPPER, sample));
        } catch (IOException | OutOfMemoryError e) {
            return isTooLarge(e) ? Optional.empty() : Optional.of(serializeAtLimitedDepth(sample, e, reportFallback));
        }
    }

    private static String serializeAtLimitedDepth(Object sample, Throwable error, Consumer<String> reportFallback) {
        LOGGER.debug("Error serializing object: {}", error.getMessage());
        String fallback = serializeAtLimitedDepth(sample);
        String outcome = fallback == null ? "Depth-limited serialization also failed. CATS used an empty object."
                : "CATS used a depth-limited sample that may omit fields.";
        reportFallback.accept(serializationFailure(error) + " " + outcome);
        return Objects.requireNonNullElse(fallback, "{}");
    }

    private static boolean isTooLarge(Throwable error) {
        return error instanceof OutOfMemoryError || exceedsPayloadSizeLimit(error);
    }

    private static boolean exceedsPayloadSizeLimit(Throwable error) {
        return ExceptionUtils.indexOfType(error, PayloadSizeLimitException.class) >= 0;
    }

    private static String serializationFailure(Throwable error) {
        if (exceedsPayloadSizeLimit(error)) {
            return "Generated sample exceeded the serialization limit of %d characters.".formatted(MAX_SERIALIZED_PAYLOAD_CHARS);
        }
        if (error instanceof OutOfMemoryError) {
            return "CATS ran out of memory while serializing the generated sample.";
        }
        return "CATS could not serialize the generated sample as JSON.";
    }

    private static String serializeAtLimitedDepth(Object exampleObject) {
        try (BoundedStringWriter writer = new BoundedStringWriter(MAX_SERIALIZED_PAYLOAD_CHARS);
             JsonGenerator generator = CUSTOM_DEPTH_MAPPER.getFactory().createGenerator(writer)) {
            CUSTOM_DEPTH_MAPPER.writeValue(generator, exampleObject);
            return writer.toString();
        } catch (IOException | OutOfMemoryError e) {
            LOGGER.debug("Error writing object at limited depth: {}", e.getMessage());
            return null;
        }
    }

    private static String serializeBounded(ObjectMapper mapper, Object obj) throws IOException {
        try (BoundedStringWriter writer = new BoundedStringWriter(MAX_SERIALIZED_PAYLOAD_CHARS)) {
            mapper.writeValue(writer, obj);
            return writer.toString();
        }
    }

    private static final class PayloadSizeLimitException extends IOException {
        PayloadSizeLimitException(int maxChars) {
            super("Serialized JSON exceeds maximum length of " + maxChars + " characters");
        }
    }

    private static final class BoundedStringWriter extends Writer {
        private final StringBuilder buffer = new StringBuilder(256);
        private final int maxChars;

        BoundedStringWriter(int maxChars) {
            this.maxChars = maxChars;
        }

        @Override
        public void write(char[] cbuf, int off, int len) throws IOException {
            requireCapacity(len);
            buffer.append(cbuf, off, len);
        }

        @Override
        public void write(String str, int off, int len) throws IOException {
            requireCapacity(len);
            buffer.append(str, off, len);
        }

        private void requireCapacity(int len) throws PayloadSizeLimitException {
            if (len > maxChars - buffer.length()) {
                throw new PayloadSizeLimitException(maxChars);
            }
        }

        @Override
        public void flush() {
            // no-op
        }

        @Override
        public void close() {
            // no-op
        }

        @Override
        public String toString() {
            return buffer.toString();
        }
    }

    /**
     * Checks if the given value was not found when searched in a JSON using methods from this class.
     *
     * @param value the value to check
     * @return true if the value was not found, false otherwise
     */
    public static boolean isNotSet(String value) {
        return NOT_SET.equalsIgnoreCase(value);
    }


    /**
     * Checks if the given field is a valid map and has elements.
     *
     * @param payload the given payload
     * @param field   the field
     * @return true if the field is a map, false otherwise
     */
    public static boolean isValidMap(String payload, String field) {
        Object fieldValue = JsonUtils.getVariableFromJson(payload, field + ".keys()");

        return fieldValue != null && !isNotSet(String.valueOf(fieldValue)) && !"[]".equals(String.valueOf(fieldValue));
    }

    /**
     * Replaces "#" with "." inside the given path and escapes if needed.
     *
     * @param input the input path
     * @return a path replacing "#"  with "."
     */
    public static String sanitizeToJsonPath(String input) {
        return escapeFullPath(escapeSpaces(input.replace("#", ".")));
    }

    /**
     * Checks if the 2 input strings are equal as JSON elements.
     *
     * @param json1 the first json
     * @param json2 the second json
     * @return true if the 2 inputs are the same as JSON elements, false otherwise
     */
    public static boolean equalAsJson(String json1, String json2) {
        if (!isValidJson(json1) || !isValidJson(json2)) {
            return json1.equalsIgnoreCase(json2);
        }

        try {
            JsonNode n1 = SIMPLE_OBJECT_MAPPER.readTree(json1);
            JsonNode n2 = SIMPLE_OBJECT_MAPPER.readTree(json2);
            return n1.equals(n2); // object key order does NOT matter
        } catch (Exception _) {
            try {
                String j1 = StringEscapeUtils.unescapeJson(json1).replaceAll("(^[\"'])|([\"']$)", "");
                String j2 = StringEscapeUtils.unescapeJson(json2).replaceAll("(^[\"'])|([\"']$)", "");
                JsonNode n1 = SIMPLE_OBJECT_MAPPER.readTree(j1);
                JsonNode n2 = SIMPLE_OBJECT_MAPPER.readTree(j2);
                return n1.equals(n2);
            } catch (Exception _) {
                return json1.equalsIgnoreCase(json2);
            }
        }
    }

    private static final int JSON_NESTING_LIMIT = 1_024;

    /**
     * Parses the given payload as a JsonElement.
     *
     * @param payload the given payload
     * @return a JsonElement representing the given payload
     */
    public static JsonElement parseAsJsonElement(String payload) {
        JsonReader reader = new JsonReader(new StringReader(payload));
        reader.setStrictness(Strictness.LENIENT);
        reader.setNestingLimit(JSON_NESTING_LIMIT);
        return JsonParser.parseReader(reader);
    }

    /**
     * If payload is key value pair, it will convert it to a JSON object.
     *
     * @param payload the given payload
     * @return a JSON object
     */
    public static JsonElement parseOrConvertToJsonElement(String payload) {
        if (JsonUtils.isValidJson(payload) || !payload.contains("=")) {
            return JsonUtils.parseAsJsonElement(payload);
        }
        Map<String, String> keyValueMap = Arrays.stream(payload.split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(
                        arr -> arr[0],
                        arr -> arr.length > 1 ? arr[1] : ""
                ));

        return JsonUtils.parseAsJsonElement(GSON.toJson(keyValueMap));
    }

    /**
     * Checks if the given string is a valid JSON. Empty strings are not considered valid JSONs.
     *
     * @param text the given text
     * @return true if the input is a payload, false otherwise
     */
    public static boolean isValidJson(String text) {
        return isSyntacticallyValidJson(text) && (text.contains("{") || text.contains("]"));
    }

    /**
     * Checks JSON syntax for any root value, including strings, numbers, booleans and literal null.
     *
     * @param text JSON text
     * @return true if the complete input contains one JSON value
     */
    public static boolean isSyntacticallyValidJson(String text) {
        if (StringUtils.isBlank(text)) {
            return false;
        }
        try {
            JsonReader reader = new JsonReader(new StringReader(text));
            reader.setStrictness(Strictness.LEGACY_STRICT);
            reader.setNestingLimit(JSON_NESTING_LIMIT);
            var _ = JSON_STRICT_PARSER.fromJson(reader, Object.class);
            return reader.peek() == JsonToken.END_DOCUMENT;
        } catch (Exception _) {
            return false;
        }
    }

    private static boolean testForPrimitiveOrThrow(String payload, String property) {
        return testForPredicateOrThrow(payload, property, JsonNode::isValueNode);
    }

    private static boolean testForPredicateOrThrow(String payload, String property, Predicate<JsonNode> testFunction) {
        if (isJsonArray(payload)) {
            property = FIRST_ELEMENT_FROM_ROOT_ARRAY + property;
        }

        JsonNode jsonNode = PARSE_CONTEXT.parse(payload).read(JsonUtils.sanitizeToJsonPath(property));
        return testFunction.test(jsonNode);
    }

    /**
     * Checks if the specified property in the JSON payload is a primitive type.
     *
     * @param payload  The JSON payload.
     * @param property The property to check for being a primitive type.
     * @return {@code true} if the specified property is a primitive type, {@code false} otherwise.
     */
    public static boolean isPrimitive(String payload, String property) {
        if (!isValidJson(payload)) {
            return false;
        }
        try {
            return testForPrimitiveOrThrow(payload, property);
        } catch (InvalidPathException _) {
            LOGGER.debug("Invalid path {}", property);
            return false;
        }
    }

    /**
     * Checks if the specified property in the JSON payload is an object type.
     *
     * @param payload  The JSON payload.
     * @param property The property to check for being an object type.
     * @return {@code true} if the specified property is an object type, {@code false} otherwise.
     */
    public static boolean isObject(String payload, String property) {
        if (!isValidJson(payload)) {
            return false;
        }
        try {
            return !testForPrimitiveOrThrow(payload, property);
        } catch (InvalidPathException _) {
            return false;
        }
    }

    /**
     * Checks if the specified property in the JSON payload is an array.
     *
     * @param payload  The JSON payload.
     * @param property The property to check for being an array.
     * @return {@code true} if the specified property is an array, {@code false} otherwise.
     */
    public static boolean isArray(String payload, String property) {
        if (!isValidJson(payload)) {
            return false;
        }
        try {
            return testForPredicateOrThrow(payload, property, JsonNode::isArray);
        } catch (InvalidPathException _) {
            return false;
        }
    }

    /**
     * Checks if the specified JSON payload represents a JSON array.
     *
     * @param payload The JSON payload to check.
     * @return {@code true} if the JSON payload is a JSON array, {@code false} otherwise.
     */
    public static boolean isJsonArray(String payload) {
        if (payload == null || !payload.stripLeading().startsWith("[") || !isValidJson(payload)) {
            return false;
        }
        return JsonPath.parse(payload).read("$") instanceof JSONArray;
    }

    /**
     * Deletes the specified JSON node from the given JSON payload.
     *
     * @param payload The JSON payload from which to delete the node.
     * @param node    The JSON node to be deleted. Use JSONPath notation to specify the node.
     * @return The modified JSON payload after deleting the specified node.
     */
    public static String deleteNode(String payload, String node) {
        if (StringUtils.isNotBlank(payload)) {
            try {
                return JsonPath.parse(payload).delete(sanitizeToJsonPath(node)).jsonString();
            } catch (InvalidPathException _) {
                return removeTopLevelPropertyFallback(payload, node);
            }
        }
        return payload;
    }

    private static String removeTopLevelPropertyFallback(String payload, String node) {
        if (node == null || node.contains("#") || !payload.stripLeading().startsWith("{")) {
            return payload;
        }
        try {
            JsonElement el = parseAsJsonElement(payload);
            if (el.isJsonObject() && el.getAsJsonObject().has(node)) {
                el.getAsJsonObject().remove(node);
                return GSON_NO_PRETTY_PRINTING.toJson(el);
            }
        } catch (RuntimeException _) {
            // return original payload below
        }
        return payload;
    }


    /**
     * Creates a node key based on the supplied strings in the form of {@code toEliminate.pathTowardsReplacement}.
     * If any of the given input strings contains a space, it will enclose the final key in [''].
     *
     * @param toEliminateKey start of the node key
     * @return a node key combining the given input
     */
    private static String escapeSpaces(String toEliminateKey) {
        if (toEliminateKey.chars().anyMatch(Character::isWhitespace)) {
            return "['" + toEliminateKey + "']";
        }
        return toEliminateKey;
    }

    public static String escapeFullPath(String jsonPath) {
        Matcher matcher = JSON_SQUARE_BR_KEYS.matcher(jsonPath);
        StringBuilder sb = new StringBuilder();

        while (matcher.find()) {
            matcher.appendReplacement(sb, jsonPathEscape(Matcher.quoteReplacement(matcher.group(0))));
        }
        matcher.appendTail(sb);

        String interim = sb.toString();

        Matcher emptyBracketMatcher = EMPTY_SQUARE_BRACKETS.matcher(interim);
        interim = emptyBracketMatcher.replaceAll(match -> jsonPathEscape(match.group(0)));

        return Arrays.stream(interim.split("\\.", -1))
                .map(item -> item.matches("^(([$@][a-zA-Z_-]+)|\\*|\\[\\w+\\])") ? jsonPathEscape(item) : item)
                .collect(Collectors.joining("."));
    }

    private static String jsonPathEscape(String str) {
        return "['" + str + "']";
    }

    /**
     * Retrieves the value of the specified JSON variable from the given JSON payload.
     *
     * @param jsonPayload The JSON payload from which to retrieve the variable.
     * @param value       The JSON variable to retrieve. Use JSONPath notation to specify the variable.
     * @return The value of the specified JSON variable. Returns {@code NOT_SET} if the variable is not found.
     */
    public static Object getVariableFromJson(String jsonPayload, String value) {
        try {
            DocumentContext jsonDoc = JsonPath.parse(jsonPayload);
            return jsonDoc.read(JsonUtils.sanitizeToJsonPath(value));
        } catch (JsonPathException | IllegalArgumentException _) {
            LOGGER.debug("Expected variable {} was not found. Setting to NOT_SET", value);
            return NOT_SET;
        }
    }

    /**
     * Checks if the given field is present in the given json payload.
     *
     * @param jsonPayload the input payload
     * @param field       the field to search
     * @return true if the field is found inside the given payload, false otherwise
     */
    public static boolean isFieldInJson(String jsonPayload, String field) {
        return !NOT_SET.equalsIgnoreCase(String.valueOf(getVariableFromJson(jsonPayload, field)));
    }

    /**
     * Checks if the given payload is null, empty or {}.
     *
     * @param payload the given payload
     * @return true if the payload is empty, false otherwise
     */
    public static boolean isEmptyPayload(String payload) {
        return payload == null || payload.isBlank() || payload.trim().equals("{}") || payload.trim().equals("\"{}\"");
    }

    /**
     * Determines if the current property is a cyclic reference to itself in the form of: prop#prop#prop#prop#... .
     *
     * @param currentProperty the property value
     * @param depth           depth of cyclic search
     * @return true if the given property is cyclic with the given depth, false otherwise
     */
    public static boolean isCyclicReference(String currentProperty, int depth) {
        if (currentProperty == null) {
            return false;
        }

        List<String> levels = new ArrayList<>();
        String previousLevel = null;
        boolean previousWasItems = false;

        for (String rawSegment : currentProperty.split("#", -1)) {
            if (StringUtils.isBlank(rawSegment)) {
                continue;
            }
            String segment = rawSegment.toLowerCase(Locale.ROOT);
            boolean isItems = segment.endsWith(ITEMS_SUFFIX);
            String level = isItems ? segment.substring(0, segment.length() - ITEMS_SUFFIX.length()) : segment;

            /* an array contributes both "name" and "name.items" to the path;
               that is a single nesting level, not two — but repeated "name.items"
               segments indicate recursive array nesting and must count as levels */
            if (isItems && !previousWasItems && level.equals(previousLevel)) {
                previousWasItems = true;
                continue;
            }
            levels.add(level);
            previousLevel = level;
            previousWasItems = isItems;
        }

        if (levels.size() < depth) {
            return false;
        }

        Map<String, Long> levelCounts = levels.stream()
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        return levelCounts.values().stream().anyMatch(count -> count > depth);
    }

    /**
     * Adds a new element inside the given JSON.
     *
     * @param initialPayload the initial JSON payload
     * @param newKey         the new element key
     * @param newValue       the new element value
     * @return a new payload starting with the initial JSON as base and with the new key and value
     */
    public static String replaceNewElement(String initialPayload, String pathToKey, String newKey, Object newValue) {
        LOGGER.debug("Adding new element {} with value {} to path {}", newKey, newValue, pathToKey);
        DocumentContext documentContext = JsonPath.parse(initialPayload);
        documentContext.put(sanitizeToJsonPath(pathToKey), newKey, newValue);

        return documentContext.jsonString();
    }

    /**
     * Converts the provided raw response to a JSON-formatted string.
     * If the raw response is already a valid JSON, it is returned as is. Otherwise,
     * a simplified JSON representation is created, including the first 500 characters
     * of the raw response.
     *
     * @param rawResponse The raw response string to be converted to JSON.
     * @return The JSON-formatted string representing the response.
     */
    public static String getAsJsonString(String rawResponse) {
        if (JsonUtils.isValidJson(rawResponse)) {
            return rawResponse;
        }
        return "{\"notAJson\": \"" + JSONValue.escape(rawResponse.substring(0, Math.min(500, rawResponse.length()))) + "\"}";
    }


    /**
     * Extracts all fields from a JSON string with their fully qualified names.
     *
     * @param jsonPayload the JSON string
     * @return a list of fully qualified field names
     */
    public static List<String> getAllFieldsOf(String jsonPayload) {
        List<String> fields = new ArrayList<>();
        JsonElement root = parseAsJsonElement(jsonPayload);
        traverseJson(root, "", fields);
        return fields;
    }

    /**
     * Inserts characters in the provided json key.
     *
     * @param json            the current json
     * @param currentFieldKey the current field key
     * @param valueToInsert   characters to insert
     * @return a new json with new characters inserted in the given key
     */
    public static String insertCharactersInFieldKey(String json, String currentFieldKey, String valueToInsert) {
        int indexOfHash = currentFieldKey.lastIndexOf("#");
        String lastPartOfField = currentFieldKey.substring(indexOfHash + 1);
        String firstPartOfField = currentFieldKey.substring(0, Math.max(indexOfHash, 0));

        Object currentFieldValue = getVariableFromJson(json, currentFieldKey);

        String newFieldKey = CatsUtil.insertInTheMiddle(lastPartOfField, valueToInsert, true);
        String inputJsonWithRemovedKey = deleteNode(json, currentFieldKey);

        String pathToKey = StringUtils.isBlank(firstPartOfField) ? "$" : firstPartOfField;

        return replaceNewElement(inputJsonWithRemovedKey, pathToKey, newFieldKey, currentFieldValue);
    }

    /**
     * Escapes special characters in schema pointers according to JSON Pointer specification.
     * <p>
     * This method replaces '~' with '~0' and '/' with '~1' to ensure valid JSON Pointer syntax.
     *
     * @param s the string to escape
     * @return the escaped string
     */
    public static String escape(String s) {
        return s.replace("~", "~0").replace("/", "~1");
    }

    /**
     * Converts a path to a JSON Pointer format.
     * <p>
     * This method joins the elements of the path with '/' and escapes special characters.
     *
     * @param path the path to convert
     * @return the JSON Pointer representation of the path
     */
    public static String toPointer(Deque<String> path) {
        if (path.isEmpty()) {
            return "";
        }
        return "/" + path.stream().map(JsonUtils::escape).collect(Collectors.joining("/"));
    }

    private static void traverseJson(JsonElement element, String prefix, List<String> fields) {
        if (element.isJsonObject()) {
            JsonObject jsonObject = element.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : jsonObject.entrySet()) {
                String fieldName = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
                fields.add(fieldName);
                traverseJson(entry.getValue(), fieldName, fields);
            }
        } else if (element.isJsonArray()) {
            JsonArray jsonArray = element.getAsJsonArray();
            for (int i = 0; i < jsonArray.size(); i++) {
                traverseJson(jsonArray.get(i), prefix + "[" + i + "]", fields);
            }
        }
    }
}
