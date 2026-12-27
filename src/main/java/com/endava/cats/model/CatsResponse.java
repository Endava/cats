package com.endava.cats.model;

import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.ann.Exclude;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import lombok.Builder;
import lombok.Getter;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Optional;

/**
 * Model class used to hold http response details.
 */
@Builder(toBuilder = true)
@Getter
public class CatsResponse {
    private static final String UNKNOWN_MEDIA_TYPE = "unknown/unknown";
    private static final int INVALID_ERROR_CODE = 999;
    private final int responseCode;
    private final Integer wireResponseCode;
    private final String statusMappedFrom;
    // Retain table provenance without recording the application's value vocabulary in reports.
    private final Boolean statusMappingUsesTable;
    private final String httpMethod;
    private final long responseTimeInMs;
    private final long numberOfWordsInResponse;
    private final long numberOfLinesInResponse;
    private final long contentLengthInBytes;
    private final long capturedBodyBytes;
    private final long declaredContentLength;
    private final long responseBodyLimit;
    private final boolean bodyTruncated;
    private final JsonElement jsonBody;
    private final List<KeyValuePair<String, String>> headers;
    private final String responseContentType;
    private final List<RedirectHop> redirectChain;
    private final RedirectStopReason redirectStopReason;
    @Exclude
    private final String path;
    @Exclude
    private final String body;
    @Exclude
    private final String responseValidationField;
    @Exclude
    private final boolean rateLimited;
    @Exclude
    private final int rateLimitRetries;
    // The API reports its status in the body, but this response cannot have one (HEAD), so only the wire status is known.
    @Exclude
    private final boolean effectiveStatusUnknown;

    /**
     * Returns a copy of this response marked as having exhausted rate-limit retries.
     *
     * @param retries number of rate-limit retries performed
     * @return a new {@link CatsResponse} flagged as rate-limited
     */
    public CatsResponse withRateLimited(int retries) {
        return this.toBuilder()
                .rateLimited(true)
                .rateLimitRetries(retries)
                .build();
    }

    /**
     * Returns a copy of this response with its body and parsed JSON body replaced by sanitized values.
     *
     * @param sanitizedBody     the redacted response body string
     * @param sanitizedJsonBody the redacted parsed JSON element
     * @return a new {@link CatsResponse} carrying the sanitized body
     */
    public CatsResponse withSanitizedBody(String sanitizedBody, JsonElement sanitizedJsonBody) {
        return this.toBuilder()
                .body(sanitizedBody)
                .jsonBody(sanitizedJsonBody)
                .build();
    }

    /**
     * Returns the raw response text, falling back to {@code jsonBody} when {@code body} was omitted on deserialization
     * and unwrapping the report's {@code {"notAJson": "..."}} envelope for non-JSON responses.
     *
     * @return the raw response body text, or {@code ""} when absent
     */
    public String rawBody() {
        if (body != null && !body.isBlank()) {
            return body;
        }
        if (jsonBody == null || jsonBody.isJsonNull()) {
            return "";
        }
        if (jsonBody.isJsonObject() && jsonBody.getAsJsonObject().size() == 1) {
            JsonElement nonJson = jsonBody.getAsJsonObject().get("notAJson");
            if (nonJson != null && nonJson.isJsonPrimitive()) {
                return nonJson.getAsString();
            }
        }
        return jsonBody.isJsonPrimitive() ? jsonBody.getAsString() : jsonBody.toString();
    }

    /**
     * Returns a copy of this response with its redirect hops replaced by sanitized entries.
     *
     * @param sanitizedHops sanitized redirect hops
     * @return a new {@link CatsResponse} carrying the sanitized redirect chain
     */
    public CatsResponse withSanitizedRedirectChain(List<RedirectHop> sanitizedHops) {
        return this.toBuilder()
                .redirectChain(sanitizedHops)
                .build();
    }

    public List<RedirectHop> getRedirectChain() {
        return redirectChain == null ? List.of() : redirectChain;
    }

    public boolean hasRedirectChain() {
        return redirectChain != null && !redirectChain.isEmpty();
    }

    public boolean isHasRedirectChain() {
        return hasRedirectChain();
    }

    public List<String> getFormattedRedirectChain() {
        return getRedirectChain().stream().map(RedirectHop::format).toList();
    }

    public RedirectStopReason getRedirectStopReason() {
        return redirectStopReason == null ? RedirectStopReason.NONE : redirectStopReason;
    }

    public boolean isHasRedirectStopReason() {
        return getRedirectStopReason() != RedirectStopReason.NONE;
    }

    public String getRedirectStopReasonDisplay() {
        return switch (getRedirectStopReason()) {
            case NONE -> "";
            case CROSS_ORIGIN_BLOCKED -> "Cross-origin redirect blocked";
            case PROTOCOL_DOWNGRADE_BLOCKED -> "HTTPS-to-HTTP downgrade blocked";
            case MAX_REDIRECTS_EXCEEDED -> "Max redirects exceeded";
            case REDIRECT_LOOP -> "Redirect loop detected";
        };
    }

    public boolean isRedirectLimitOrLoop() {
        return getRedirectStopReason().isLimitOrLoop();
    }

    public boolean isRedirectBlocked() {
        return getRedirectStopReason().isBlocked();
    }

    public Optional<String> getLocationHeader() {
        KeyValuePair<String, String> location = getHeader("Location");
        return location == null || location.getValue() == null || location.getValue().isBlank()
                ? Optional.empty() : Optional.of(location.getValue().trim());
    }

    /**
     * Creates a CatsResponse instance with the specified parameters.
     *
     * @param code       The HTTP response code.
     * @param body       The response body.
     * @param methodType The HTTP method type.
     * @param ms         The response time in milliseconds.
     * @return A CatsResponse instance.
     */
    public static CatsResponse from(int code, String body, String methodType, long ms) {
        long bodyBytes = body.getBytes(StandardCharsets.UTF_8).length;
        return CatsResponse.builder().responseCode(code).body(body)
                .jsonBody(JsonParser.parseString(body)).httpMethod(methodType)
                .headers(Collections.emptyList()).responseTimeInMs(ms)
                .contentLengthInBytes(bodyBytes).capturedBodyBytes(bodyBytes).declaredContentLength(bodyBytes).build();
    }

    /**
     * Returns an empty response with default values.
     *
     * @return an object which can be considered empty
     */
    public static CatsResponse empty() {
        return CatsResponse.from(INVALID_ERROR_CODE, "{}", "", 0);
    }

    /**
     * Retrieves the HTTP response code as a string representation.
     *
     * @return The response code as a string.
     */
    public String responseCodeAsString() {
        return String.valueOf(this.responseCode);
    }

    /**
     * Retrieves the HTTP response code as a response range string representation.
     * The response range is determined by the first digit of the response code, followed by "XX".
     *
     * @return The response code as a response range string.
     */
    public String responseCodeAsResponseRange() {
        return responseCodeAsString().charAt(0) + "XX";
    }

    /**
     * Returns the raw wire HTTP status code received over the network before any response-body status remapping.
     *
     * @return the wire HTTP status code (same as {@link #getResponseCode()} when not remapped)
     */
    public int effectiveWireResponseCode() {
        return wireResponseCode != null ? wireResponseCode : responseCode;
    }

    /**
     * Returns the wire HTTP status code as a string.
     *
     * @return wire HTTP status code as string
     */
    public String wireResponseCodeAsString() {
        return String.valueOf(effectiveWireResponseCode());
    }

    /**
     * Returns the wire HTTP status code family range (e.g. {@code "2XX"}).
     *
     * @return wire status range
     */
    public String wireResponseCodeAsResponseRange() {
        return wireResponseCodeAsString().charAt(0) + "XX";
    }

    /**
     * Indicates whether the effective status code was remapped from a response body field.
     *
     * @return {@code true} when {@link #wireResponseCode} differs from {@link #responseCode}
     */
    public boolean isStatusRemapped() {
        return wireResponseCode != null && wireResponseCode != responseCode;
    }

    /**
     * Human-readable HTTP status display for reports and TUI (e.g. {@code "400 (wire: 200 via result.providerCode)"}
     * when remapped, or {@code "200"} otherwise).
     *
     * @return formatted status label
     */
    public String getResponseCodeDisplay() {
        if (!isStatusRemapped()) {
            return String.valueOf(responseCode);
        }
        if (statusMappedFrom != null && !statusMappedFrom.isBlank()) {
            return "%d (wire: %d via %s)".formatted(responseCode, wireResponseCode, statusMappedFrom);
        }
        return "%d (wire: %d)".formatted(responseCode, wireResponseCode);
    }

    /**
     * Finds the contract entry for the effective status, falling back to the wire status for envelopes.
     *
     * @param response observed response
     * @param codes documented response keys
     * @return the exact or range key as written in the contract
     */
    public static Optional<String> contractKey(CatsResponse response, Set<String> codes) {
        return effectiveContractKey(response, codes).or(() -> response.isStatusRemapped()
                ? matchingKey(codes, response.wireResponseCodeAsString(), response.wireResponseCodeAsResponseRange())
                : Optional.empty());
    }

    /**
     * Looks up the effective status and its response range.
     *
     * @param response observed response
     * @param codes documented response keys
     * @return the effective status key without falling back to the wire status
     */
    public static Optional<String> effectiveContractKey(CatsResponse response, Set<String> codes) {
        return matchingKey(codes, response.responseCodeAsString(), response.responseCodeAsResponseRange());
    }

    private static Optional<String> matchingKey(Set<String> codes, String code, String range) {
        if (codes.contains(code)) {
            return Optional.of(code);
        }
        return codes.stream().filter(key -> key.equalsIgnoreCase(range)).findFirst();
    }

    /**
     * Null- and mock-safe helper returning the wire HTTP status code of {@code response}.
     *
     * @param response the HTTP response
     * @return the original wire HTTP status code when remapped, otherwise {@link #getResponseCode()}
     */
    public static int wireCode(CatsResponse response) {
        if (response == null) {
            return 0;
        }
        return response.isStatusRemapped() ? response.effectiveWireResponseCode() : response.getResponseCode();
    }

    /**
     * Status used for learning resources and replaying producers. A successful transport
     * can carry an application failure in its envelope. A failed transport supplies no new resource.
     *
     * @param response the HTTP response
     * @return the effective status for a successful wire response, or the wire status otherwise
     */
    public static int resourceReuseCode(CatsResponse response) {
        int wireStatus = wireCode(response);
        return ResponseCodeFamily.is2xxCode(wireStatus) ? response.getResponseCode() : wireStatus;
    }

    /**
     * Null- and mock-safe helper returning the human-readable status display for {@code response}.
     *
     * @param response the HTTP response
     * @return the remapped display label when remapped, otherwise {@link #responseCodeAsString()}
     */
    public static String displayCode(CatsResponse response) {
        if (response == null) {
            return "";
        }
        if (response.isStatusRemapped()) {
            String display = response.getResponseCodeDisplay();
            if (display != null && !display.isBlank()) {
                return display;
            }
        }
        String asString = response.responseCodeAsString();
        return asString != null ? asString : String.valueOf(response.getResponseCode());
    }

    /**
     * Checks if the response contains a header with the specified name.
     *
     * @param name The name of the header to check.
     * @return {@code true} if the response contains a header with the specified name, {@code false} otherwise.
     */
    public boolean containsHeader(String name) {
        return headers.stream().anyMatch(header -> WordUtils.matchesAsLowerCase(header.getKey(), name));
    }

    /**
     * Retrieves the first occurrence of a header with the specified name from the response.
     *
     * @param name The name of the header to retrieve.
     * @return A key-value pair representing the header, or {@code null} if no such header is found.
     */
    public KeyValuePair<String, String> getHeader(String name) {
        return Optional.ofNullable(headers).orElse(List.of()).stream()
                .filter(header -> WordUtils.matchesAsLowerCase(header.getKey(), name))
                .findFirst()
                .orElse(null);
    }

    /**
     * Checks if the response code is a valid error code.
     *
     * @return {@code true} if the response code is not equal to the invalid error code; otherwise, {@code false}.
     */
    public boolean isValidErrorCode() {
        return this.responseCode != INVALID_ERROR_CODE;
    }

    /**
     * Checks if the response time exceeds the expected maximum response time.
     *
     * @param maxResponseTime The maximum allowed response time in milliseconds.
     * @return {@code true} if the actual response time exceeds the specified maximum response time
     * and the maximum response time is not set to zero; otherwise, {@code false}.
     */
    public boolean exceedsExpectedResponseTime(long maxResponseTime) {
        return maxResponseTime != 0 && responseTimeInMs > maxResponseTime;
    }

    /**
     * Checks if the actual content type of the response is unknown.
     * When services respond with 413, 414, 431 they might not set a content type for response.
     *
     * @return true if content type is set to {@code unknown/unknown}, false otherwise
     */
    public boolean isUnknownContentType() {
        return UNKNOWN_MEDIA_TYPE.equalsIgnoreCase(responseContentType);
    }

    public String getDeclaredContentLengthDisplay() {
        return declaredContentLength < 0 ? "unknown" : declaredContentLength + " bytes";
    }

    /**
     * Default content type when none is received from the service.
     *
     * @return a default content type when one is received from the server
     */
    public static String unknownContentType() {
        return UNKNOWN_MEDIA_TYPE;
    }

    /**
     * Maps a given IOException to a corresponding response code and message.
     *
     * @param e the exception
     * @return an {@code ExceptionalResponse} enum with response code and message
     */
    public static ExceptionalResponse getResponseByException(Exception e) {
        if (e instanceof SocketTimeoutException) {
            return ExceptionalResponse.READ_TIMEOUT;
        }
        if (e instanceof InterruptedIOException && "timeout".equalsIgnoreCase(e.getMessage())) {
            return ExceptionalResponse.CALL_TIMEOUT;
        }
        if (e instanceof IOException ioException) {
            for (ExceptionalResponse exceptionalResponse : ExceptionalResponse.values()) {
                if (exceptionContains(ioException, exceptionalResponse.messageToSearch)) {
                    return exceptionalResponse;
                }
            }
            if (e instanceof ProtocolException || e.getCause() instanceof ProtocolException) {
                return ExceptionalResponse.PROTOCOL_EXCEPTION;
            }
        }
        return ExceptionalResponse.NO_BODY;
    }

    private static boolean exceptionContains(IOException ioException, String message) {
        return Optional.ofNullable(ioException.getMessage()).orElse("").toLowerCase(Locale.ROOT).contains(message) ||
                Optional.ofNullable(ioException.getCause()).map(Throwable::getMessage).orElse("").toLowerCase(Locale.ROOT).contains(message) ||
                Arrays.stream(ioException.getSuppressed()).anyMatch(t -> t.getMessage().toLowerCase(Locale.ROOT).contains(message));
    }

    public enum ExceptionalResponse {
        EMPTY_BODY(952, "unexpected end of stream", """
                {"notAJson": "empty reply from server"}
                """),
        CONNECTION_REFUSED(953, "connection refused", """
                {"notAJson": "connection refused! please make sure you have access to the service!"}
                """),
        READ_TIMEOUT(954, "read timeout", """
                {"notAJson": "read timeout! you might want to increase it using --readTimeout"}
                """),
        WRITE_TIMEOUT(955, "write timeout", """
                {"notAJson": "write timeout! you might want to increase it using --writeTimeout"}
                """),
        CONNECTION_TIMEOUT(956, "connection timeout", """
                {"notAJson": "connection timeout! you might want to increase it using --connectionTimeout"}
                """),
        PROTOCOL_EXCEPTION(957, "protocol exception", """
                {"notAJson": "protocol exception! your service has issues providing a consistent response"}
                """),
        CONNECTION_RESET(958, "connection reset", """
                {"notAJson": "connection reset! you might retry the request or check connectivity or server status!"}
                """),
        CALL_TIMEOUT(959, "call timeout exceeded", """
                {"notAJson": "call timeout exceeded! you might increase it using --callTimeout"}
                """),
        NO_BODY(INVALID_ERROR_CODE, "no body", """
                {"notAJson": "no body due to unknown error"}
                """);

        private final int responseCode;
        private final String responseBody;
        private final String messageToSearch;

        ExceptionalResponse(int responseCode, String messageToSearch, String jsonResponse) {
            this.responseCode = responseCode;
            this.responseBody = jsonResponse;
            this.messageToSearch = messageToSearch;
        }

        public int responseCode() {
            return responseCode;
        }

        public String responseBody() {
            return responseBody;
        }

        public String asString() {
            return responseCode + " - " + this.name().toLowerCase(Locale.ROOT) + " - " + responseBody;
        }

        public static Optional<ExceptionalResponse> fromResponseCode(int code) {
            return Arrays.stream(values())
                    .filter(er -> er != NO_BODY && er.responseCode == code)
                    .findFirst();
        }
    }

    public static class CatsResponseBuilder {
        //ntd
    }
}
