package com.endava.cats.io;

import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsResponse;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Pattern;

/**
 * Pure, stateless resolver that derives an effective HTTP status code from a JSON response body field
 * when configured via {@code --responseStatusField} or {@code cats.yml} {@code responseStatusMapping:}.
 */
public final class ResponseStatusMapper {
    private static final Pattern THREE_DIGITS = Pattern.compile("\\d{3}");

    private ResponseStatusMapper() {
    }

    private record ReplayMapping(String field, Map<String, Integer> values, boolean valuesSupplied, CatsResponse saved) {
        private static ReplayMapping forResponse(CatsResponse saved, ResponseStatusMappingConfig configuration) {
            return isConfigured(configuration)
                    ? new ReplayMapping(configuration.field(), configuration.values(), configuration.valuesSupplied(), saved)
                    : new ReplayMapping(saved.getStatusMappedFrom(), Map.of(), false, saved);
        }
    }

    // Object keys are strings and array indices are integers, including for selectors written with dots.
    private record FieldMatch(JsonElement value, List<Object> location) {
    }

    /**
     * Outcome of resolving a live replay response against a saved test case's status mapping.
     *
     * @param response           the live response with effective status mapping applied when applicable
     * @param inconclusive       {@code true} when the live wire status matched the envelope trigger but the
     *                           embedded status could not be verified safely (malformed/truncated JSON, or an
     *                           unmapped/custom-mapped value without the original mapping config)
     * @param inconclusiveReason safe structural diagnostic reason (never echoing raw response body values)
     */
    public record ReplayResolution(CatsResponse response, boolean inconclusive, String inconclusiveReason) {
        public static ReplayResolution of(CatsResponse response) {
            return new ReplayResolution(response, false, null);
        }

        public static ReplayResolution inconclusive(CatsResponse response, String reason) {
            return new ReplayResolution(response, true, reason);
        }
    }

    /**
     * Applies the configured status mapping to {@code response}. Returns the original instance unchanged
     * whenever mapping is disabled, the wire status is not eligible, the body is truncated or non-JSON,
     * or the field is absent/unmappable. A resolved field is recorded even if its status equals the wire status,
     * so replay can use the same field later. A successful {@code HEAD} response without the field is marked as having an unknown
     * effective status, because it has no body which could contain it.
     *
     * @param response the wire HTTP response
     * @param config   effective status mapping configuration
     * @return either the original response or a copy carrying the mapped effective status and original wire status
     */
    public static CatsResponse resolve(CatsResponse response, ResponseStatusMappingConfig config) {
        if (!isEligible(response, config)) {
            return response;
        }
        FieldMatch field = findField(resolveJsonBody(response), config.field());
        if (field == null || !field.value().isJsonPrimitive()) {
            return isSuccessfulHead(response) ? response.toBuilder().effectiveStatusUnknown(true).build() : response;
        }
        OptionalInt resolved = resolveStatusCode(field.value().getAsJsonPrimitive(), config.values());
        return resolved.isPresent() ? withMappedStatus(response, resolved.getAsInt(), config.field(), !config.values().isEmpty()) : response;
    }

    /**
     * Resolves a live replay response so it can be compared like-for-like against a saved test case, using the same
     * rules as {@link #resolve(CatsResponse, ResponseStatusMappingConfig)} when a value table is supplied. Without a
     * value table, a matching saved field value can supply the saved effective status. When no configuration is
     * supplied, the recorded field is checked on 2XX responses and responses with the original wire status. The outcome is
     * inconclusive when the body cannot be read (truncated or malformed JSON), the status field is present but cannot
     * be mapped safely, or the field disappeared from a response whose saved status was mapped from it. For such a
     * previously mapped target, a 2XX outside an explicit {@code whenHttpStatus} is also inconclusive, since it cannot
     * confirm a fix; any other wire status outside it keeps its wire code, exactly as during fuzzing. A status read
     * from the field always records the field, even when it equals the wire status, so exports keep checking it.
     *
     * @param liveResponse      the live wire HTTP response
     * @param savedResponse     the saved response from the original report test case
     * @param configuredMapping optional explicit response status mapping configuration
     * @return the resolved replay outcome
     */
    public static ReplayResolution resolveForReplay(CatsResponse liveResponse, CatsResponse savedResponse,
                                                    ResponseStatusMappingConfig configuredMapping) {
        return resolveReplay(liveResponse, savedResponse, configuredMapping, hasRecordedMapping(savedResponse));
    }

    /**
     * Resolves a live stateful-producer response during {@code replay --stateful}, so IDs are only substituted when
     * the producer's effective status is 2XX. Falls back to the target test's recorded mapping when the producer
     * itself was not remapped. Unlike targets, a producer response without the status field (e.g. a bodyless
     * {@code 201} carrying the new ID in a header) keeps its wire status.
     *
     * @param liveProducer      the live wire HTTP response from replaying the producer
     * @param savedProducer     the saved producer response from the original report
     * @param savedTarget       the saved target test response being replayed
     * @param configuredMapping optional explicit response status mapping configuration
     * @return the resolved replay outcome
     */
    public static ReplayResolution resolveProducerForReplay(CatsResponse liveProducer, CatsResponse savedProducer,
                                                            CatsResponse savedTarget,
                                                            ResponseStatusMappingConfig configuredMapping) {
        CatsResponse recorded = hasRecordedMapping(savedProducer) ? savedProducer : savedTarget;
        return resolveReplay(liveProducer, recorded, configuredMapping, false);
    }

    private static ReplayResolution resolveReplay(CatsResponse liveResponse, CatsResponse savedResponse,
                                                  ResponseStatusMappingConfig configuredMapping,
                                                  boolean requireStatusField) {
        boolean explicit = isConfigured(configuredMapping);
        if (liveResponse == null || (!explicit && !hasRecordedMapping(savedResponse))) {
            return ReplayResolution.of(liveResponse);
        }
        ReplayMapping mapping = ReplayMapping.forResponse(savedResponse, configuredMapping);
        if (!needsLiveBody(savedResponse, configuredMapping, liveResponse.getResponseCode())) {
            return requireStatusField && ResponseCodeFamily.is2xxCode(liveResponse.getResponseCode())
                    ? ReplayResolution.inconclusive(liveResponse, "wire status outside whenHttpStatus for status field '%s'"
                    .formatted(mapping.field()))
                    : ReplayResolution.of(liveResponse);
        }
        return resolveLiveField(liveResponse, mapping, requireStatusField);
    }

    private static ReplayResolution resolveLiveField(CatsResponse liveResponse, ReplayMapping mapping,
                                                     boolean requireStatusField) {
        JsonElement body = liveResponse.isBodyTruncated() ? null : resolveJsonBody(liveResponse);
        if (liveResponse.isBodyTruncated() || (body == null && StringUtils.isNotBlank(liveResponse.getBody()))) {
            return ReplayResolution.inconclusive(liveResponse,
                    "truncated or malformed response body for status field '%s'".formatted(mapping.field()));
        }
        FieldMatch liveField = findField(body, mapping.field());
        if (liveField == null && !requireStatusField) {
            return ReplayResolution.of(liveResponse);
        }
        if (liveField == null || !liveField.value().isJsonPrimitive()) {
            return ReplayResolution.inconclusive(liveResponse,
                    "missing or non-primitive status field '%s'".formatted(mapping.field()));
        }
        return resolveFieldStatus(liveResponse, mapping, liveField);
    }

    private static ReplayResolution resolveFieldStatus(CatsResponse response, ReplayMapping mapping, FieldMatch liveField) {
        JsonPrimitive live = liveField.value().getAsJsonPrimitive();
        if (mapping.valuesSupplied()) {
            return mappedReplayOutcome(response, mapping.field(), resolveStatusCode(live, mapping.values()), !mapping.values().isEmpty());
        }
        FieldMatch recorded = recordedField(mapping.saved(), mapping.field());
        if (recorded != null && !recorded.location().equals(liveField.location())) {
            return ReplayResolution.inconclusive(response, "status field '%s' changed location".formatted(mapping.field()));
        }
        boolean usesTable = mapping.saved() != null && Boolean.TRUE.equals(mapping.saved().getStatusMappingUsesTable())
                && (recorded != null || mapping.field().equals(mapping.saved().getStatusMappedFrom()));
        OptionalInt inferred = inferReplayStatus(live, mapping.saved(), recorded, usesTable);
        return mappedReplayOutcome(response, mapping.field(), inferred, usesTable);
    }

    private static ReplayResolution mappedReplayOutcome(CatsResponse response, String field, OptionalInt resolved, boolean usesTable) {
        return resolved.isPresent()
                ? ReplayResolution.of(withMappedStatus(response, resolved.getAsInt(), field, usesTable))
                : ReplayResolution.inconclusive(response, "unmapped status value at '%s'".formatted(field));
    }

    private static OptionalInt inferReplayStatus(JsonPrimitive live, CatsResponse savedResponse, FieldMatch recorded, boolean usesTable) {
        if (recorded == null) {
            return usesTable ? OptionalInt.empty() : parseDirectHttpStatus(live);
        }
        JsonPrimitive saved = recorded.value().getAsJsonPrimitive();
        int savedCode = savedResponse.getResponseCode();
        String savedKey = valueKey(saved);
        if (ResponseStatusMappingConfig.isValidHttpStatus(savedCode)
                && (savedKey.equals(live.getAsString()) || savedKey.equals(valueKey(live)))) {
            return OptionalInt.of(savedCode);
        }
        return usesTable || usesCustomVocabulary(saved, savedCode) ? OptionalInt.empty() : parseDirectHttpStatus(live);
    }

    private static String valueKey(JsonPrimitive value) {
        String raw = value.getAsString().strip();
        return value.isNumber() ? parseExactIntegral(raw).map(String::valueOf).orElse(raw) : raw;
    }

    private static FieldMatch recordedField(CatsResponse saved, String field) {
        if (!hasRecordedMapping(saved)) {
            return null;
        }
        JsonElement body = resolveJsonBody(saved);
        FieldMatch recorded = findField(body, saved.getStatusMappedFrom());
        if (recorded == null || !recorded.value().isJsonPrimitive()) {
            return null;
        }
        // Compare both selectors on the recorded body to distinguish aliases from an explicit change of field.
        FieldMatch selected = findField(body, field);
        return selected != null && recorded.location().equals(selected.location()) ? recorded : null;
    }

    /**
     * {@code true} when the saved field value is not itself the saved HTTP status (e.g. {@code "E42"} mapped to 400),
     * so other live values of that same field cannot be read as HTTP statuses without the original {@code values}.
     */
    private static boolean usesCustomVocabulary(JsonPrimitive value, int code) {
        return parseDirectHttpStatus(value).orElse(-1) != code;
    }

    private static boolean isConfigured(ResponseStatusMappingConfig config) {
        return config != null && config.isEnabled();
    }

    /**
     * Whether the live wire status is eligible for mapping. An explicit configuration supplies the allowed statuses.
     * A mapping inferred from a saved response applies on 2XX and on the recorded wire status.
     *
     * @param savedResponse     the saved response from the original report test case
     * @param configuredMapping optional explicit response status mapping configuration
     * @param wireStatus         status received from the live server
     * @return {@code true} when the live response body must be captured for replay resolution
     */
    public static boolean needsLiveBody(CatsResponse savedResponse, ResponseStatusMappingConfig configuredMapping,
                                        int wireStatus) {
        if (isConfigured(configuredMapping)) {
            return configuredMapping.matchesWireStatus(wireStatus);
        }
        return hasRecordedMapping(savedResponse)
                && ResponseStatusMappingConfig.isValidHttpStatus(wireStatus)
                && (ResponseCodeFamily.is2xxCode(wireStatus) || savedResponse.effectiveWireResponseCode() == wireStatus);
    }

    /**
     * A saved status was read from a body field. Replay also records the field when the mapped status equals the
     * wire status, so an exported replay keeps checking it.
     */
    public static boolean hasRecordedMapping(CatsResponse savedResponse) {
        return savedResponse != null && StringUtils.isNotBlank(savedResponse.getStatusMappedFrom());
    }

    private static CatsResponse withMappedStatus(CatsResponse response, int mappedCode, String field, boolean usesTable) {
        return response.toBuilder()
                .responseCode(mappedCode)
                .wireResponseCode(response.getResponseCode())
                .statusMappingUsesTable(usesTable ? Boolean.TRUE : null)
                .statusMappedFrom(field)
                .build();
    }

    private static JsonElement resolveJsonBody(CatsResponse response) {
        if (response == null) {
            return null;
        }
        String rawBody = response.getBody();
        if (rawBody != null) {
            return parseStrictJsonContainer(rawBody);
        }
        JsonElement jsonBody = response.getJsonBody();
        if (jsonBody != null && (jsonBody.isJsonObject() || jsonBody.isJsonArray())
                && (!isNotAJsonEnvelope(jsonBody) || hasRecordedMapping(response))) {
            return jsonBody;
        }
        return null;
    }

    private static JsonElement parseStrictJsonContainer(String rawBody) {
        if (!isJsonContainerString(rawBody)) {
            return null;
        }
        try (JsonReader reader = new JsonReader(new StringReader(rawBody))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement parsed = JsonParser.parseReader(reader);
            if (parsed == null || (!parsed.isJsonObject() && !parsed.isJsonArray())) {
                return null;
            }
            return reader.peek() == JsonToken.END_DOCUMENT ? parsed : null;
        } catch (IOException | JsonParseException _) {
            return null;
        }
    }

    private static boolean isEligible(CatsResponse response, ResponseStatusMappingConfig config) {
        return response != null && config != null && config.isEnabled()
                && config.matchesWireStatus(response.getResponseCode()) && !response.isBodyTruncated();
    }

    private static boolean isSuccessfulHead(CatsResponse response) {
        return HttpMethod.HEAD.name().equalsIgnoreCase(response.getHttpMethod()) && ResponseCodeFamily.is2xxCode(response.getResponseCode());
    }

    private static boolean isJsonContainerString(String rawBody) {
        String trimmed = rawBody.stripLeading();
        return trimmed.startsWith("{") || trimmed.startsWith("[");
    }

    private static boolean isNotAJsonEnvelope(JsonElement jsonBody) {
        return jsonBody.isJsonObject()
                && jsonBody.getAsJsonObject().size() == 1
                && jsonBody.getAsJsonObject().has("notAJson");
    }

    private static String normalizePath(String fieldPath) {
        String normalized = fieldPath.strip();
        if (normalized.startsWith("$.")) {
            normalized = normalized.substring(2);
        } else if (normalized.startsWith("$[")) {
            normalized = normalized.substring(1);
        }
        return normalized.replace('#', '.');
    }

    private static FieldMatch findField(JsonElement current, String field) {
        String path = normalizePath(field);
        if (current == null || current.isJsonNull() || path.isEmpty()) {
            return null;
        }
        if (current.isJsonObject() && current.getAsJsonObject().has(path)) {
            return new FieldMatch(current.getAsJsonObject().get(path), List.of(path));
        }
        List<Object> location = new ArrayList<>();
        JsonElement node = current;
        for (String segment : path.split("\\.", -1)) {
            node = stepIntoSegment(node, segment, location);
            if (node == null) {
                return null;
            }
        }
        return new FieldMatch(node, List.copyOf(location));
    }

    private static JsonElement stepIntoSegment(JsonElement node, String segment, List<Object> location) {
        if (segment.isEmpty()) {
            return null;
        }
        int bracket = segment.indexOf('[');
        if (bracket >= 0) {
            return stepIntoIndexedSegment(node, segment, bracket, location);
        }
        if (node.isJsonObject()) {
            return objectField(node, segment, location);
        }
        return node.isJsonArray() ? arrayElement(node.getAsJsonArray(), segment, location) : null;
    }

    private static JsonElement objectField(JsonElement node, String key, List<Object> location) {
        location.add(key);
        return node.getAsJsonObject().get(key);
    }

    private static JsonElement stepIntoIndexedSegment(JsonElement node, String segment, int firstBracket, List<Object> location) {
        JsonElement current = node;
        if (firstBracket > 0) {
            if (!current.isJsonObject()) {
                return null;
            }
            current = objectField(current, segment.substring(0, firstBracket), location);
        }
        int pos = firstBracket;
        while (current != null && pos < segment.length()) {
            int close = segment.indexOf(']', pos);
            if (segment.charAt(pos) != '[' || close < 0 || !current.isJsonArray()) {
                return null;
            }
            current = arrayElement(current.getAsJsonArray(), segment.substring(pos + 1, close), location);
            pos = close + 1;
        }
        return current;
    }

    private static JsonElement arrayElement(JsonArray array, String indexText, List<Object> location) {
        try {
            int index = Integer.parseInt(indexText);
            if (index < 0 || index >= array.size()) {
                return null;
            }
            location.add(index);
            return array.get(index);
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static OptionalInt resolveStatusCode(JsonPrimitive primitive, Map<String, Integer> valueMap) {
        OptionalInt mapped = lookupMappedValue(primitive, valueMap);
        return mapped.isPresent() ? mapped : parseDirectHttpStatus(primitive);
    }

    private static OptionalInt lookupMappedValue(JsonPrimitive primitive, Map<String, Integer> valueMap) {
        Integer mapped = Optional.ofNullable(valueMap.get(primitive.getAsString()))
                .orElseGet(() -> valueMap.get(valueKey(primitive)));
        return mapped == null ? OptionalInt.empty() : OptionalInt.of(mapped);
    }

    private static OptionalInt parseDirectHttpStatus(JsonPrimitive primitive) {
        String text = primitive.getAsString().strip();
        if (primitive.isBoolean() || (primitive.isString() && !THREE_DIGITS.matcher(text).matches())) {
            return OptionalInt.empty();
        }
        return parseExactIntegral(text)
                .filter(ResponseStatusMappingConfig::isValidHttpStatus)
                .map(OptionalInt::of)
                .orElse(OptionalInt.empty());
    }

    private static Optional<Integer> parseExactIntegral(String numberText) {
        try {
            BigDecimal decimal = new BigDecimal(numberText.strip());
            return Optional.of(decimal.intValueExact());
        } catch (NumberFormatException | ArithmeticException _) {
            return Optional.empty();
        }
    }
}
