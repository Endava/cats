package com.endava.cats.command.triage;

import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.EnvironmentProxySelector;
import com.endava.cats.io.ResponseStatusMapper;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replays the representative request of a cluster ({@code --verify}) and decides {@code FIXED}, {@code STILL_FAILING}
 * or {@code INCONCLUSIVE}. A replay is inconclusive when it cannot prove anything about the original failure: masked
 * {@code $$ENV} credentials are missing, the request could not be sent, an unrelated {@code 401}/{@code 403} or
 * {@code 404} (stale resource IDs from the original run) is returned, or the cluster is contract-only drift.
 */
final class LiveClusterVerifier {
    static final String FIXED = "FIXED";
    static final String STILL_FAILING = "STILL_FAILING";
    static final String INCONCLUSIVE = "INCONCLUSIVE";
    private static final Pattern ENV_PLACEHOLDER = SensitiveDataPolicy.ENV_VAR_PATTERN;
    private static final String DEFAULT_CONTENT_TYPE = "application/json";
    private static final long MAX_MAPPING_BODY_BYTES = 1_048_576L;

    /**
     * Outcome of a live replay; all components are {@code null} when verification is disabled.
     */
    record Verification(String status, Integer statusCode, String note) {
        static Verification disabled() {
            return new Verification(null, null, null);
        }

        static Verification inconclusive(Integer statusCode, String note) {
            return new Verification(INCONCLUSIVE, statusCode, note);
        }
    }

    private record ResolvedText(String value, Set<String> missingVariables) {
    }

    private record LiveRequest(CatsRequest original, String url, String rawTarget, String payload) {
    }

    private final OkHttpClient client;
    private final String serverOverride;
    private final Map<String, String> headerOverrides;
    private final UnaryOperator<String> environment;
    private final ResponseStatusMappingConfig responseStatusMapping;

    LiveClusterVerifier(String serverOverride, Map<String, String> headerOverrides, UnaryOperator<String> environment) {
        this(serverOverride, headerOverrides, environment, ResponseStatusMappingConfig.EMPTY);
    }

    LiveClusterVerifier(String serverOverride, Map<String, String> headerOverrides, UnaryOperator<String> environment,
                        ResponseStatusMappingConfig responseStatusMapping) {
        EnvironmentProxySelector proxySelector = EnvironmentProxySelector.create();
        this.client = new OkHttpClient.Builder()
                .proxySelector(proxySelector)
                .proxyAuthenticator(proxySelector.proxyAuthenticator())
                .connectTimeout(Duration.ofSeconds(5))
                .readTimeout(Duration.ofSeconds(10))
                .followRedirects(false)
                .build();
        this.serverOverride = serverOverride;
        this.headerOverrides = Map.copyOf(Optional.ofNullable(headerOverrides).orElse(Map.of()));
        this.environment = environment;
        this.responseStatusMapping = responseStatusMapping != null ? responseStatusMapping : ResponseStatusMappingConfig.EMPTY;
    }

    Verification verify(ClusterClassification classification, TriageTestCase representative) {
        if (!classification.liveVerifiable()) {
            return Verification.inconclusive(null, verificationLimitation(classification.category()));
        }
        CatsRequest request = representative.testCase().getRequest();
        ResolvedText url = resolveEnv(StringUtils.defaultIfBlank(request.getUrl(), representative.testCase().getFullRequestPath()));
        ResolvedText rawTarget = StringUtils.isNotBlank(request.getRawRequestTarget())
                ? resolveEnv(request.getRawRequestTarget()) : new ResolvedText("", Set.of());
        ResolvedText payload = resolvePayloadEnv(request.getPayload());
        Map<String, ResolvedText> headers = resolvedHeaders(request);
        Set<String> missing = missingVariables(url, rawTarget, payload, headers);
        if (!missing.isEmpty()) {
            return Verification.inconclusive(null, "Missing environment variable(s) %s required by masked report values; export them (or pass -H for headers)."
                    .formatted(String.join(", ", missing)));
        }
        String effectiveRawTarget = resolveTargetRawRequestTarget(
                rawTarget.value(), representative.testCase().getServer());
        LiveRequest liveRequest = new LiveRequest(request, resolveTargetUrl(url.value()), effectiveRawTarget, payload.value());
        CatsResponse liveResponse = execute(liveRequest, headers, representative.testCase().getResponse(), isAuthGap(classification));
        Verification wireOutcome = checkWireOutcome(classification, representative, CatsResponse.wireCode(liveResponse));
        if (wireOutcome != null) {
            return wireOutcome;
        }
        return verifyMappedResponse(classification, representative, liveResponse);
    }

    private Verification verifyMappedResponse(ClusterClassification classification, TriageTestCase representative, CatsResponse liveResponse) {
        ResponseStatusMapper.ReplayResolution resolution = ResponseStatusMapper.resolveForReplay(
                liveResponse, representative.testCase().getResponse(), responseStatusMapping);
        int wireStatus = CatsResponse.wireCode(liveResponse);
        if (resolution.inconclusive()) {
            return Verification.inconclusive(wireStatus,
                    "Live replay returned wire HTTP %d (%s); pass cats.yml responseStatusMapping to verify."
                            .formatted(wireStatus, resolution.inconclusiveReason()));
        }
        int verdictCode = isAuthenticationRejection(wireStatus) ? wireStatus : resolution.response().getResponseCode();
        if (verdictCode != wireStatus && isAuthenticationRejection(verdictCode) && !isAuthGap(classification)) {
            return authenticationRejected(verdictCode);
        }
        if (verdictCode == 404 && representative.statusCode() != 404) {
            return resourceMissing(representative, verdictCode);
        }
        return verifiedOutcome(classification, representative.expected(), verdictCode);
    }

    private static String verificationLimitation(String category) {
        return switch (category) {
            case "SECURITY_REVIEW", "CONFIRMED_SECURITY_FINDING" ->
                    "A status-only replay cannot verify a security fix; re-run the detector and inspect its evidence.";
            case "RESPONSE_CONTENT_TYPE_MISMATCH", "RESPONSE_SCHEMA_MISMATCH", "MISSING_RESPONSE_HEADERS" ->
                    "A status-only replay cannot verify this response check; re-run CATS against the original contract.";
            case "RATE_LIMITED", "RESPONSE_TRUNCATED", "TRANSPORT_FAILURE", "CALL_TIMEOUT", "RESPONSE_TIME_LIMIT", "NON_HTTP_RESULT" ->
                    "Re-run CATS after resolving the recorded execution limit or transport failure; a status-only replay cannot establish the original test verdict.";
            case "REDIRECT_LOOP", "MAX_REDIRECTS_EXCEEDED" ->
                    "Re-run CATS with --followRedirects after fixing the redirect loop or hop chain; a single non-redirecting replay cannot verify a multi-hop chain.";
            default -> "Contract drift cannot be proven by a live replay; re-run CATS against the updated contract.";
        };
    }

    private Verification checkWireOutcome(ClusterClassification classification, TriageTestCase representative, int code) {
        if (code == 0) {
            return Verification.inconclusive(null, "The request could not be sent (connection or I/O error).");
        }
        if (isAuthenticationRejection(code)) {
            return checkAuthenticationRejection(classification, representative.testCase().getResponse(), code);
        }
        if (isNewNotFoundResponse(code, representative.testCase().getResponse())) {
            return resourceMissing(representative, code);
        }
        return null;
    }

    private static Verification resourceMissing(TriageTestCase representative, int code) {
        return Verification.inconclusive(code, "Resource IDs from the original run no longer exist; use `cats replay %s --stateful`."
                .formatted(ClusterClassifier.testId(representative)));
    }

    private static Verification authenticationRejected(int code) {
        return Verification.inconclusive(code, "Replay was rejected by authentication; export the masked credentials or pass -H.");
    }

    private Verification checkAuthenticationRejection(ClusterClassification classification, CatsResponse savedResponse, int code) {
        if (!isAuthGap(classification)) {
            return authenticationRejected(code);
        }
        if (ResponseStatusMapper.hasRecordedMapping(savedResponse)
                && !ResponseStatusMapper.needsLiveBody(savedResponse, responseStatusMapping, code)) {
            return Verification.inconclusive(code,
                    "Replay encountered an authentication rejection outside the recorded response status mapping.");
        }
        return null;
    }

    private static boolean isAuthenticationRejection(int wireCode) {
        return wireCode == 401 || wireCode == 403;
    }

    private static boolean isAuthGap(ClusterClassification classification) {
        return "AUTH_CONFIGURATION_GAP".equals(classification.category());
    }

    private static boolean isNewNotFoundResponse(int wireCode, CatsResponse savedResponse) {
        return wireCode == 404 && CatsResponse.wireCode(savedResponse) != 404;
    }

    private static Verification verifiedOutcome(ClusterClassification classification, ExpectedCodes expected, int code) {
        boolean fixed = isFixed(classification, expected, code);
        String note = fixed && isServerErrorCategory(classification)
                ? "This single replay returned no server error; repeat under the original conditions to check for intermittent failures." : null;
        return new Verification(fixed ? FIXED : STILL_FAILING, code, note);
    }

    static boolean isFixed(ClusterClassification classification, ExpectedCodes expected, int code) {
        if (isServerErrorCategory(classification)) {
            return code < 500;
        }
        return expected.isEmpty() ? ResponseCodeFamily.is2xxCode(code) : expected.allows(code);
    }

    private static boolean isServerErrorCategory(ClusterClassification classification) {
        return "SERVER_CRASH_5XX".equals(classification.category()) || "METHOD_NOT_IMPLEMENTED_501".equals(classification.category());
    }

    private Map<String, ResolvedText> resolvedHeaders(CatsRequest request) {
        Map<String, ResolvedText> resolved = new LinkedHashMap<>();
        Optional.ofNullable(request.getHeaders()).orElse(List.of()).stream()
                .filter(header -> StringUtils.isNotBlank(header.getKey()) && header.getValue() != null)
                .filter(header -> !isOverridden(header))
                .forEach(header -> resolved.put(header.getKey(), resolveEnv(String.valueOf(header.getValue()))));
        headerOverrides.forEach((name, value) -> resolved.put(name, new ResolvedText(value, Set.of())));
        return resolved;
    }

    private boolean isOverridden(KeyValuePair<String, Object> header) {
        return headerOverrides.keySet().stream().anyMatch(name -> name.equalsIgnoreCase(header.getKey()));
    }

    private static Set<String> missingVariables(ResolvedText url, ResolvedText rawTarget,
                                                ResolvedText payload, Map<String, ResolvedText> headers) {
        Set<String> missing = new LinkedHashSet<>(url.missingVariables());
        missing.addAll(rawTarget.missingVariables());
        missing.addAll(payload.missingVariables());
        headers.values().forEach(header -> missing.addAll(header.missingVariables()));
        return missing;
    }

    private ResolvedText resolvePayloadEnv(String payload) {
        Set<String> missing = new LinkedHashSet<>();
        String resolved = SensitiveDataPolicy.resolvePayloadPlaceholders(payload, varName -> {
            String value = environment.apply(varName);
            if (value == null) {
                missing.add(varName);
            }
            return value;
        });
        return new ResolvedText(StringUtils.defaultString(resolved), Set.copyOf(missing));
    }

    /**
     * Expands every embedded {@code $$VAR} placeholder (reports mask secrets as {@code $$<HeaderName>}).
     */
    private ResolvedText resolveEnv(String text) {
        Set<String> missing = new LinkedHashSet<>();
        Matcher matcher = ENV_PLACEHOLDER.matcher(StringUtils.defaultString(text));
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String value = environment.apply(matcher.group(1));
            if (value == null) {
                missing.add(matcher.group(1));
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(Optional.ofNullable(value).orElse(matcher.group())));
        }
        matcher.appendTail(result);
        return new ResolvedText(result.toString(), Set.copyOf(missing));
    }

    private CatsResponse execute(LiveRequest request, Map<String, ResolvedText> headers, CatsResponse savedResponse, boolean authGap) {
        try {
            Headers.Builder headersBuilder = new Headers.Builder();
            headers.forEach((name, value) -> headersBuilder.set(name, value.value()));
            String method = StringUtils.defaultIfBlank(request.original().getHttpMethod(), "GET").toUpperCase(Locale.ROOT);
            Request.Builder requestBuilder = new Request.Builder().url(request.url()).headers(headersBuilder.build())
                    .method(method, body(request.original(), request.payload(), method, contentType(headers)));
            if (StringUtils.isNotBlank(request.rawTarget())) {
                requestBuilder.rawRequestTarget(request.rawTarget());
            }
            try (Response response = client.newCall(requestBuilder.build()).execute()) {
                return buildLiveCatsResponse(response, savedResponse, authGap);
            }
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    private CatsResponse buildLiveCatsResponse(Response response, CatsResponse savedResponse, boolean authGap) {
        int wireStatus = response.code();
        if (response.body() == null || (isAuthenticationRejection(wireStatus) && !authGap) || isNewNotFoundResponse(wireStatus, savedResponse)
                || !ResponseStatusMapper.needsLiveBody(savedResponse, responseStatusMapping, wireStatus)) {
            return CatsResponse.builder().responseCode(wireStatus).build();
        }
        try {
            return captureMappingBody(response);
        } catch (IOException _) {
            return CatsResponse.builder().responseCode(wireStatus).bodyTruncated(true).build();
        }
    }

    private static CatsResponse captureMappingBody(Response response) throws IOException {
        byte[] bytes = response.peekBody(MAX_MAPPING_BODY_BYTES + 1).bytes();
        boolean truncated = bytes.length > MAX_MAPPING_BODY_BYTES;
        String bodyText = new String(bytes, 0, Math.min(bytes.length, (int) MAX_MAPPING_BODY_BYTES), StandardCharsets.UTF_8);
        return CatsResponse.builder()
                .responseCode(response.code())
                .body(bodyText)
                .bodyTruncated(truncated)
                .build();
    }

    private static String contentType(Map<String, ResolvedText> headers) {
        return headers.entrySet().stream()
                .filter(entry -> "content-type".equalsIgnoreCase(entry.getKey()))
                .map(entry -> entry.getValue().value())
                .findFirst()
                .orElse(DEFAULT_CONTENT_TYPE);
    }

    private static RequestBody body(CatsRequest request, String payload, String method, String contentType) {
        if (request.isOmitRequestBody() || (!HttpMethod.requiresBody(method) && !request.isSendBody())) {
            return null;
        }
        MediaType mediaType = Optional.ofNullable(MediaType.parse(contentType)).orElse(MediaType.get(DEFAULT_CONTENT_TYPE));
        return RequestBody.create(StringUtils.defaultString(payload).getBytes(StandardCharsets.UTF_8), mediaType);
    }

    /**
     * Replaces scheme/host/port with {@code -s} and prefixes its base path unless the original path already contains it.
     */
    String resolveTargetUrl(String originalUrl) {
        HttpUrl original = HttpUrl.parse(StringUtils.defaultString(originalUrl));
        HttpUrl override = HttpUrl.parse(StringUtils.defaultString(serverOverride));
        if (original == null || override == null) {
            return originalUrl;
        }
        String basePath = Strings.CS.removeEnd(override.encodedPath(), "/");
        String path = basePath.isEmpty() || original.encodedPath().startsWith(basePath)
                ? original.encodedPath()
                : basePath + original.encodedPath();
        return original.newBuilder().scheme(override.scheme()).host(override.host()).port(override.port()).encodedPath(path).build().toString();
    }

    String resolveTargetRawRequestTarget(String rawTarget, String recordedServer) {
        if (StringUtils.isBlank(rawTarget) || StringUtils.isBlank(serverOverride)) {
            return rawTarget;
        }
        if (StringUtils.isBlank(recordedServer) && !rawTarget.contains("://")) {
            HttpUrl override = HttpUrl.parse(serverOverride);
            String basePath = override == null ? "" : Strings.CS.removeEnd(override.encodedPath(), "/");
            if (!basePath.isEmpty() && (rawTarget.equals(basePath)
                    || rawTarget.startsWith(basePath + "/") || rawTarget.startsWith(basePath + ";"))) {
                return rawTarget;
            }
        }
        return CatsRequest.rewriteRawRequestTarget(rawTarget, recordedServer, serverOverride);
    }
}
