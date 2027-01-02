package com.endava.cats.io;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.config.ResponseStatusMappingConfig;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.dsl.api.Parser;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.util.FormEncoder;
import com.endava.cats.io.util.HttpContent;
import com.endava.cats.io.util.MultipartEncoder;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.PathSegment;
import com.endava.cats.util.RateLimiter;
import com.endava.cats.util.SensitiveDataPolicy;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * This class is responsible for the HTTP interaction with the target server supplied in the {@code --server} parameter
 */
@ApplicationScoped
public class ServiceCaller {
    /**
     * Marker for fields to be removed before calling the service.
     */
    public static final String CATS_REMOVE_FIELD = "cats_remove_field";
    private static final String URL_PATH_SEPARATOR = "/";
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ServiceCaller.class);
    private final TestCaseListener testCaseListener;
    private final FilesArguments filesArguments;
    private final AuthArguments authArguments;
    private final ApiArguments apiArguments;
    private final ProcessingArguments processingArguments;
    private final ReportingArguments reportingArguments;
    private final WfcAuthProvider wfcAuthProvider;
    private final RuntimeResourcePool runtimeResourcePool;
    private final FilterArguments filterArguments;
    private final SessionHealthMonitor sessionHealthMonitor;
    private final AccessOutcomeLedger accessOutcomeLedger;
    private final RequestUrlBuilder requestUrlBuilder;
    private final RefDataPayloadRewriter refDataPayloadRewriter;
    private final RequestHeadersAssembler requestHeadersAssembler;
    OkHttpClient okHttpClient;

    private RateLimiter rateLimiter;
    private RateLimitRetryPolicy rateLimitRetryPolicy;

    /**
     * Constructs a new {@code ServiceCaller} with the specified parameters.
     *
     * @param lr                  The listener for test cases.
     * @param filesArguments      The arguments related to files.
     * @param authArguments       The authentication arguments.
     * @param apiArguments        The API arguments.
     * @param processingArguments The processing arguments.
     * @param sessionHealthMonitor Detects mid-run session loss from response codes.
     * @param accessOutcomeLedger Records per-(operation, identity) access outcomes for policy oracles.
     */
    @Inject
    public ServiceCaller(TestCaseListener lr, FilesArguments filesArguments, AuthArguments authArguments, ApiArguments apiArguments, ProcessingArguments processingArguments,
                         ReportingArguments reportingArguments, WfcAuthProvider wfcAuthProvider, RuntimeResourcePool runtimeResourcePool, FilterArguments filterArguments,
                         SessionHealthMonitor sessionHealthMonitor, AccessOutcomeLedger accessOutcomeLedger) {
        this.testCaseListener = lr;
        this.filesArguments = filesArguments;
        this.authArguments = authArguments;
        this.apiArguments = apiArguments;
        this.processingArguments = processingArguments;
        this.reportingArguments = reportingArguments;
        this.wfcAuthProvider = wfcAuthProvider;
        this.runtimeResourcePool = runtimeResourcePool;
        this.filterArguments = filterArguments;
        this.sessionHealthMonitor = sessionHealthMonitor;
        this.accessOutcomeLedger = accessOutcomeLedger;
        this.requestUrlBuilder = new RequestUrlBuilder(apiArguments, authArguments, filesArguments, reportingArguments);
        this.refDataPayloadRewriter = new RefDataPayloadRewriter(filesArguments, authArguments, reportingArguments, runtimeResourcePool);
        this.requestHeadersAssembler = new RequestHeadersAssembler(
                new RequestHeadersAssembler.Arguments(apiArguments, authArguments, filesArguments, processingArguments),
                new RequestHeadersAssembler.Observers(reportingArguments, lr, runtimeResourcePool),
                () -> this.wfcAuthProvider,
                () -> this.okHttpClient);
        if (apiArguments != null && apiArguments.getMaxRequestsPerMinute() > 0) {
            this.initRateLimiter();
        }
    }

    /**
     * Inits the rate limiter with the value received in the {@code --maxRequestsPerMinute} argument.
     */
    @PostConstruct
    public void initRateLimiter() {
        rateLimiter = new RateLimiter(apiArguments.getMaxRequestsPerMinute());
        rateLimitRetryPolicy = new RateLimitRetryPolicy(apiArguments, rateLimiter, testCaseListener);
    }

    void setRateLimitRetryPolicy(RateLimiter customRateLimiter, RateLimitRetryPolicy customRetryPolicy) {
        this.rateLimiter = customRateLimiter;
        this.rateLimitRetryPolicy = customRetryPolicy;
    }

    /**
     * Inits the OkHttpClient with the configuration passed through the CLI arguments.
     */
    @PostConstruct
    public void initHttpClient() {
        okHttpClient = null;
        try {
            okHttpClient = OkHttpClientFactory.create(apiArguments, authArguments, processingArguments);
            logger.debug("Proxy configuration to be used: {}", authArguments.getProxyDescription());
        } catch (GeneralSecurityException | IOException e) {
            logger.warning("Failed to configure HTTP CLIENT: {}", e.getMessage());
            logger.debug("Stacktrace", e);
        }
    }

    /**
     * When in dryRun mode ServiceCaller won't do any actual calls.
     *
     * @param data the current context data
     * @return the result of service invocation
     */
    @DryRun
    public CatsResponse call(ServiceData data) {
        this.recordServiceData(data);
        testCaseListener.addMutationTargets(data.getAllMutationTargets());

        String baselinePayload = this.applySuccessfulRequestBaseline(data);
        String processedPayload = this.replacePayloadWithRefData(data, baselinePayload);
        RuntimeResourcePool.ResolvedRequest resolvedRequest = this.enrichWithRuntimeResources(data, processedPayload);
        String payloadBeforeCorrelations = resolvedRequest.payload();
        processedPayload = this.applyConfiguredFieldCorrelations(data, payloadBeforeCorrelations);
        this.recordEffectiveRuntimeCorrelations(resolvedRequest.correlations(), payloadBeforeCorrelations, processedPayload);
        EncodedRequestBody encodedBody = this.encodeRequestBody(processedPayload, data);
        processedPayload = encodedBody.payload();
        logger.debug("Payload replaced with ref data: {}", SensitiveDataPolicy.maskPayloadForDisplay(processedPayload, reportingArguments));

        List<KeyValuePair<String, Object>> headers = this.buildHeaders(data, encodedBody.contentType());
        RuntimeResourcePool.ResolvedHeaders resolvedHeaders = this.enrichHeadersWithRuntimeResources(data, headers,
                resolvedRequest);
        headers = resolvedHeaders.headers();
        resolvedHeaders.correlations().forEach(correlation -> testCaseListener.addRuntimeCorrelation(logger, correlation));
        boolean preserveContentType = data.getAllMutationTargets().stream()
                .anyMatch(t -> t.location() == RequestTarget.Location.HEADER
                        && HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(t.name()));
        boolean sendBody = !encodedBody.omitBody()
                && (data.hasRequestBody() || data.getAllMutationTargets().contains(RequestTarget.requestBody()));
        CatsRequest catsRequest = CatsRequest.builder()
                .headers(headers).payload(processedPayload)
                .encodedBody(encodedBody.body() == null ? null : Base64.getEncoder().encodeToString(encodedBody.body()))
                .httpMethod(data.getHttpMethod().name())
                .sendBody(sendBody)
                .omitRequestBody(!sendBody)
                .preserveContentType(preserveContentType)
                .expectsRateLimit(data.isExpectsRateLimit())
                .redirectOnlyOperation(data.isRedirectOnlyOperation())
                .maxRedirects(data.isRedirectOnlyOperation() ? 0 : apiArguments.getEffectiveMaxRedirects())
                .build();

        long startTime = System.currentTimeMillis();
        try {
            String url = this.constructUrl(data, processedPayload, resolvedRequest.pathParamsPayload());
            String rawRequestTarget = this.resolveRawRequestTarget(data, processedPayload, resolvedRequest.pathParamsPayload(), url);

            catsRequest.setUrl(url);
            catsRequest.setRawRequestTarget(rawRequestTarget);
            this.recordRequest(catsRequest);
            AccessOutcomeLedger.Identity requestIdentity = classifyRequestIdentity(data, catsRequest);
            this.recordRequestIdentity(data, requestIdentity);

            logger.note("Final list of request headers: {}", SensitiveDataPolicy.maskHeadersForDisplay(headers, reportingArguments));
            logger.note("Final payload: {}", SensitiveDataPolicy.maskPayloadForDisplay(processedPayload, reportingArguments));
            logger.note("Final url: {}", SensitiveDataPolicy.maskUrlForDisplay(url, reportingArguments));

            startTime = System.currentTimeMillis();
            CatsResponse response = this.callService(catsRequest, data.getResponseValidationFields());
            RetryOutcome acceptOutcome = applyWildcardAcceptRetry(data, catsRequest, response);
            CatsRequest effectiveRequest = acceptOutcome.request();
            response = acceptOutcome.response();
            response = applyResponseStatusMapping(response);
            recordAuthenticationOutcome(data, response);
            this.recordAccessOutcome(data, effectiveRequest, response, requestIdentity, resolvedRequest.pathParamsPayload());
            RetryOutcome authOutcome = applyUnauthenticatedRetry(
                    data, effectiveRequest, response, resolvedRequest.pathParamsPayload());
            effectiveRequest = authOutcome.request();
            response = authOutcome.response();

            this.recordResponse(response);
            this.observeRuntimeResources(data, effectiveRequest, response, resolvedRequest);
            return response;
        } catch (CatsExecutionCancelledException e) {
            this.discardRuntimeCorrelations(resolvedRequest);
            throw e;
        } catch (IOException | IllegalStateException e) {
            this.discardRuntimeCorrelations(resolvedRequest);
            CatsExecutionCancelledException.check();
            long duration = System.currentTimeMillis() - startTime;
            List<RedirectHop> partialRedirectChain = List.of();
            Exception rootCause = e;
            if (e instanceof HttpRedirectHandler.RedirectHopException hopException) {
                partialRedirectChain = hopException.getRedirectChain();
                rootCause = hopException.getCause();
            }

            CatsResponse.ExceptionalResponse exceptionalResponse = CatsResponse.getResponseByException(rootCause);

            CatsResponse catsResponse = CatsResponse.builder()
                    .body(exceptionalResponse.responseBody()).httpMethod(catsRequest.getHttpMethod())
                    .responseTimeInMs(duration).responseCode(exceptionalResponse.responseCode())
                    .declaredContentLength(-1).responseBodyLimit(apiArguments.getMaxResponseBytes())
                    .redirectChain(partialRedirectChain.isEmpty() ? null : partialRedirectChain)
                    .jsonBody(JsonUtils.parseAsJsonElement(exceptionalResponse.responseBody()))
                    .responseValidationField(data.getResponseValidationFields()
                            .stream().findAny().map(el -> el.substring(el.lastIndexOf("#") + 1)).orElse(null))
                    .build();

            this.recordRequestAndResponse(catsRequest, catsResponse, data);

            logger.debug("Stacktrace from ServiceCaller", e);


            return catsResponse;
        }
    }

    public CatsResponse applyResponseStatusMapping(CatsResponse response) {
        CatsResponse mapped = ResponseStatusMapper.resolve(response, effectiveResponseStatusMapping());
        if (mapped != null && mapped.isStatusRemapped()) {
            logger.note("Mapped HTTP response status {} -> {} via {}",
                    mapped.effectiveWireResponseCode(), mapped.getResponseCode(), mapped.getStatusMappedFrom());
        }
        return mapped;
    }

    private ResponseStatusMappingConfig effectiveResponseStatusMapping() {
        ResponseStatusMappingConfig base = filesArguments != null
                ? filesArguments.getResponseStatusMapping() : ResponseStatusMappingConfig.EMPTY;
        String fieldOverride = processingArguments != null ? processingArguments.getResponseStatusField() : null;
        return base.withFieldOverride(fieldOverride);
    }

    private void recordAuthenticationOutcome(ServiceData data, CatsResponse response) {
        int wireCode = CatsResponse.wireCode(response);
        if (!data.hasDeclaredMutation() && !isExplicitSecondaryIdentity(data)) {
            wfcAuthProvider.recordOutcome(
                    data.getRelativePath(), data.getHttpMethod() == null ? "" : data.getHttpMethod().name(),
                    wireCode);
        }
        if (StringUtils.isNotBlank(data.getIdentity())) {
            sessionHealthMonitor.recordOutcome(data.getRelativePath(), data.getHttpMethod(), wireCode,
                    hasIntactCredentials(data), data.getIdentity());
        } else {
            sessionHealthMonitor.recordOutcome(data.getRelativePath(), data.getHttpMethod(), wireCode,
                    hasIntactCredentials(data));
        }
    }

    /**
     * Credentials are intact when the request was not sent with removed, fuzzed or skipped authentication data,
     * nor with a mutated HTTP method, so a 401 response can only mean the credentials themselves stopped working.
     */
    private boolean hasIntactCredentials(ServiceData data) {
        return data.isAddUserHeaders() &&
                data.getSkippedHeaders().stream().noneMatch(this::isAuthenticationHeader) &&
                data.getAllMutationTargets().stream().noneMatch(this::isCredentialOrMethodMutation);
    }

    private boolean shouldRetryWithoutAuthentication(ServiceData data, CatsRequest catsRequest, CatsResponse response) {
        if (!hasRequestAuthenticationHeaders(data, catsRequest)) {
            return false;
        }
        int wireCode = CatsResponse.wireCode(response);
        if (data.getHttpMethod() == HttpMethod.OPTIONS) {
            return (wireCode == 401 || wireCode == 403)
                    && response.getHeader("Allow") == null;
        }
        return !data.hasDeclaredMutation() && wireCode == 401
                && wfcAuthProvider != null && wfcAuthProvider.isEnabled()
                && !wfcAuthProvider.hasAnyRequestSucceeded();
    }

    private boolean hasRequestAuthenticationHeaders(ServiceData data, CatsRequest catsRequest) {
        return catsRequest.getHeaders() != null
                && catsRequest.getHeaders().stream().anyMatch(header -> isRequestAuthenticationHeader(data, header.getKey()));
    }

    private boolean isRequestAuthenticationHeader(ServiceData data, String headerName) {
        if (HttpHeaders.COOKIE.equalsIgnoreCase(headerName) && !requestHeadersAssembler.hasConfiguredCookieHeader(data)) {
            return false;
        }
        return this.isAuthenticationHeader(headerName);
    }

    private RetryOutcome retryWithoutAuthentication(CatsRequest catsRequest, ServiceData data,
                                                    CatsResponse initialResponse) throws IOException {
        List<KeyValuePair<String, Object>> unauthenticatedHeaders = catsRequest.getHeaders().stream()
                .filter(header -> !isRequestAuthenticationHeader(data, header.getKey()))
                .toList();
        CatsRequest retryRequest = catsRequest.toBuilder()
                .headers(unauthenticatedHeaders)
                .build();
        CatsResponse retryResponse = applyResponseStatusMapping(
                this.callService(retryRequest, data.getResponseValidationFields()));
        boolean recovered = ResponseCodeFamily.is2xxCode(CatsResponse.wireCode(retryResponse))
                || (data.getHttpMethod() == HttpMethod.OPTIONS && retryResponse.getHeader("Allow") != null);
        if (!recovered) {
            return new RetryOutcome(catsRequest, initialResponse, false);
        }
        if (HttpMethod.requiresBody(data.getHttpMethod()) && wfcAuthProvider != null) {
            wfcAuthProvider.recordUnauthenticatedBootstrapSuccess();
        }
        this.recordRequest(retryRequest);
        return new RetryOutcome(retryRequest, retryResponse, true);
    }

    private void recordRetriedRequestIdentity(AccessOutcomeLedger.Identity identity) {
        if (identity instanceof AccessOutcomeLedger.Identity.Identified(String name)) {
            testCaseListener.addIdentity(name);
        } else if (identity.isAnonymous()) {
            testCaseListener.addIdentity(identity.label());
        } else {
            testCaseListener.addIdentity(null);
        }
    }

    private RetryOutcome applyUnauthenticatedRetry(ServiceData data, CatsRequest request,
                                                   CatsResponse response, String pathParamsPayload) throws IOException {
        if (!shouldRetryWithoutAuthentication(data, request, response)) {
            return new RetryOutcome(request, response, false);
        }
        RetryOutcome retried = retryWithoutAuthentication(request, data, response);
        if (retried.retried()) {
            AccessOutcomeLedger.Identity retryIdentity = classifyRequestIdentity(data, retried.request());
            this.recordRetriedRequestIdentity(retryIdentity);
            this.recordAccessOutcome(data, retried.request(), retried.response(), retryIdentity, pathParamsPayload);
        }
        return retried;
    }

    private RetryOutcome applyWildcardAcceptRetry(ServiceData data, CatsRequest request, CatsResponse response) {
        if (!shouldRetryWithWildcardAccept(data, request, response)) {
            return new RetryOutcome(request, response, false);
        }
        return retryWithWildcardAccept(request, data, response);
    }

    private boolean shouldRetryWithWildcardAccept(ServiceData data, CatsRequest request, CatsResponse response) {
        return response.getResponseCode() == ResponseCodeFamily.STATUS_NOT_ACCEPTABLE
                && !data.hasDeclaredMutation()
                && StringUtils.isBlank(data.getRawRequestTarget())
                && !requestHeadersAssembler.isAcceptHeaderControlled(data)
                && requestHeadersAssembler.hasNonWildcardAcceptHeader(request);
    }

    private RetryOutcome retryWithWildcardAccept(CatsRequest request, ServiceData data, CatsResponse initialResponse) {
        CatsRequest retryRequest = request.toBuilder()
                .headers(requestHeadersAssembler.replaceAcceptWithWildcard(request.getHeaders()))
                .build();
        try {
            CatsResponse retryResponse = this.callService(retryRequest, data.getResponseValidationFields());
            if (!ResponseCodeFamily.is2xxCode(retryResponse.getResponseCode())) {
                return new RetryOutcome(request, initialResponse, false);
            }
            rememberWildcardAcceptOperation(data);
            this.recordRequest(retryRequest);
            return new RetryOutcome(retryRequest, retryResponse, true);
        } catch (IOException e) {
            logger.debug("Wildcard Accept fallback retry failed, preserving original 406 response", e);
            return new RetryOutcome(request, initialResponse, false);
        }
    }

    private void rememberWildcardAcceptOperation(ServiceData data) {
        if (runtimeResourcePool != null) {
            runtimeResourcePool.recordWildcardAcceptFallback(currentServer(), data);
        }
    }

    private String currentServer() {
        return apiArguments == null ? "" : Objects.requireNonNullElse(apiArguments.getServer(), "");
    }

    private record RetryOutcome(CatsRequest request, CatsResponse response, boolean retried) {
    }

    private boolean isCredentialOrMethodMutation(RequestTarget target) {
        return switch (target.location()) {
            case HTTP_METHOD, PATH -> true;
            case HEADER -> isAuthenticationHeader(target.name());
            case QUERY -> wfcAuthProvider != null && wfcAuthProvider.getAuthenticationQueryParamNames().contains(target.name());
            default -> false;
        };
    }

    AccessOutcomeLedger.Identity classifyRequestIdentity(ServiceData data, CatsRequest catsRequest) {
        if (StringUtils.isNotBlank(data.getRawRequestTarget()) || hasHttpMethodMutation(data)) {
            return AccessOutcomeLedger.Identity.tampered();
        }
        boolean hasAuth = hasRequestAuthenticationHeaders(data, catsRequest) || hasRequestAuthenticationQueryParams(catsRequest);
        if (!hasAuth) {
            return AccessOutcomeLedger.Identity.anonymous();
        }
        if (!hasIntactAuthCredentials(data)) {
            return AccessOutcomeLedger.Identity.tampered();
        }
        return AccessOutcomeLedger.Identity.identified(resolveIdentityName(data));
    }

    private void recordRequestIdentity(ServiceData data, AccessOutcomeLedger.Identity identity) {
        if (identity instanceof AccessOutcomeLedger.Identity.Identified(String name)) {
            testCaseListener.addIdentity(name);
        } else if (identity.isAnonymous() && hasConfiguredAuthentication(data)) {
            testCaseListener.addIdentity(identity.label());
        }
    }

    private boolean hasConfiguredAuthentication(ServiceData data) {
        return requestHeadersAssembler.hasConfiguredAuthentication(data);
    }

    private boolean isExplicitSecondaryIdentity(ServiceData data) {
        if (StringUtils.isBlank(data.getIdentity()) || wfcAuthProvider == null || !wfcAuthProvider.isEnabled()) {
            return false;
        }
        return !data.getIdentity().equals(wfcAuthProvider.getPrimaryIdentityName());
    }

    private boolean hasHttpMethodMutation(ServiceData data) {
        return data.getAllMutationTargets().stream()
                .anyMatch(target -> target.location() == RequestTarget.Location.HTTP_METHOD);
    }

    private boolean hasIntactAuthCredentials(ServiceData data) {
        return data.isAddUserHeaders()
                && data.getSkippedHeaders().stream().noneMatch(this::isAuthenticationHeader)
                && data.getAllMutationTargets().stream().noneMatch(this::isAuthCredentialMutation);
    }

    private boolean isAuthCredentialMutation(RequestTarget target) {
        return switch (target.location()) {
            case HTTP_METHOD -> true;
            case HEADER -> isAuthenticationHeader(target.name());
            case QUERY -> wfcAuthProvider != null && wfcAuthProvider.getAuthenticationQueryParamNames().contains(target.name());
            default -> false;
        };
    }

    private boolean hasRequestAuthenticationQueryParams(CatsRequest catsRequest) {
        if (wfcAuthProvider == null || StringUtils.isBlank(catsRequest.getUrl())) {
            return false;
        }
        Set<String> authQueryParams = wfcAuthProvider.getAuthenticationQueryParamNames();
        if (authQueryParams.isEmpty()) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(catsRequest.getUrl());
        return parsed != null && authQueryParams.stream().anyMatch(name -> parsed.queryParameter(name) != null);
    }

    private String resolveIdentityName(ServiceData data) {
        if (StringUtils.isNotBlank(data.getIdentity())) {
            return data.getIdentity().trim();
        }
        if (wfcAuthProvider != null && wfcAuthProvider.isEnabled()) {
            String method = data.getHttpMethod() == null ? "" : data.getHttpMethod().name();
            String active = wfcAuthProvider.getActiveEntryName(data.getRelativePath(), method);
            if (StringUtils.isNotBlank(active)) {
                return active;
            }
        }
        return "headers";
    }

    private void recordAccessOutcome(ServiceData data, CatsRequest catsRequest, CatsResponse response,
                                     AccessOutcomeLedger.Identity identity, String pathParamsPayload) {
        if (accessOutcomeLedger == null || isWfcAuthBootstrapInProgress() || response.isEffectiveStatusUnknown()) {
            return;
        }
        String contractPath = StringUtils.defaultIfBlank(data.getContractPath(), data.getRelativePath());
        List<KeyValuePair<String, Object>> strippedHeaders = catsRequest.getHeaders() == null ? List.of()
                : catsRequest.getHeaders().stream()
                        .filter(header -> !this.isAuthenticationHeader(header.getKey()))
                        .toList();
        Map<String, String> pathParamValues = extractPathParamValues(contractPath, catsRequest.getUrl());
        boolean unmodified = !data.hasDeclaredMutation() && data.isAddUserHeaders() && data.getSkippedHeaders().isEmpty();
        accessOutcomeLedger.recordObservation(new AccessOutcomeLedger.Observation(
                new AccessOutcomeLedger.Operation(contractPath, data.getHttpMethod()),
                identity,
                response.getResponseCode(),
                catsRequest.getUrl(),
                strippedHeaders,
                catsRequest.getPayload(),
                pathParamsPayload,
                pathParamValues,
                unmodified,
                System.currentTimeMillis()));
    }

    private boolean isWfcAuthBootstrapInProgress() {
        return wfcAuthProvider != null && wfcAuthProvider.isEnabled() && !wfcAuthProvider.hasAnyRequestSucceeded();
    }

    private Map<String, String> extractPathParamValues(String contractPath, String requestUrl) {
        if (StringUtils.isAnyBlank(contractPath, requestUrl) || !contractPath.contains("{")) {
            return Map.of();
        }
        try {
            String rawPath = URI.create(requestUrl).getRawPath();
            if (StringUtils.isBlank(rawPath)) {
                return Map.of();
            }
            String basePath = RequestUrlBuilder.extractServerBasePath(apiArguments.getServer());
            String relativePath = !basePath.isEmpty() && rawPath.startsWith(basePath + URL_PATH_SEPARATOR)
                    ? rawPath.substring(basePath.length()) : rawPath;
            return matchPathTemplateValues(contractPath, relativePath);
        } catch (IllegalArgumentException _) {
            return Map.of();
        }
    }

    private static Map<String, String> matchPathTemplateValues(String template, String actualPath) {
        String[] templateSegments = OpenApiUtils.stripQueryAndFragment(template).split("/", -1);
        String[] actualSegments = actualPath.split("/", -1);
        if (templateSegments.length != actualSegments.length) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < templateSegments.length; i++) {
            Map<String, String> parameters = new PathSegment(templateSegments[i]).match(actualSegments[i]).orElse(null);
            if (parameters == null) {
                return Map.of();
            }
            values.putAll(parameters);
        }
        return values.isEmpty() ? Map.of() : Map.copyOf(values);
    }

    private RuntimeResourcePool.ResolvedHeaders enrichHeadersWithRuntimeResources(
            ServiceData data, List<KeyValuePair<String, Object>> headers,
            RuntimeResourcePool.ResolvedRequest resolvedRequest) {
        try {
            RuntimeResourcePool.ResolvedHeaders resolved = runtimeResourcePool.enrichHeaders(data, headers,
                    resolvedRequest);
            return Optional.ofNullable(resolved)
                    .orElseGet(() -> new RuntimeResourcePool.ResolvedHeaders(List.copyOf(headers), List.of()));
        } catch (RuntimeException e) {
            logger.warn("Runtime response-header correlation failed; continuing without it: {}", e.getMessage());
            logger.debug("Runtime response-header correlation stacktrace", e);
            return new RuntimeResourcePool.ResolvedHeaders(List.copyOf(headers), List.of());
        }
    }

    private String applyConfiguredFieldCorrelations(ServiceData data, String payload) {
        return refDataPayloadRewriter.applyConfiguredFieldCorrelations(data, payload);
    }

    private void recordEffectiveRuntimeCorrelations(List<ResourceCorrelation> correlations,
                                                    String payloadBeforeCorrelations,
                                                    String payloadAfterCorrelations) {
        if (correlations.isEmpty()) {
            return;
        }
        if (Objects.equals(payloadBeforeCorrelations, payloadAfterCorrelations)) {
            correlations.forEach(correlation -> testCaseListener.addRuntimeCorrelation(logger, correlation));
            return;
        }
        for (ResourceCorrelation correlation : correlations) {
            if (isBodyCorrelationRetained(correlation, payloadAfterCorrelations)) {
                testCaseListener.addRuntimeCorrelation(logger, correlation);
            }
        }
    }

    private static boolean isBodyCorrelationRetained(ResourceCorrelation correlation,
                                                     String payloadAfterCorrelations) {
        if (correlation.getTarget().location() != RequestTarget.Location.BODY) {
            return true;
        }
        String fieldPath = FieldCorrelationEvaluator.normalizeFieldPath(correlation.getTarget().name());
        Object currentValue = JsonUtils.getVariableFromJson(payloadAfterCorrelations, fieldPath);
        return !JsonUtils.isNotSet(String.valueOf(currentValue))
                && Objects.equals(String.valueOf(currentValue), correlation.getValue());
    }

    private String applySuccessfulRequestBaseline(ServiceData data) {
        try {
            return Optional.ofNullable(runtimeResourcePool.applySuccessfulRequestBaseline(data)).orElse(data.getPayload());
        } catch (RuntimeException e) {
            logger.warn("Successful request baseline processing failed; continuing without it: {}", e.getMessage());
            logger.debug("Successful request baseline stacktrace", e);
            return data.getPayload();
        }
    }

    private RuntimeResourcePool.ResolvedRequest enrichWithRuntimeResources(ServiceData data, String processedPayload) {
        try {
            return runtimeResourcePool.enrich(data, processedPayload);
        } catch (RuntimeException e) {
            logger.warn("Runtime resource correlation failed while preparing the request; continuing without it: {}", e.getMessage());
            logger.debug("Runtime resource correlation stacktrace", e);
            return new RuntimeResourcePool.ResolvedRequest(processedPayload, data.getPathParamsPayload(), List.of());
        }
    }

    private void observeRuntimeResources(ServiceData data, CatsRequest request, CatsResponse response,
                                         RuntimeResourcePool.ResolvedRequest resolvedRequest) {
        try {
            runtimeResourcePool.observe(data, request, response, resolvedRequest);
        } catch (RuntimeException e) {
            logger.warn("Unable to store runtime resources from the response; keeping the service response unchanged: {}", e.getMessage());
            logger.debug("Runtime resource observation stacktrace", e);
        }
    }

    private void discardRuntimeCorrelations(RuntimeResourcePool.ResolvedRequest resolvedRequest) {
        try {
            runtimeResourcePool.discard(resolvedRequest);
        } catch (RuntimeException e) {
            logger.debug("Unable to discard unused runtime correlations", e);
        }
    }

    /**
     * Final url is being constructed by replacing path variables with the supplied urlParams or refData.
     * It also adds supplied query params if any.
     *
     * @param data             the service data context
     * @param processedPayload current payload
     * @return a url with path params replaced by urlParams or refData + additional query params
     */
    String constructUrl(ServiceData data, String processedPayload) {
        return constructUrl(data, processedPayload, data.getPathParamsPayload());
    }

    private String constructUrl(ServiceData data, String processedPayload, String pathParamsPayload) {
        return requestUrlBuilder.constructUrl(data, processedPayload, pathParamsPayload,
                url -> this.addWfcAuthQueryParams(url, data));
    }

    String addPathParamsIfNotReplaced(String url, String pathParamsPayload) {
        return requestUrlBuilder.addPathParamsIfNotReplaced(url, pathParamsPayload);
    }

    String addQueryParamsFromPathParamsPayload(String url, ServiceData data) {
        return requestUrlBuilder.addQueryParamsFromPathParamsPayload(url, data, data.getPathParamsPayload());
    }

    String addAdditionalQueryParams(String startingUrl, String currentPath) {
        return requestUrlBuilder.addAdditionalQueryParams(startingUrl, currentPath, Map.of());
    }

    String addAdditionalQueryParams(String startingUrl, ServiceData data) {
        return requestUrlBuilder.addAdditionalQueryParams(startingUrl, data);
    }

    private EncodedRequestBody encodeRequestBody(String payload, ServiceData data) {
        if (!data.hasRequestBody()) {
            return new EncodedRequestBody(payload, data.getContentType());
        }
        return switch (data.getPayloadFormat()) {
            case JSON -> new EncodedRequestBody(payload, data.getContentType());
            case FORM -> encodeFormPayload(payload, data);
            case XML -> {
                if (!data.isValidJson()) {
                    yield new EncodedRequestBody(payload, data.getContentType());
                }
                boolean stripRootIdOnPost = data.getHttpMethod() == HttpMethod.POST && !data.hasDeclaredMutation();
                yield new EncodedRequestBody(
                        XmlPayloadEncoder.encode(payload, data.getReqSchema(), data.getSchemaMap(), stripRootIdOnPost),
                        data.getContentType());
            }
            case YAML -> new EncodedRequestBody(YamlPayloadEncoder.encode(payload, data.isValidJson()), data.getContentType());
            case TEXT -> new EncodedRequestBody(encodeTextPayload(payload, data.isValidJson()), data.getContentType());
            case NDJSON ->
                    new EncodedRequestBody(encodeNdjsonPayload(payload, data.isValidJson()), data.getContentType());
            case MULTIPART -> encodeMultipartPayload(payload, data);
            case BINARY -> encodeBinaryPayload(payload, data.isValidJson(), data.getContentType());
            case UNKNOWN ->
                    throw new IllegalArgumentException("Unsupported request Content-Type '" + data.getContentType() + "'");
        };
    }

    private EncodedRequestBody encodeBinaryPayload(String payload, boolean validJson, String contentType) {
        String raw = encodeTextPayload(payload, validJson);
        String safeRaw = raw == null ? "" : raw;
        return new EncodedRequestBody(safeRaw, contentType, safeRaw.getBytes(StandardCharsets.UTF_8));
    }

    private EncodedRequestBody encodeMultipartPayload(String payload, ServiceData data) {
        if (JsonUtils.isEmptyPayload(payload) && data.isValidJson()
                && (!data.hasDeclaredMutation() || JsonUtils.isEmptyPayload(data.getOriginalPayload()))
                && data.getMultipartMutation() == null) {
            return EncodedRequestBody.omitted(data.getContentType());
        }
        MultipartEncoder.Result result = MultipartEncoder.encode(payload, data.isValidJson(),
                data.getRequestPropertyTypes(), field -> data.isFuzzedField(field, RequestTarget.Location.BODY));
        if (data.getMultipartMutation() != null && !result.parts().isEmpty()) {
            result = data.getMultipartMutation().apply(result);
        }
        return new EncodedRequestBody(result.summary(), result.contentType(), result.body());
    }

    private EncodedRequestBody encodeFormPayload(String payload, ServiceData data) {
        if (JsonUtils.isEmptyPayload(payload) || !data.isValidJson()) {
            return new EncodedRequestBody(JsonUtils.isEmptyPayload(payload) ? "" : payload, data.getContentType());
        }
        String formText = encodeTextPayload(payload, true);
        if (!payload.equals(formText)) {
            return new EncodedRequestBody(formText, data.getContentType());
        }
        try {
            HashMap<String, Object> payloadAsMap = new ObjectMapper().readValue(payload, new TypeReference<>() {
            });
            HttpContent content = FormEncoder.createHttpContent(payloadAsMap);
            if (!content.getContentType().startsWith("application/x-www-form-urlencoded")) {
                throw new IllegalArgumentException("Unable to encode request payload as application/x-www-form-urlencoded");
            }
            return new EncodedRequestBody(content.stringContent(), content.getContentType());
        } catch (IOException e) {
            throw new IllegalArgumentException("Unable to encode request payload as application/x-www-form-urlencoded", e);
        }
    }

    private String encodeTextPayload(String payload, boolean validJson) {
        if (StringUtils.isBlank(payload) || !validJson) {
            return payload;
        }
        try {
            JsonElement element = JsonUtils.parseAsJsonElement(payload);
            return element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                    ? element.getAsString() : payload;
        } catch (RuntimeException _) {
            return payload;
        }
    }

    private String encodeNdjsonPayload(String payload, boolean validJson) {
        if (StringUtils.isBlank(payload) || !validJson) {
            return payload;
        }
        try {
            JsonElement element = JsonUtils.parseAsJsonElement(payload);
            if (element.isJsonArray()) {
                List<String> records = new ArrayList<>();
                element.getAsJsonArray().forEach(item -> records.add(item.toString()));
                return records.isEmpty() ? "" : String.join("\n", records) + "\n";
            }
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                String raw = element.getAsString();
                boolean rawNdjson = !raw.isBlank() && raw.lines().filter(Predicate.not(String::isBlank)).allMatch(JsonUtils::isValidJson);
                if (rawNdjson) {
                    return raw.endsWith("\n") ? raw : raw + "\n";
                }
            }
            return element + "\n";
        } catch (RuntimeException _) {
            return payload;
        }
    }

    Map<String, String> getPathParamFromCorrespondingPostIfDelete(ServiceData data) {
        return runtimeResourcePool.resolvePathParameters(data);
    }


    List<KeyValuePair<String, Object>> buildHeaders(ServiceData data) {
        return buildHeaders(data, data.getContentType());
    }

    private List<KeyValuePair<String, Object>> buildHeaders(ServiceData data, String contentType) {
        return requestHeadersAssembler.buildHeaders(data, contentType);
    }

    /**
     * Calls the service with the provided request and response-validation fields.
     *
     * @param catsRequest              The CATS request to be sent to the service.
     * @param responseValidationFields fields whose presence may be validated in error responses
     * @return The CATS response received from the service.
     * @throws IOException If an I/O error occurs during the service call.
     */
    public CatsResponse callService(CatsRequest catsRequest, Set<String> responseValidationFields) throws IOException {
        Request request = buildHttpRequest(catsRequest);
        try {
            return rateLimitRetryPolicy.execute(catsRequest, () -> executeOnce(request, catsRequest, responseValidationFields));
        } catch (IOException e) {
            CatsExecutionCancelledException.check();
            throw e;
        } finally {
            ExecutionCancellation.clearAbortAction();
        }
    }

    private Request buildHttpRequest(CatsRequest catsRequest) {
        RequestBody requestBody = null;
        Headers.Builder headers = new Headers.Builder();
        catsRequest.getHeaders().forEach(header -> headers.addUnsafeNonAscii(header.getKey(), String.valueOf(header.getValue())));

        boolean sendActualBody = !catsRequest.isOmitRequestBody()
                && (HttpMethod.requiresBody(catsRequest.getHttpMethod()) || catsRequest.isSendBody());
        if (sendActualBody) {
            String contentType = headers.get(HttpHeaders.CONTENT_TYPE);
            byte[] bodyBytes = catsRequest.getEncodedBody() == null
                    ? catsRequest.getPayload().getBytes(StandardCharsets.UTF_8)
                    : Base64.getDecoder().decode(catsRequest.getEncodedBody());
            requestBody = RequestBody.create(bodyBytes, contentType == null ? null : MediaType.parse(contentType));
        } else {
            if (HttpMethod.requiresBody(catsRequest.getHttpMethod())) {
                requestBody = RequestBody.create(new byte[0], null);
            }
            String currentContentType = headers.get(HttpHeaders.CONTENT_TYPE);
            if (shouldStripBodylessContentType(catsRequest, currentContentType)) {
                headers.removeAll("Content-Type");
            }
        }
        Request.Builder requestBuilder = new Request.Builder()
                .url(catsRequest.getUrl())
                .headers(headers.build())
                .method(catsRequest.getHttpMethod(), requestBody);
        if (StringUtils.isNotBlank(catsRequest.getRawRequestTarget())) {
            requestBuilder.rawRequestTarget(catsRequest.getRawRequestTarget());
        }
        return requestBuilder.build();
    }

    private String resolveRawRequestTarget(ServiceData data, String processedPayload, String pathParamsPayload, String constructedUrl) {
        return requestUrlBuilder.resolveRawRequestTarget(data, processedPayload, pathParamsPayload, constructedUrl);
    }

    private CatsResponse executeOnce(Request request, CatsRequest catsRequest, Set<String> responseValidationFields) throws IOException {
        AtomicLong networkTimeNanos = new AtomicLong();
        int maxRedirects = catsRequest.isRedirectOnlyOperation() ? 0 : apiArguments.getEffectiveMaxRedirects();
        HttpRedirectHandler.RedirectExecution execution = HttpRedirectHandler.execute(
                request, maxRedirects, apiArguments.getCallTimeout(),
                () -> TimeUnit.NANOSECONDS.toMillis(networkTimeNanos.get()),
                networkTimeNanos::addAndGet,
                (hopRequest, remainingTimeoutMillis) -> executeSingleHop(hopRequest, remainingTimeoutMillis, networkTimeNanos));
        try (Response response = execution.finalResponse()) {
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(networkTimeNanos.get());
            CatsResponse.CatsResponseBuilder catsResponseBuilder = this.populateCatsResponseFromHttpResponse(response);

            CatsResponse catsResponse = catsResponseBuilder.httpMethod(catsRequest.getHttpMethod())
                    .responseTimeInMs(elapsedMillis)
                    .path(catsRequest.getUrl())
                    .redirectChain(execution.redirectChain().isEmpty() ? null : execution.redirectChain())
                    .redirectStopReason(execution.stopReason() == RedirectStopReason.NONE ? null : execution.stopReason())
                    .responseValidationField(responseValidationFields.stream().findAny()
                            .map(el -> el.substring(el.lastIndexOf("#") + 1)).orElse(null))
                    .build();

            logger.complete("Protocol: {}, Method: {}, ResponseCode: {}, ResponseTimeInMs: {}, ResponseLength: {}, ResponseWords: {}, ResponseLines: {}",
                    response.protocol(), catsResponse.getHttpMethod(), catsResponse.responseCodeAsString(), elapsedMillis,
                    catsResponse.getContentLengthInBytes(), catsResponse.getNumberOfWordsInResponse(), catsResponse.getNumberOfLinesInResponse());

            return catsResponse;
        } catch (IOException e) {
            if (!execution.redirectChain().isEmpty()) {
                throw new HttpRedirectHandler.RedirectHopException(e, execution.redirectChain());
            }
            throw e;
        }
    }

    private Response executeSingleHop(Request hopRequest, long remainingTimeoutMillis,
                                      AtomicLong networkTimeNanos) throws IOException {
        acquireRateLimitPermit();
        testCaseListener.recordRequestAttempt();
        Call call = okHttpClient.newCall(hopRequest);
        if (remainingTimeoutMillis > 0L) {
            call.timeout().timeout(remainingTimeoutMillis, TimeUnit.MILLISECONDS);
        }
        ExecutionCancellation.onCancel(call::cancel);
        long hopStartNanos = System.nanoTime();
        try {
            return call.execute();
        } finally {
            networkTimeNanos.addAndGet(System.nanoTime() - hopStartNanos);
        }
    }

    private void acquireRateLimitPermit() {
        CatsExecutionCancelledException.check();
        rateLimiter.acquire();
        CatsExecutionCancelledException.check();
    }

    private CatsResponse.CatsResponseBuilder populateCatsResponseFromHttpResponse(Response response) throws IOException {
        List<KeyValuePair<String, String>> responseHeaders = response.headers()
                .toMultimap()
                .entrySet().stream()
                .map(header -> new KeyValuePair<>(header.getKey(), header.getValue().getFirst())).toList();

        BoundedResponseBodyReader.CapturedBody capturedResponse = BoundedResponseBodyReader.read(response, apiArguments.getMaxResponseBytes());
        String rawResponse = capturedResponse.body();
        String jsonResponse = JsonUtils.getAsJsonString(rawResponse);
        String responseContentType = this.getResponseContentType(response);

        int numberOfWords = new StringTokenizer(rawResponse).countTokens();
        int numberOfLines = rawResponse.split("[\r|\n]").length;

        logger.debug("Raw response body: {}", SensitiveDataPolicy.maskResponseBodyForDisplay(rawResponse, reportingArguments));
        logger.debug("Raw response headers: {}", SensitiveDataPolicy.maskHeadersForDisplay(responseHeaders, reportingArguments));

        return CatsResponse.builder()
                .responseCode(response.code())
                .headers(responseHeaders)
                .body(rawResponse)
                .bodyTruncated(capturedResponse.truncated())
                .capturedBodyBytes(capturedResponse.capturedBytes())
                .declaredContentLength(capturedResponse.declaredContentLength())
                .responseBodyLimit(apiArguments.getMaxResponseBytes())
                .jsonBody(JsonParser.parseString(jsonResponse))
                .numberOfLinesInResponse(numberOfLines)
                .contentLengthInBytes(capturedResponse.capturedBytes())
                .responseContentType(responseContentType)
                .numberOfWordsInResponse(numberOfWords);
    }

    private String getResponseContentType(Response response) {
        MediaType defaultResponseMediaType = MediaType.parse(CatsResponse.unknownContentType());
        MediaType mediaType = Optional.ofNullable(response.body().contentType())
                .or(() -> Optional.ofNullable(response.header(HttpHeaders.CONTENT_TYPE)).map(MediaType::parse))
                .orElse(defaultResponseMediaType);
        return String.valueOf(mediaType);
    }

    private boolean shouldStripBodylessContentType(CatsRequest catsRequest, String currentContentType) {
        if (catsRequest.isPreserveContentType() || currentContentType == null) {
            return false;
        }
        String currentBase = baseMediaType(currentContentType);
        String defaultBase = baseMediaType(processingArguments.getDefaultContentType());
        return currentBase.equalsIgnoreCase(defaultBase)
                || "application/x-www-form-urlencoded".equalsIgnoreCase(currentBase)
                || "multipart/form-data".equalsIgnoreCase(currentBase);
    }

    private static String baseMediaType(String contentType) {
        if (contentType == null) {
            return "";
        }
        MediaType parsed = MediaType.parse(contentType);
        if (parsed != null) {
            return parsed.type() + "/" + parsed.subtype();
        }
        int semicolon = contentType.indexOf(';');
        return (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
    }

    private void recordServiceData(ServiceData serviceData) {
        testCaseListener.addPath(serviceData.getContractPath());
        testCaseListener.addContractPath(serviceData.getContractPath());
        testCaseListener.addServer(apiArguments.getServer());
        testCaseListener.addValidJson(serviceData.isValidJson());
    }

    private void recordRequest(CatsRequest catsRequest) {
        testCaseListener.addRequest(catsRequest);
        testCaseListener.addFullRequestPath(catsRequest.effectiveUrl());
    }

    private void recordResponse(CatsResponse catsResponse) {
        testCaseListener.addResponse(catsResponse);
    }

    private void recordRequestAndResponse(CatsRequest catsRequest, CatsResponse catsResponse, ServiceData serviceData) {
        this.recordServiceData(serviceData);
        this.recordRequest(catsRequest);
        this.recordResponse(catsResponse);
    }

    /**
     * Checks if the given header is an authentication header.
     *
     * @param header the header name
     * @return true if the header is an authentication header, false otherwise
     */
    public boolean isAuthenticationHeader(String header) {
        return RequestHeadersAssembler.isAuthenticationHeader(header, wfcAuthProvider);
    }

    public Map<String, String> getEnvironmentVariables() {
        Map<String, String> environmentVariables = new HashMap<>(authArguments.getEnvironmentVariables());
        environmentVariables.put(Parser.DRY_RUN, String.valueOf(filterArguments.isDryRun()));
        return environmentVariables;
    }

    /**
     * Gets authentication headers added by runtime auth providers (such as WFC Auth or {@code --basicAuth})
     * that are not necessarily present in the OpenAPI contract or headers file.
     *
     * @return runtime authentication header names
     */
    public Set<String> getAuthenticationHeaderNames() {
        Set<String> headers = new LinkedHashSet<>(
                wfcAuthProvider == null ? Set.of() : wfcAuthProvider.getAuthenticationHeaderNames());
        if (authArguments != null && authArguments.isBasicAuthSupplied()) {
            headers.add("Authorization");
        }
        return Collections.unmodifiableSet(headers);
    }

    /**
     * Gets authentication query parameter names added by runtime auth providers (such as WFC Auth).
     *
     * @return runtime authentication query parameter names
     */
    public Set<String> getAuthenticationQueryParamNames() {
        return wfcAuthProvider == null ? Set.of() : wfcAuthProvider.getAuthenticationQueryParamNames();
    }

    private String addWfcAuthQueryParams(String url, ServiceData data) {
        if (wfcAuthProvider == null || wfcAuthProvider.getAuthenticationQueryParamNames().stream()
                .anyMatch(param -> data.isFuzzedField(param, RequestTarget.Location.QUERY))) {
            return url;
        }
        if (StringUtils.isNotBlank(data.getIdentity()) && wfcAuthProvider.isEnabled()) {
            return wfcAuthProvider.applyQueryParamsFor(data.getIdentity(), url, okHttpClient);
        }
        String method = data.getHttpMethod() == null ? "" : data.getHttpMethod().name();
        return wfcAuthProvider.applyQueryParams(url, okHttpClient, data.getRelativePath(), method);
    }

    /**
     * Besides reading data from the {@code --refData} file, this method will aso try to
     * correlate POST recorded data with DELETE endpoints in order to maximize success rate of DELETE requests.
     *
     * @param data the current ServiceData context
     * @return the initial payload with reference data replaced and matching POST correlations for DELETE requests
     */
    public String replacePayloadWithRefData(ServiceData data) {
        return replacePayloadWithRefData(data, data.getPayload());
    }

    private String replacePayloadWithRefData(ServiceData data, String initialPayload) {
        return refDataPayloadRewriter.replacePayloadWithRefData(data, initialPayload);
    }

    public void registerSensitiveFieldIfPresent(String fieldPath, String rawExpression, String resolvedValue) {
        refDataPayloadRewriter.registerSensitiveFieldIfPresent(fieldPath, rawExpression, resolvedValue);
    }

    private record EncodedRequestBody(String payload, String contentType, byte[] body, boolean omitBody) {
        EncodedRequestBody(String payload, String contentType) {
            this(payload, contentType, null, false);
        }

        EncodedRequestBody(String payload, String contentType, byte[] body) {
            this(payload, contentType, body, false);
        }

        static EncodedRequestBody omitted(String contentType) {
            return new EncodedRequestBody("", contentType, null, true);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof EncodedRequestBody(String otherPayload, String otherContentType, byte[] otherBody, boolean otherOmit)
                    && Objects.equals(payload, otherPayload)
                    && Objects.equals(contentType, otherContentType)
                    && Arrays.equals(body, otherBody)
                    && omitBody == otherOmit;
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(payload, contentType, omitBody) + Arrays.hashCode(body);
        }

        @Override
        public String toString() {
            return "EncodedRequestBody[payload=" + payload + ", contentType=" + contentType
                    + ", body=" + Arrays.toString(body) + ", omitBody=" + omitBody + "]";
        }
    }
}
