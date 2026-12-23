package com.endava.cats.report.har;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.HttpRedirectHandler;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.report.har.HarModels.HarArchive;
import com.endava.cats.report.har.HarModels.HarCatsMetadata;
import com.endava.cats.report.har.HarModels.HarContent;
import com.endava.cats.report.har.HarModels.HarCreator;
import com.endava.cats.report.har.HarModels.HarEntry;
import com.endava.cats.report.har.HarModels.HarLog;
import com.endava.cats.report.har.HarModels.HarNameValue;
import com.endava.cats.report.har.HarModels.HarPostData;
import com.endava.cats.report.har.HarModels.HarRequest;
import com.endava.cats.report.har.HarModels.HarResponse;
import com.endava.cats.report.har.HarModels.HarTimings;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import com.google.gson.stream.JsonWriter;
import okhttp3.HttpUrl;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.Writer;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Builds and streams spec-compliant HTTP Archive (HAR 1.2) files from CATS test cases.
 */
public final class HarArchiveBuilder {
    private static final String CREATOR_NAME = "CATS";
    private static final String HTTP_VERSION = "HTTP/1.1";
    private static final String DEFAULT_MIME_TYPE = "application/json";
    private static final String TRANSPORT_ERROR_TEXT = "Connection/Transport Error";
    private static final Gson HAR_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private HarArchiveBuilder() {
    }

    /**
     * Builds an in-memory HAR 1.2 archive from the given test cases, skipping offline tests with no HTTP exchange.
     */
    public static HarArchive build(List<CatsTestCase> testCases, String appVersion, ReportingArguments reportingArguments) {
        List<HarEntry> entries = Optional.ofNullable(testCases).orElse(List.of()).stream()
                .flatMap(tc -> toEntries(tc, reportingArguments).stream())
                .toList();
        HarCreator creator = new HarCreator(CREATOR_NAME, StringUtils.defaultIfBlank(appVersion, "1.0.0"));
        return new HarArchive(new HarLog(HarModels.HAR_VERSION, creator, entries));
    }

    /**
     * Serializes a {@link HarArchive} to pretty-printed JSON.
     */
    public static String toJson(HarArchive archive) {
        return HAR_GSON.toJson(archive);
    }

    /**
     * Streams a HAR 1.2 archive directly to {@code out}, processing one {@link CatsTestCase} at a time in O(1) heap.
     */
    public static void writeStreaming(Writer out, Stream<CatsTestCase> testCases,
                                      String appVersion, ReportingArguments reportingArguments) throws IOException {
        try (JsonWriter writer = HAR_GSON.newJsonWriter(out)) {
            writer.beginObject();
            writer.name("log");
            writer.beginObject();
            writer.name("version").value(HarModels.HAR_VERSION);
            writer.name("creator");
            HAR_GSON.toJson(new HarCreator(CREATOR_NAME, StringUtils.defaultIfBlank(appVersion, "1.0.0")), HarCreator.class, writer);
            writer.name("entries");
            writer.beginArray();
            for (CatsTestCase tc : (Iterable<CatsTestCase>) testCases::iterator) {
                for (HarEntry entry : toEntries(tc, reportingArguments)) {
                    HAR_GSON.toJson(entry, HarEntry.class, writer);
                }
            }
            writer.endArray();
            writer.endObject();
            writer.endObject();
        }
    }

    /**
     * Converts a {@link CatsTestCase} to one or more {@link HarEntry} records, emitting intermediate redirect hops
     * before the final resolved exchange when {@link CatsResponse#hasRedirectChain()} is true.
     */
    public static List<HarEntry> toEntries(CatsTestCase testCase, ReportingArguments reportingArguments) {
        if (!hasHttpExchange(testCase)) {
            return List.of();
        }
        CatsResponse response = testCase.getResponse();
        if (response == null || !response.hasRedirectChain()) {
            return toEntry(testCase, reportingArguments).map(List::of).orElse(List.of());
        }
        ReportingArguments effectiveArgs = reportingArguments != null ? reportingArguments : new ReportingArguments();
        CatsRequest request = testCase.getRequest();
        String startedDateTime = toIso8601Utc(request.getTimestamp());
        HarCatsMetadata hopMetadata = buildMetadata(testCase, false);
        HarCatsMetadata finalMetadata = buildMetadata(testCase, true);
        List<HarEntry> entries = new ArrayList<>(response.getRedirectChain().size() + 1);
        CatsRequest currentRequest = request;
        for (RedirectHop hop : response.getRedirectChain()) {
            entries.add(buildRedirectHopEntry(hop, currentRequest, startedDateTime, hopMetadata, effectiveArgs));
            String nextUrl = resolveRedirectTarget(hop.fromUrl(), hop.location());
            boolean rewriteToGet = HttpRedirectHandler.shouldRewriteToGet(hop.method(), hop.statusCode());
            String nextMethod = rewriteToGet ? "GET" : hop.method();
            currentRequest = buildHopRequest(currentRequest, nextMethod, nextUrl, !rewriteToGet);
        }
        long timeMs = Math.max(0L, response.getResponseTimeInMs());
        entries.add(new HarEntry(startedDateTime, timeMs, buildRequest(currentRequest, effectiveArgs),
                buildResponse(response, effectiveArgs), Map.of(), new HarTimings(0L, timeMs, 0L), finalMetadata));
        return List.copyOf(entries);
    }

    private static HarEntry buildRedirectHopEntry(RedirectHop hop, CatsRequest hopRequest, String startedDateTime,
                                                  HarCatsMetadata metadata, ReportingArguments reportingArguments) {
        String rawLocation = StringUtils.defaultString(hop.location());
        String maskedLocation = reportingArguments.shouldMaskHeader("Location") && StringUtils.isNotBlank(rawLocation)
                ? SensitiveDataPolicy.REDACTED
                : SensitiveDataPolicy.maskUrlPreservingPathForDisplay(rawLocation, reportingArguments);
        List<HarNameValue> respHeaders = StringUtils.isBlank(maskedLocation)
                ? List.of() : List.of(new HarNameValue("Location", maskedLocation));
        HarResponse hopResponse = new HarResponse(hop.statusCode(), reasonPhrase(hop.statusCode()), HTTP_VERSION,
                List.of(), respHeaders, new HarContent(0L, DEFAULT_MIME_TYPE, ""), maskedLocation, -1, 0L);
        return new HarEntry(startedDateTime, 0L, buildRequest(hopRequest, reportingArguments),
                hopResponse, Map.of(), new HarTimings(0L, 0L, 0L), metadata);
    }

    private static CatsRequest buildHopRequest(CatsRequest original, String method, String url, boolean keepBody) {
        List<KeyValuePair<String, Object>> hopHeaders = keepBody || original.getHeaders() == null
                ? original.getHeaders()
                : original.getHeaders().stream()
                        .filter(h -> h.getKey() == null
                                || (!"Content-Type".equalsIgnoreCase(h.getKey())
                                && !"Content-Length".equalsIgnoreCase(h.getKey())
                                && !"Transfer-Encoding".equalsIgnoreCase(h.getKey())))
                        .toList();
        return original.toBuilder()
                .httpMethod(method)
                .url(url)
                .headers(hopHeaders)
                .rawRequestTarget(null)
                .payload(keepBody ? original.getPayload() : null)
                .encodedBody(keepBody ? original.getEncodedBody() : null)
                .omitRequestBody(!keepBody || original.isOmitRequestBody())
                .sendBody(keepBody && original.isSendBody())
                .build();
    }

    private static String resolveRedirectTarget(String fromUrl, String location) {
        if (StringUtils.isBlank(location)) {
            return fromUrl;
        }
        HttpUrl base = HttpUrl.parse(fromUrl);
        if (base != null) {
            HttpUrl resolved = base.resolve(location.trim());
            if (resolved != null) {
                return resolved.toString();
            }
        }
        return location.trim();
    }

    private static HarCatsMetadata buildMetadata(CatsTestCase testCase, boolean includeMappedStatus) {
        CatsResponse response = testCase.getResponse();
        boolean remapped = includeMappedStatus && response != null && response.isStatusRemapped();
        Integer effectiveStatus = remapped ? response.getResponseCode() : null;
        String mappedFrom = remapped && StringUtils.isNotBlank(response.getStatusMappedFrom())
                ? response.getStatusMappedFrom() : null;
        return new HarCatsMetadata(
                StringUtils.defaultString(testCase.getTestId()),
                StringUtils.defaultString(testCase.getFuzzer()),
                StringUtils.defaultString(testCase.getResult()),
                StringUtils.defaultString(testCase.getResultReason()),
                StringUtils.isBlank(testCase.getIdentity()) ? null : testCase.getIdentity(),
                effectiveStatus,
                mappedFrom);
    }

    /**
     * Converts a single {@link CatsTestCase} to a {@link HarEntry}, or empty if no HTTP exchange was recorded.
     */
    public static Optional<HarEntry> toEntry(CatsTestCase testCase, ReportingArguments reportingArguments) {
        if (!hasHttpExchange(testCase)) {
            return Optional.empty();
        }
        ReportingArguments effectiveArgs = reportingArguments != null ? reportingArguments : new ReportingArguments();
        CatsRequest request = testCase.getRequest();
        CatsResponse response = testCase.getResponse();

        String startedDateTime = toIso8601Utc(request.getTimestamp());
        long timeMs = response != null ? Math.max(0L, response.getResponseTimeInMs()) : 0L;
        HarRequest harRequest = buildRequest(request, effectiveArgs);
        HarResponse harResponse = buildResponse(response, effectiveArgs);
        HarTimings timings = new HarTimings(0L, timeMs, 0L);
        HarCatsMetadata metadata = buildMetadata(testCase, true);

        return Optional.of(new HarEntry(startedDateTime, timeMs, harRequest, harResponse, Map.of(), timings, metadata));
    }

    static boolean hasHttpExchange(CatsTestCase testCase) {
        if (testCase == null || testCase.getRequest() == null) {
            return false;
        }
        String method = testCase.getRequest().getHttpMethod();
        String url = testCase.getRequest().getUrl();
        if (StringUtils.isAnyBlank(method, url)) {
            return false;
        }
        String trimmedMethod = method.trim();
        String trimmedUrl = url.trim();
        if ("####".equals(trimmedMethod) || "N/A".equalsIgnoreCase(trimmedMethod)) {
            return false;
        }
        String lowerUrl = trimmedUrl.toLowerCase(Locale.ROOT);
        return !"####".equals(trimmedUrl) && !isSyntheticEmptyUrl(lowerUrl);
    }

    private static boolean isSyntheticEmptyUrl(String lowerUrl) {
        return "http://empty".equals(lowerUrl)
                || "https://empty".equals(lowerUrl)
                || lowerUrl.startsWith("http://empty/")
                || lowerUrl.startsWith("https://empty/")
                || lowerUrl.startsWith("http://empty?")
                || lowerUrl.startsWith("https://empty?");
    }

    private static HarRequest buildRequest(CatsRequest request, ReportingArguments reportingArguments) {
        String method = request.getHttpMethod().trim().toUpperCase(Locale.ROOT);
        String effectiveUrl = request.effectiveUrl().trim();
        String maskedUrl = StringUtils.isNotBlank(request.getRawRequestTarget())
                ? SensitiveDataPolicy.maskUrlPreservingPathForDisplay(effectiveUrl, reportingArguments)
                : SensitiveDataPolicy.maskUrlForDisplay(effectiveUrl, reportingArguments);
        List<HarNameValue> headers = maskRequestHeaders(request.getHeaders(), reportingArguments);
        List<HarNameValue> queryString = parseQueryString(maskedUrl);
        String rawPayload = extractRequestPayload(request, method);
        String payload = maskBody(rawPayload, reportingArguments, true);
        HarPostData postData = null;
        long bodySize = 0L;
        if (StringUtils.isNotBlank(payload)) {
            String mimeType = findHeaderValue(headers, "Content-Type").orElse(DEFAULT_MIME_TYPE);
            postData = new HarPostData(mimeType, payload);
            bodySize = payload.getBytes(StandardCharsets.UTF_8).length;
        }
        return new HarRequest(method, maskedUrl, HTTP_VERSION, List.of(), headers, queryString, postData, -1, bodySize);
    }

    private static String extractRequestPayload(CatsRequest request, String method) {
        String payload = request.getPayload();
        if (StringUtils.isBlank(payload)) {
            return null;
        }
        boolean bodyMethod = HttpMethod.fromString(method).map(HttpMethod::requiresBody).orElse(false);
        if (!bodyMethod && !request.isSendBody() && "{}".equals(payload.trim())) {
            return null;
        }
        return payload;
    }

    private static HarResponse buildResponse(CatsResponse response, ReportingArguments reportingArguments) {
        if (response == null) {
            HarContent emptyContent = new HarContent(0L, DEFAULT_MIME_TYPE, "");
            return new HarResponse(0, "", HTTP_VERSION, List.of(), List.of(), emptyContent, "", -1, 0L);
        }
        int rawCode = CatsResponse.wireCode(response);
        boolean synthetic9xx = rawCode >= 900 && rawCode < 1000;
        int status = (synthetic9xx || rawCode <= 0) ? 0 : rawCode;
        String statusText = synthetic9xx ? TRANSPORT_ERROR_TEXT : reasonPhrase(status);

        List<HarNameValue> headers = maskResponseHeaders(response.getHeaders(), reportingArguments);
        String body = maskBody(extractResponseBody(response), reportingArguments, false);
        long bodySize = body.getBytes(StandardCharsets.UTF_8).length;
        String mimeType = resolveResponseMimeType(response, headers);
        String redirectUrl = (status >= 300 && status < 400)
                ? findHeaderValue(headers, "Location").orElse("")
                : "";

        HarContent content = new HarContent(bodySize, mimeType, body);
        return new HarResponse(status, statusText, HTTP_VERSION, List.of(), headers, content, redirectUrl, -1, bodySize);
    }

    private static String extractResponseBody(CatsResponse response) {
        if (response.getBody() != null) {
            return response.getBody();
        }
        JsonElement jsonBody = response.getJsonBody();
        if (jsonBody != null && !jsonBody.isJsonNull()) {
            return jsonBody.toString();
        }
        return "";
    }

    private static String maskBody(String body, ReportingArguments reportingArguments, boolean requestSide) {
        if (StringUtils.isBlank(body) || reportingArguments.isShowSecrets()) {
            return body;
        }
        String masked = requestSide
                ? SensitiveDataPolicy.maskPayloadForDisplay(body, reportingArguments)
                : SensitiveDataPolicy.maskResponseBodyForDisplay(body, reportingArguments);
        Set<String> explicitMasks = reportingArguments.getExplicitFieldMasks();
        String trimmed = masked.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return maskSensitiveJsonBody(masked, explicitMasks, requestSide);
        }
        if (requestSide && SensitiveDataPolicy.looksLikeFormUrlEncoded(trimmed)) {
            return maskSensitiveFormBody(masked, explicitMasks);
        }
        return masked;
    }

    private static String maskSensitiveJsonBody(String json, Set<String> explicitMasks, boolean requestSide) {
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (maskSensitiveJsonElement(parsed, "", explicitMasks, requestSide)) {
                return JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(parsed);
            }
        } catch (JsonSyntaxException _) {
            // Preserve malformed fuzzer payloads unchanged.
        }
        return json;
    }

    private static boolean maskSensitiveJsonElement(JsonElement element, String parentPath,
                                                    Set<String> explicitMasks, boolean requestSide) {
        if (element instanceof JsonObject obj) {
            return maskSensitiveJsonObject(obj, parentPath, explicitMasks, requestSide);
        }
        if (element instanceof JsonArray arr) {
            return maskSensitiveJsonArray(arr, parentPath, false, explicitMasks, requestSide);
        }
        return false;
    }

    private static boolean maskSensitiveJsonObject(JsonObject obj, String parentPath,
                                                   Set<String> explicitMasks, boolean requestSide) {
        boolean modified = false;
        for (String key : new ArrayList<>(obj.keySet())) {
            String fieldPath = parentPath.isEmpty() ? key : parentPath + "#" + key;
            JsonElement child = obj.get(key);
            boolean sensitive = isSensitiveField(key, fieldPath, explicitMasks);
            if (isMaskableStringPrimitive(child) && sensitive) {
                obj.add(key, new JsonPrimitive(sensitiveFieldReplacement(fieldPath, requestSide)));
                modified = true;
            } else if (child instanceof JsonArray arr) {
                modified |= maskSensitiveJsonArray(arr, fieldPath, sensitive, explicitMasks, requestSide);
            } else {
                modified |= maskSensitiveJsonElement(child, fieldPath, explicitMasks, requestSide);
            }
        }
        return modified;
    }

    private static boolean maskSensitiveJsonArray(JsonArray arr, String parentPath, boolean sensitiveKey,
                                                  Set<String> explicitMasks, boolean requestSide) {
        boolean modified = false;
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (isMaskableStringPrimitive(item) && sensitiveKey) {
                arr.set(i, new JsonPrimitive(sensitiveFieldReplacement(parentPath, requestSide)));
                modified = true;
            } else {
                modified |= maskSensitiveJsonElement(item, parentPath, explicitMasks, requestSide);
            }
        }
        return modified;
    }

    private static boolean isMaskableStringPrimitive(JsonElement element) {
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
            return false;
        }
        String value = primitive.getAsString();
        return StringUtils.isNotBlank(value) && !isAlreadyMasked(value);
    }

    private static String sensitiveFieldReplacement(String fieldPath, boolean requestSide) {
        return requestSide
                ? SensitiveDataPolicy.placeholder(SensitiveDataPolicy.fieldEnvironmentVariable(fieldPath))
                : SensitiveDataPolicy.REDACTED;
    }

    private static String maskSensitiveFormBody(String formBody, Set<String> explicitMasks) {
        String[] pairs = formBody.split("&", -1);
        List<String> out = new ArrayList<>(pairs.length);
        boolean modified = false;
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String rawKey = pair.substring(0, eq);
                String rawVal = pair.substring(eq + 1);
                String decodedKey = safeUrlDecode(rawKey);
                String decodedVal = safeUrlDecode(rawVal);
                if (isSensitiveField(decodedKey, decodedKey, explicitMasks)
                        && StringUtils.isNotBlank(decodedVal) && !isAlreadyMasked(decodedVal)) {
                    String replacement = SensitiveDataPolicy.placeholder(SensitiveDataPolicy.fieldEnvironmentVariable(decodedKey));
                    out.add(rawKey + "=" + replacement);
                    modified = true;
                    continue;
                }
            }
            out.add(pair);
        }
        return modified ? String.join("&", out) : formBody;
    }

    private static boolean isSensitiveField(String key, String fieldPath, Set<String> explicitMasks) {
        if (SensitiveDataPolicy.isSensitiveHeader(key, Set.of(), false)) {
            return true;
        }
        return explicitMasks.stream().anyMatch(mask -> SensitiveDataPolicy.matchesFieldMask(fieldPath, mask));
    }

    private static String resolveResponseMimeType(CatsResponse response, List<HarNameValue> headers) {
        return findHeaderValue(headers, "Content-Type")
                .orElseGet(() -> fallbackResponseMimeType(response));
    }

    private static String fallbackResponseMimeType(CatsResponse response) {
        String contentType = response.getResponseContentType();
        if (StringUtils.isNotBlank(contentType) && !CatsResponse.unknownContentType().equalsIgnoreCase(contentType)) {
            return contentType;
        }
        return DEFAULT_MIME_TYPE;
    }

    private static List<HarNameValue> maskRequestHeaders(List<KeyValuePair<String, Object>> headers,
                                                         ReportingArguments reportingArguments) {
        return Optional.ofNullable(headers).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .filter(h -> StringUtils.isNotBlank(h.getKey()))
                .map(h -> maskRequestHeader(h, reportingArguments))
                .toList();
    }

    private static HarNameValue maskRequestHeader(KeyValuePair<String, Object> header,
                                                  ReportingArguments reportingArguments) {
        String name = header.getKey();
        String rawValue = header.getValue() == null ? "" : String.valueOf(header.getValue());
        if (isAlreadyMasked(rawValue) || !reportingArguments.shouldMaskHeader(name)) {
            return new HarNameValue(name, rawValue);
        }
        String masked = SensitiveDataPolicy.placeholder(SensitiveDataPolicy.headerEnvironmentVariable(name));
        return new HarNameValue(name, masked);
    }

    private static List<HarNameValue> maskResponseHeaders(List<KeyValuePair<String, String>> headers,
                                                          ReportingArguments reportingArguments) {
        return Optional.ofNullable(headers).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .filter(h -> StringUtils.isNotBlank(h.getKey()))
                .map(h -> maskResponseHeader(h, reportingArguments))
                .toList();
    }

    private static HarNameValue maskResponseHeader(KeyValuePair<String, String> header,
                                                   ReportingArguments reportingArguments) {
        String name = header.getKey();
        String rawValue = StringUtils.defaultString(header.getValue());
        if (isAlreadyMasked(rawValue) || !reportingArguments.shouldMaskHeader(name)) {
            return new HarNameValue(name, rawValue);
        }
        return new HarNameValue(name, SensitiveDataPolicy.REDACTED);
    }

    private static boolean isAlreadyMasked(String value) {
        return SensitiveDataPolicy.REDACTED.equals(value)
                || SensitiveDataPolicy.ENV_VAR_PATTERN.matcher(value).find();
    }

    private static Optional<String> findHeaderValue(List<HarNameValue> headers, String targetName) {
        return headers.stream()
                .filter(h -> targetName.equalsIgnoreCase(h.name()))
                .map(HarNameValue::value)
                .filter(StringUtils::isNotBlank)
                .findFirst();
    }

    static List<HarNameValue> parseQueryString(String url) {
        if (StringUtils.isBlank(url)) {
            return List.of();
        }
        int qIndex = url.indexOf('?');
        if (qIndex < 0 || qIndex == url.length() - 1) {
            return List.of();
        }
        int hashIndex = url.indexOf('#', qIndex);
        String rawQuery = hashIndex >= 0 ? url.substring(qIndex + 1, hashIndex) : url.substring(qIndex + 1);
        if (rawQuery.isEmpty()) {
            return List.of();
        }
        List<HarNameValue> params = new ArrayList<>();
        for (String pair : rawQuery.split("&", -1)) {
            if (!pair.isEmpty()) {
                params.add(parseQueryPair(pair));
            }
        }
        return List.copyOf(params);
    }

    private static HarNameValue parseQueryPair(String pair) {
        int eq = pair.indexOf('=');
        if (eq < 0) {
            return new HarNameValue(safeUrlDecode(pair), "");
        }
        return new HarNameValue(safeUrlDecode(pair.substring(0, eq)), safeUrlDecode(pair.substring(eq + 1)));
    }

    private static String safeUrlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            return raw;
        }
    }

    static String toIso8601Utc(String timestamp) {
        if (StringUtils.isBlank(timestamp)) {
            return DateTimeFormatter.ISO_INSTANT.format(Instant.now());
        }
        String trimmed = timestamp.trim();
        try {
            return DateTimeFormatter.ISO_INSTANT.format(OffsetDateTime.parse(trimmed, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant());
        } catch (DateTimeParseException _) {
            // Try legacy RFC-1123 fallback
        }
        try {
            return DateTimeFormatter.ISO_INSTANT.format(OffsetDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (DateTimeParseException _) {
            return DateTimeFormatter.ISO_INSTANT.format(Instant.now());
        }
    }

    private static final Map<Integer, String> REASON_PHRASES = Map.ofEntries(
            Map.entry(200, "OK"),
            Map.entry(201, "Created"),
            Map.entry(202, "Accepted"),
            Map.entry(204, "No Content"),
            Map.entry(205, "Reset Content"),
            Map.entry(206, "Partial Content"),
            Map.entry(301, "Moved Permanently"),
            Map.entry(302, "Found"),
            Map.entry(303, "See Other"),
            Map.entry(304, "Not Modified"),
            Map.entry(307, "Temporary Redirect"),
            Map.entry(308, "Permanent Redirect"),
            Map.entry(400, "Bad Request"),
            Map.entry(401, "Unauthorized"),
            Map.entry(403, "Forbidden"),
            Map.entry(404, "Not Found"),
            Map.entry(405, "Method Not Allowed"),
            Map.entry(406, "Not Acceptable"),
            Map.entry(408, "Request Timeout"),
            Map.entry(409, "Conflict"),
            Map.entry(410, "Gone"),
            Map.entry(412, "Precondition Failed"),
            Map.entry(413, "Content Too Large"),
            Map.entry(414, "URI Too Long"),
            Map.entry(415, "Unsupported Media Type"),
            Map.entry(422, "Unprocessable Content"),
            Map.entry(426, "Upgrade Required"),
            Map.entry(429, "Too Many Requests"),
            Map.entry(500, "Internal Server Error"),
            Map.entry(501, "Not Implemented"),
            Map.entry(502, "Bad Gateway"),
            Map.entry(503, "Service Unavailable"),
            Map.entry(504, "Gateway Timeout"));

    static String reasonPhrase(int status) {
        return REASON_PHRASES.getOrDefault(status, "");
    }
}
