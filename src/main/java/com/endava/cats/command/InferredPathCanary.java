package com.endava.cats.command;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.google.common.base.Splitter;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.swagger.v3.oas.models.OpenAPI;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Fingerprints responses from guaranteed non-existent sibling canary paths to filter out soft-404s,
 * SPA HTML fallbacks, and default framework catch-all responses during Wave 5 discovery.
 */
final class InferredPathCanary {
    static final String CANARY_SEGMENT = "__cats_nonexistent_probe_9f3a__";

    private static final int MAX_PLAIN_FINGERPRINT_LEN = 256;
    private static final Pattern HTML_TITLE_PATTERN = Pattern.compile("<title[^>]*>(.*?)</title>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Set<String> VOLATILE_JSON_KEYS = Set.of(
            "timestamp", "time", "date", "path", "uri", "url", "instance",
            "requestid", "request_id", "traceid", "trace_id", "correlationid", "correlation_id", "spanid");

    record CanaryBaseline(int statusCode, String mediaType, String bodyFingerprint, boolean html,
                          Set<HttpMethod> allowedMethods) {
        CanaryBaseline {
            allowedMethods = allowedMethods == null ? Set.of() : Set.copyOf(allowedMethods);
        }

        boolean is2xx() {
            return ResponseCodeFamily.is2xxCode(statusCode);
        }

        boolean is5xx() {
            return ResponseCodeFamily.is5xxCode(statusCode);
        }
    }

    private InferredPathCanary() {
        // Utility class
    }

    static String buildSiblingCanaryPath(String candidatePath) {
        List<String> segments = UndocumentedPathInferrer.splitSegments(candidatePath);
        if (segments.size() <= 1) {
            return "/" + CANARY_SEGMENT;
        }
        return "/" + String.join("/", segments.subList(0, segments.size() - 1)) + "/" + CANARY_SEGMENT;
    }

    static CanaryBaseline fromResponse(CatsResponse response, String probedPath) {
        if (response == null) {
            return new CanaryBaseline(404, "", "", false, Set.of());
        }
        String mediaType = normalizeMediaType(response.getResponseContentType());
        boolean html = isHtmlResponse(mediaType, response.getBody());
        String fingerprint = fingerprintBody(response.getBody(), probedPath, html);
        return new CanaryBaseline(response.getResponseCode(), mediaType, fingerprint, html,
                parseAllowMethods(response.getHeaders()));
    }

    static boolean matchesCanary(CatsResponse candidate, String candidatePath, CanaryBaseline canary) {
        if (candidate == null || canary == null) {
            return false;
        }
        int status = candidate.getResponseCode();
        if (status == 404 && canary.statusCode() == 404) {
            return true;
        }
        if (status != canary.statusCode()) {
            return false;
        }
        String candidateMedia = normalizeMediaType(candidate.getResponseContentType());
        boolean candidateHtml = isHtmlResponse(candidateMedia, candidate.getBody());
        if (ResponseCodeFamily.is2xxCode(status) && candidateHtml && canary.html()) {
            return true;
        }
        String candidateFingerprint = fingerprintBody(candidate.getBody(), candidatePath, candidateHtml);
        return candidateMedia.equals(canary.mediaType()) && candidateFingerprint.equals(canary.bodyFingerprint());
    }

    static boolean isUnexpectedHtmlFallback(CatsResponse response, boolean contractProducesHtml) {
        if (response == null || contractProducesHtml || !ResponseCodeFamily.is2xxCode(response.getResponseCode())) {
            return false;
        }
        return isHtmlResponse(normalizeMediaType(response.getResponseContentType()), response.getBody());
    }

    static boolean contractDeclaresHtmlResponses(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return false;
        }
        return openAPI.getPaths().values().stream()
                .filter(item -> item != null && item.readOperations() != null)
                .flatMap(item -> item.readOperations().stream())
                .filter(op -> op != null && op.getResponses() != null)
                .flatMap(op -> op.getResponses().entrySet().stream())
                .filter(entry -> entry.getKey() != null && entry.getKey().startsWith("2"))
                .filter(entry -> entry.getValue() != null && entry.getValue().getContent() != null)
                .flatMap(entry -> entry.getValue().getContent().keySet().stream())
                .anyMatch(ct -> ct != null && ct.toLowerCase(Locale.ROOT).contains("text/html"));
    }

    static Set<HttpMethod> parseAllowMethods(List<KeyValuePair<String, String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return Set.of();
        }
        Set<HttpMethod> methods = new LinkedHashSet<>();
        headers.stream()
                .filter(h -> h != null && "Allow".equalsIgnoreCase(h.getKey()) && StringUtils.isNotBlank(h.getValue()))
                .flatMap(h -> Splitter.on(',').trimResults().omitEmptyStrings().splitToStream(h.getValue()))
                .map(HttpMethod::fromString)
                .flatMap(Optional::stream)
                .filter(method -> method != HttpMethod.OPTIONS && method != HttpMethod.HEAD && method != HttpMethod.TRACE)
                .forEach(methods::add);
        return Set.copyOf(methods);
    }

    static String normalizeMediaType(String contentType) {
        if (StringUtils.isBlank(contentType)) {
            return "";
        }
        int semicolon = contentType.indexOf(';');
        String base = semicolon >= 0 ? contentType.substring(0, semicolon) : contentType;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isHtmlResponse(String normalizedMediaType, String body) {
        if (normalizedMediaType.contains("text/html") || normalizedMediaType.contains("application/xhtml")) {
            return true;
        }
        String trimmed = body == null ? "" : body.trim().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("<!doctype html") || trimmed.startsWith("<html");
    }

    private static String fingerprintBody(String body, String probedPath, boolean html) {
        if (StringUtils.isBlank(body)) {
            return "";
        }
        if (html) {
            return fingerprintHtml(body, probedPath);
        }
        if (JsonUtils.isValidJson(body)) {
            JsonElement element = JsonUtils.parseAsJsonElement(body);
            if (element != null && element.isJsonObject()) {
                return fingerprintJsonObject(element.getAsJsonObject(), probedPath);
            }
        }
        String sanitized = stripPathEcho(body.trim(), probedPath);
        return sanitized.length() > MAX_PLAIN_FINGERPRINT_LEN
                ? sanitized.substring(0, MAX_PLAIN_FINGERPRINT_LEN) : sanitized;
    }

    private static String fingerprintHtml(String body, String probedPath) {
        Matcher matcher = HTML_TITLE_PATTERN.matcher(body);
        String title = matcher.find() ? stripPathEcho(matcher.group(1).trim(), probedPath) : "";
        int lengthBucket = body.length() / 64;
        return "html:" + title + ":" + lengthBucket;
    }

    private static String fingerprintJsonObject(JsonObject object, String probedPath) {
        TreeMap<String, String> stable = new TreeMap<>();
        for (String key : object.keySet()) {
            String lower = key.toLowerCase(Locale.ROOT);
            if (VOLATILE_JSON_KEYS.contains(lower)) {
                stable.put(lower, "<volatile>");
            } else {
                JsonElement val = object.get(key);
                String repr = val != null && val.isJsonPrimitive()
                        ? stripPathEcho(val.getAsString(), probedPath) : "<complex>";
                stable.put(lower, repr);
            }
        }
        return stable.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(";"));
    }

    private static String stripPathEcho(String value, String probedPath) {
        if (StringUtils.isBlank(value) || StringUtils.isBlank(probedPath)) {
            return value == null ? "" : value;
        }
        String stripped = value.replace(probedPath, "<path>").replace(CANARY_SEGMENT, "<path>");
        String lastSegment = UndocumentedPathInferrer.splitSegments(probedPath).stream()
                .reduce((_, second) -> second).orElse("");
        return StringUtils.isNotBlank(lastSegment) && !lastSegment.contains("{")
                ? stripped.replace(lastSegment, "<seg>") : stripped;
    }
}
