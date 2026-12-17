package com.endava.cats.report.error.extract;

import com.endava.cats.report.error.fields.ErrorEnvelope;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.apache.commons.text.StringEscapeUtils;

import java.io.IOException;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Recovers the string fields that survive in a JSON body cut in the middle, which is what report summaries hold: they
 * keep only the first 1000 characters of a response body.
 */
public final class TruncatedJsonFields {
    private static final Pattern STRING_FIELD = Pattern.compile("\"(\\w+)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*+)\"");
    private static final Pattern TRACE_FIELD = Pattern.compile(
            "\"(?:trace|stackTrace|stack|exceptionTrace|stack_trace|backtrace)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*+)");

    private TruncatedJsonFields() {
    }

    record Validation(JsonArray items, JsonObject fields) {
    }

    /** Keep complete validation entries with their sibling codes, never a partial item's nested context. */
    static Validation validation(String body, int limit) {
        var result = new Validation(new JsonArray(), new JsonObject());
        try (JsonReader reader = new JsonReader(new StringReader(body))) {
            reader.beginObject();
            readValidation(reader, result, limit, true);
        } catch (IOException | JsonParseException | IllegalStateException _) {
            // A partial final item is expected. Never attach its input to an earlier message.
        }
        return result;
    }

    private static void readValidation(JsonReader reader, Validation result, int limit, boolean unwrapEnvelope) throws IOException {
        boolean canUnwrap = unwrapEnvelope;
        while (reader.hasNext() && result.fields().size() < limit) {
            String name = reader.nextName();
            JsonToken token = reader.peek();
            if (canUnwrap && ErrorEnvelope.isEnvelopeField(name) && token == JsonToken.BEGIN_OBJECT) {
                canUnwrap = false;
                readEnvelope(reader, result, limit);
            } else if (token == JsonToken.BEGIN_ARRAY && ("detail".equals(name) || "errors".equals(name))) {
                readItems(reader, result.items(), limit);
            } else if (token == JsonToken.STRING || token == JsonToken.NUMBER) {
                addField(result.fields(), name, reader.nextString(), canUnwrap || !unwrapEnvelope);
            } else {
                reader.skipValue();
            }
        }
    }

    private static void readEnvelope(JsonReader reader, Validation result, int limit) throws IOException {
        reader.beginObject();
        readValidation(reader, result, limit, false);
        reader.endObject();
    }

    private static void addField(JsonObject fields, String name, String value, boolean overwrite) {
        if (overwrite || !fields.has(name)) {
            fields.addProperty(name, value);
        }
    }

    private static void readItems(JsonReader reader, JsonArray items, int limit) throws IOException {
        reader.beginArray();
        while (items.size() < limit && reader.peek() == JsonToken.BEGIN_OBJECT) {
            JsonObject item = JsonUtils.JSON_STRICT_PARSER.fromJson(reader, JsonObject.class);
            items.add(item);
        }
        while (reader.hasNext()) {
            reader.skipValue();
        }
        reader.endArray();
    }

    /**
     * Collects the string fields at any depth, the first occurrence of each name winning.
     *
     * @param truncated the body, cut at any point
     * @return the unescaped values by field name, in document order
     */
    static Map<String, String> recover(String truncated) {
        return STRING_FIELD.matcher(truncated).results().collect(Collectors.toMap(match -> match.group(1),
                match -> unescape(match.group(2)), (first, _) -> first, LinkedHashMap::new));
    }

    /**
     * The trace field is usually the one the cut goes through, so its value may have no closing quote.
     *
     * @param truncated the body, cut at any point
     * @return the unescaped trace, or an empty string
     */
    static String trace(String truncated) {
        Matcher trace = TRACE_FIELD.matcher(truncated);
        return trace.find() ? unescape(trace.group(1)) : "";
    }

    static String unescape(String jsonString) {
        try {
            return StringEscapeUtils.unescapeJson(jsonString);
        } catch (IllegalArgumentException _) {
            return jsonString;
        }
    }
}
