package com.endava.cats.io;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.dsl.api.Parser;
import com.endava.cats.dsl.impl.EnvVariableParser;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.io.util.FormEncoder;
import com.endava.cats.io.util.HttpContent;
import com.endava.cats.io.util.MultipartEncoder;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.QueryParameterSerialization;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.CatsDSLWords;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.RateLimiter;
import com.endava.cats.util.SensitiveDataPolicy;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jayway.jsonpath.PathNotFoundException;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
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
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static com.endava.cats.util.CatsDSLWords.ADDITIONAL_PROPERTIES;

/**
 * This class is responsible for the HTTP interaction with the target server supplied in the {@code --server} parameter
 */
@ApplicationScoped
public class ServiceCaller {
    /**
     * Marker for fields to be removed before calling the service.
     */
    public static final String CATS_REMOVE_FIELD = "cats_remove_field";
    private static final Object SUBSTITUTE_FOR_NULL = "SET_TO_NULL";
    private static final String CATS_HEADER_UUID = "X-Cats-Trace-Id";
    private static final String URL_PATH_SEPARATOR = "/";
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ServiceCaller.class);
    private final FilesArguments filesArguments;
    private final TestCaseListener testCaseListener;
    private final AuthArguments authArguments;
    private final ApiArguments apiArguments;
    private final ProcessingArguments processingArguments;
    private final ReportingArguments reportingArguments;
    private final WfcAuthProvider wfcAuthProvider;
    private final RuntimeResourcePool runtimeResourcePool;
    private final FilterArguments filterArguments;
    private final SessionHealthMonitor sessionHealthMonitor;
    private final AccessOutcomeLedger accessOutcomeLedger;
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
            OkHttpClient.Builder clientBuilder = new OkHttpClient.Builder()
                    .proxy(authArguments.getProxy())
                    .connectTimeout(apiArguments.getConnectionTimeout(), TimeUnit.SECONDS)
                    .callTimeout(apiArguments.getCallTimeout(), TimeUnit.SECONDS)
                    .readTimeout(apiArguments.getReadTimeout(), TimeUnit.SECONDS)
                    .writeTimeout(apiArguments.getWriteTimeout(), TimeUnit.SECONDS)
                    .connectionPool(new ConnectionPool(10, 15, TimeUnit.MINUTES))
                    .retryOnConnectionFailure(true)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .protocols(processingArguments.isHttp2PriorKnowledge() ? List.of(Protocol.H2_PRIOR_KNOWLEDGE) : List.of(Protocol.HTTP_2, Protocol.HTTP_1_1));

            if (authArguments.isMutualTls() || authArguments.isInsecure()) {
                X509TrustManager trustManager = authArguments.isInsecure() ? buildTrustAllManager() : buildDefaultTrustManager();
                clientBuilder.sslSocketFactory(buildSslSocketFactory(trustManager), trustManager);
            }
            if (authArguments.isInsecure()) {
                clientBuilder.hostnameVerifier((_, _) -> true);
            }
            okHttpClient = clientBuilder.build();

            logger.debug("Proxy configuration to be used: {}", authArguments.getProxy());
        } catch (GeneralSecurityException | IOException e) {
            logger.warning("Failed to configure HTTP CLIENT: {}", e.getMessage());
            logger.debug("Stacktrace", e);
        }
    }

    /**
     * Cancels HTTP calls that are active or waiting in the client dispatcher.
     */
    public void cancelActiveCalls() {
        if (okHttpClient != null) {
            okHttpClient.dispatcher().cancelAll();
        }
    }

    private X509TrustManager buildTrustAllManager() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
                //we don't do anything here
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
                //we don't do anything here
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    private X509TrustManager buildDefaultTrustManager() throws GeneralSecurityException {
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init((KeyStore) null);
        return Arrays.stream(trustManagerFactory.getTrustManagers())
                .filter(X509TrustManager.class::isInstance)
                .map(X509TrustManager.class::cast)
                .findFirst()
                .orElseThrow(() -> new GeneralSecurityException("No default X509 trust manager available"));
    }

    private SSLSocketFactory buildSslSocketFactory(X509TrustManager trustManager) throws IOException, GeneralSecurityException {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        KeyManager[] keyManagers = null;

        if (authArguments.isMutualTls()) {
            char[] keystorePassword = Optional.ofNullable(authArguments.getSslKeystorePwd()).orElse("").toCharArray();
            char[] keyPassword = Optional.ofNullable(authArguments.getSslKeyPwd())
                    .orElse(authArguments.getSslKeystorePwd() == null ? "" : authArguments.getSslKeystorePwd())
                    .toCharArray();
            try (InputStream inputStream = new FileInputStream(authArguments.getSslKeystore())) {
                KeyStore keyStore = KeyStore.getInstance("jks");
                keyStore.load(inputStream, keystorePassword);
                KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                keyManagerFactory.init(keyStore, keyPassword);
                keyManagers = keyManagerFactory.getKeyManagers();
            }
        }
        sslContext.init(keyManagers, new TrustManager[]{trustManager}, new SecureRandom());
        return sslContext.getSocketFactory();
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
        boolean sendBody = data.hasRequestBody() || data.getAllMutationTargets().contains(RequestTarget.requestBody());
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
            recordAuthenticationOutcome(data, response);
            this.recordAccessOutcome(data, catsRequest, response, requestIdentity, resolvedRequest.pathParamsPayload());
            CatsRequest effectiveRequest = catsRequest;
            if (shouldRetryWithoutAuthentication(data, catsRequest, response)) {
                RetryOutcome retried = retryWithoutAuthentication(catsRequest, data, response);
                effectiveRequest = retried.request();
                response = retried.response();
                if (retried.retried()) {
                    AccessOutcomeLedger.Identity retryIdentity = classifyRequestIdentity(data, effectiveRequest);
                    this.recordRetriedRequestIdentity(retryIdentity);
                    this.recordAccessOutcome(data, effectiveRequest, response, retryIdentity,
                            resolvedRequest.pathParamsPayload());
                }
            }

            this.recordResponse(response);
            this.observeRuntimeResources(data, effectiveRequest, response, resolvedRequest);
            return response;
        } catch (IOException | IllegalStateException e) {
            this.discardRuntimeCorrelations(resolvedRequest);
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

    private void recordAuthenticationOutcome(ServiceData data, CatsResponse response) {
        if (!data.hasDeclaredMutation() && !isExplicitSecondaryIdentity(data)) {
            wfcAuthProvider.recordOutcome(
                    data.getRelativePath(), data.getHttpMethod() == null ? "" : data.getHttpMethod().name(),
                    response.getResponseCode());
        }
        if (StringUtils.isNotBlank(data.getIdentity())) {
            sessionHealthMonitor.recordOutcome(data.getRelativePath(), data.getHttpMethod(), response.getResponseCode(),
                    hasIntactCredentials(data), data.getIdentity());
        } else {
            sessionHealthMonitor.recordOutcome(data.getRelativePath(), data.getHttpMethod(), response.getResponseCode(),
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
        if (!hasRequestAuthenticationHeaders(catsRequest)) {
            return false;
        }
        if (data.getHttpMethod() == HttpMethod.OPTIONS) {
            return (response.getResponseCode() == 401 || response.getResponseCode() == 403)
                    && response.getHeader("Allow") == null;
        }
        return !data.hasDeclaredMutation() && response.getResponseCode() == 401
                && wfcAuthProvider != null && wfcAuthProvider.isEnabled()
                && !wfcAuthProvider.hasAnyRequestSucceeded();
    }

    private boolean hasRequestAuthenticationHeaders(CatsRequest catsRequest) {
        return catsRequest.getHeaders() != null
                && catsRequest.getHeaders().stream().anyMatch(header -> this.isAuthenticationHeader(header.getKey()));
    }

    private RetryOutcome retryWithoutAuthentication(CatsRequest catsRequest, ServiceData data,
                                                    CatsResponse initialResponse) throws IOException {
        List<KeyValuePair<String, Object>> unauthenticatedHeaders = catsRequest.getHeaders().stream()
                .filter(header -> !this.isAuthenticationHeader(header.getKey()))
                .toList();
        CatsRequest retryRequest = catsRequest.toBuilder()
                .headers(unauthenticatedHeaders)
                .build();
        CatsResponse retryResponse = this.callService(retryRequest, data.getResponseValidationFields());
        boolean recovered = ResponseCodeFamily.is2xxCode(retryResponse.getResponseCode())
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
        boolean hasAuth = hasRequestAuthenticationHeaders(catsRequest) || hasRequestAuthenticationQueryParams(catsRequest);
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
        if ((wfcAuthProvider != null && wfcAuthProvider.isEnabled())
                || (authArguments != null && authArguments.isBasicAuthSupplied())) {
            return true;
        }
        Map<String, Object> suppliedHeaders = Objects.requireNonNullElse(resolveHeadersForOperation(data), Map.of());
        return suppliedHeaders.keySet().stream().anyMatch(this::isAuthenticationHeader)
                || data.getHeaders().stream().anyMatch(h -> isAuthenticationHeader(h.getName()));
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
        if (accessOutcomeLedger == null || isWfcAuthBootstrapInProgress()) {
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
            String basePath = extractServerBasePath(apiArguments.getServer());
            String relativePath = !basePath.isEmpty() && rawPath.startsWith(basePath + URL_PATH_SEPARATOR)
                    ? rawPath.substring(basePath.length()) : rawPath;
            return matchPathTemplateValues(contractPath, relativePath);
        } catch (IllegalArgumentException _) {
            return Map.of();
        }
    }

    private static Map<String, String> matchPathTemplateValues(String template, String actualPath) {
        String[] templateSegments = template.split("/", -1);
        String[] actualSegments = actualPath.split("/", -1);
        if (templateSegments.length != actualSegments.length) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < templateSegments.length; i++) {
            String seg = templateSegments[i];
            if (seg.startsWith("{") && seg.endsWith("}") && seg.length() > 2) {
                values.put(seg.substring(1, seg.length() - 1), actualSegments[i]);
            } else if (!seg.equals(actualSegments[i])) {
                return Map.of();
            }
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
        if (!data.isReplaceRefData()) {
            return payload;
        }
        try {
            List<FieldCorrelationRule> rules = filesArguments.getConfiguredCorrelations();
            if (rules.isEmpty()) {
                return payload;
            }
            Set<String> protectedFields = data.getAllMutationTargets().stream()
                    .filter(t -> t.location() == RequestTarget.Location.BODY || t.location() == RequestTarget.Location.QUERY)
                    .map(t -> FieldCorrelationEvaluator.normalizeFieldPath(t.name()))
                    .collect(Collectors.toSet());
            String pathKey = Optional.ofNullable(data.getContractPath()).orElse(data.getRelativePath());
            return FieldCorrelationEvaluator.applyRequestCorrelations(
                    pathKey, data.getHttpMethod(), payload, rules, getHeaderParserContext(data), protectedFields);
        } catch (Exception e) {
            logger.debug("Unable to apply field correlation rules", e);
            return payload;
        }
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
        String decodedUrl = CatsUtil.unescapeCurlyBrackets(apiArguments.getServer() + data.getRelativePath());
        logger.debug("Decoded URL: {}", SensitiveDataPolicy.maskUrlForDisplay(decodedUrl, reportingArguments));
        if (!data.isReplaceUrlParams()) {
            String actualUrl = this.replacePathParams(decodedUrl, processedPayload, data);
            return this.addWfcAuthQueryParams(this.replaceRemovedParams(actualUrl), data);
        }

        String url = this.getPathWithRefDataReplacedForHttpEntityRequests(data, apiArguments.getServer() + data.getRelativePath());

        if (!data.hasRequestBody()) {
            boolean mutatedBodyOnNonBodyMethod = data.getAllMutationTargets().contains(RequestTarget.requestBody());
            String pathSourcePayload = mutatedBodyOnNonBodyMethod && StringUtils.isNotEmpty(pathParamsPayload)
                    ? pathParamsPayload : processedPayload;
            url = this.getPathWithRefDataReplacedForNonHttpEntityRequests(data, pathSourcePayload, apiArguments.getServer() + data.getRelativePath());
            if (!mutatedBodyOnNonBodyMethod) {
                url = this.addUriParams(processedPayload, data, url);
            }
        }
        url = this.addPathParamsIfNotReplaced(url, pathParamsPayload);
        if (data.hasRequestBody()) {
            url = this.addQueryParamsFromPathParamsPayload(url, data, pathParamsPayload);
        }
        url = this.addAdditionalQueryParams(url, data);
        url = this.addWfcAuthQueryParams(url, data);
        logger.debug("Replaced URL: {}", SensitiveDataPolicy.maskUrlForDisplay(url, reportingArguments));
        return url;
    }

    String addPathParamsIfNotReplaced(String url, String pathParamsPayload) {
        logger.debug("Using the following path params payload {} for path {}", pathParamsPayload, url);

        Set<String> pathVariables = OpenApiUtils.getPathVariables(url);
        logger.debug("Path variables found in the URL: {}", pathVariables);

        for (String pathVariable : pathVariables) {
            Object rawValue = JsonUtils.getVariableFromJson(pathParamsPayload, pathVariable);
            String pathValue = formatPathVariableValue(rawValue);
            url = url.replace("{" + pathVariable + "}", CatsUtil.urlEncodePathSegment(pathValue));
        }
        return url;
    }

    private static String formatPathVariableValue(Object value) {
        if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
            String serialized = JsonUtils.serialize(value);
            if (serialized != null) {
                return serialized;
            }
        }
        return String.valueOf(value);
    }

    String addQueryParamsFromPathParamsPayload(String url, ServiceData data) {
        return addQueryParamsFromPathParamsPayload(url, data, data.getPathParamsPayload());
    }

    private String addQueryParamsFromPathParamsPayload(String url, ServiceData data, String pathParamsPayload) {
        Set<String> queryParams = data.getQueryParams();

        if (StringUtils.isEmpty(pathParamsPayload) || queryParams.isEmpty()) {
            return url;
        }

        logger.debug("Adding query params {} from pathParamsPayload {} for body method", queryParams, pathParamsPayload);
        HttpUrl.Builder httpUrl = HttpUrl.get(url).newBuilder();

        for (String queryParam : queryParams) {
            Object paramValue = JsonUtils.getVariableFromJson(pathParamsPayload, queryParam);
            if (paramValue != null && !JsonUtils.NOT_SET.equals(String.valueOf(paramValue))) {
                String serializedValue = JsonUtils.serialize(paramValue);
                if (serializedValue != null) {
                    buildQueryParameter(queryParam, JsonParser.parseString(serializedValue), data)
                            .forEach(param -> httpUrl.addQueryParameter(param.getKey(), param.getValue()));
                }
            }
        }

        return httpUrl.build().toString();
    }

    String addAdditionalQueryParams(String startingUrl, String currentPath) {
        return addAdditionalQueryParams(startingUrl, currentPath, Map.of());
    }

    String addAdditionalQueryParams(String startingUrl, ServiceData data) {
        return addAdditionalQueryParams(startingUrl, data.getRelativePath(), getHeaderParserContext(data));
    }

    private String addAdditionalQueryParams(String startingUrl, String currentPath, Map<String, String> context) {
        HttpUrl.Builder httpUrl = HttpUrl.get(startingUrl).newBuilder();

        for (Map.Entry<String, Object> queryParamEntry : filesArguments.getAdditionalQueryParamsForPath(currentPath).entrySet()) {
            String value = DynamicValueResolver.resolve(String.valueOf(queryParamEntry.getValue()), context);
            httpUrl.addQueryParameter(queryParamEntry.getKey(), value);
        }

        return httpUrl.build().toString();
    }

    private EncodedRequestBody encodeRequestBody(String payload, ServiceData data) {
        if (!data.hasRequestBody()) {
            return new EncodedRequestBody(payload, data.getContentType());
        }
        return switch (data.getPayloadFormat()) {
            case JSON -> new EncodedRequestBody(payload, data.getContentType());
            case FORM -> encodeFormPayload(payload, data);
            case XML -> {
                boolean stripRootIdOnPost = data.getHttpMethod() == HttpMethod.POST && !data.hasDeclaredMutation();
                yield new EncodedRequestBody(
                        XmlPayloadEncoder.encode(payload, data.getReqSchema(), data.getSchemaMap(), stripRootIdOnPost),
                        data.getContentType());
            }
            case TEXT -> new EncodedRequestBody(encodeTextPayload(payload, data.isValidJson()), data.getContentType());
            case NDJSON ->
                    new EncodedRequestBody(encodeNdjsonPayload(payload, data.isValidJson()), data.getContentType());
            case MULTIPART -> encodeMultipartPayload(payload, data);
            case UNKNOWN ->
                    throw new IllegalArgumentException("Unsupported request Content-Type '" + data.getContentType() + "'");
        };
    }

    private EncodedRequestBody encodeMultipartPayload(String payload, ServiceData data) {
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
        List<KeyValuePair<String, Object>> headers = new ArrayList<>();
        String effectiveContentType = this.getContentType(data.getHttpMethod(), contentType);

        this.addMandatoryHeaders(data, effectiveContentType, headers);
        this.addSuppliedHeaders(data, headers);
        if (!data.isFuzzedHeader(HttpHeaders.CONTENT_TYPE)) {
            replaceHeaderWithUserSuppliedHeader(headers, HttpHeaders.CONTENT_TYPE, effectiveContentType);
        }
        this.addWfcAuthHeaders(data, headers);
        reportingArguments.registerSensitiveHeaders(wfcAuthProvider.getAuthenticationHeaderNames());
        reportingArguments.registerSensitiveQueryParams(wfcAuthProvider.getAuthenticationQueryParamNames());
        this.removeSkippedHeaders(data, headers);
        this.addBasicAuth(data, headers);

        return Collections.unmodifiableList(headers);
    }

    private String addUriParams(String processedPayload, ServiceData data, String currentUrl) {
        if (StringUtils.isNotEmpty(processedPayload) && !"null".equalsIgnoreCase(processedPayload)) {
            HttpUrl.Builder httpUrl = HttpUrl.get(currentUrl).newBuilder();
            List<KeyValuePair<String, String>> queryParams = this.buildQueryParameters(processedPayload, data);
            for (KeyValuePair<String, String> param : queryParams) {
                httpUrl.addQueryParameter(param.getKey(), param.getValue());
            }
            return httpUrl.build().toString();
        }

        return currentUrl;
    }

    /**
     * Parameters in the URL will be replaced with actual values supplied in the {@code --urlParams} and {@code filesArguments.getRefData()} file.
     *
     * @param data        the service data
     * @param startingUrl initial url constructed from contract
     * @return the URL with variables replaced based on the supplied values
     */
    private String getPathWithRefDataReplacedForNonHttpEntityRequests(ServiceData data, String processedPayload, String startingUrl) {
        String actualUrl = this.filesArguments.replacePathWithUrlParams(startingUrl);

        if (StringUtils.isNotEmpty(processedPayload)) {
            actualUrl = this.replacePathParams(actualUrl, processedPayload, data);
            actualUrl = this.replaceRemovedParams(actualUrl);
        } else {
            actualUrl = this.replacePathWithRefData(data, actualUrl);
        }

        return actualUrl;
    }

    private String getPathWithRefDataReplacedForHttpEntityRequests(ServiceData data, String startingUrl) {
        String actualUrl = this.filesArguments.replacePathWithUrlParams(startingUrl);
        return this.replacePathWithRefData(data, actualUrl);
    }

    private String replaceRemovedParams(String path) {
        return path.replaceAll("\\{(.*?)}", "");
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
        return rateLimitRetryPolicy.execute(catsRequest,
                () -> executeOnce(request, catsRequest, responseValidationFields));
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
        String rawTarget = data.getRawRequestTarget();
        if (StringUtils.isBlank(rawTarget)) {
            return null;
        }
        if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
            return rawTarget;
        }
        String resolved = resolveRemainingPathPlaceholders(rawTarget, data, processedPayload, pathParamsPayload);
        String basePath = extractServerBasePath(apiArguments.getServer());
        if (!basePath.isEmpty() && !resolved.equals(basePath) && !resolved.startsWith(basePath + "/")) {
            resolved = resolved.startsWith("/") ? basePath + resolved : basePath + "/" + resolved;
        }
        return appendConstructedQuery(resolved, constructedUrl);
    }

    private String resolveRemainingPathPlaceholders(String rawTarget, ServiceData data, String processedPayload, String pathParamsPayload) {
        if (!rawTarget.contains("{")) {
            return rawTarget;
        }
        String resolved = data.isReplaceUrlParams()
                ? this.replacePathWithRefData(data, this.filesArguments.replacePathWithUrlParams(rawTarget))
                : rawTarget;
        if (!data.hasRequestBody() && StringUtils.isNotEmpty(processedPayload)) {
            resolved = this.replacePathParams(resolved, processedPayload, data);
        }
        resolved = this.addPathParamsIfNotReplaced(resolved, pathParamsPayload);
        return this.replaceRemovedParams(resolved);
    }

    private static String extractServerBasePath(String server) {
        if (StringUtils.isBlank(server)) {
            return "";
        }
        try {
            String rawPath = URI.create(server).getRawPath();
            if (StringUtils.isBlank(rawPath) || "/".equals(rawPath)) {
                return "";
            }
            return rawPath.endsWith("/") ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        } catch (IllegalArgumentException _) {
            return "";
        }
    }

    private static String appendConstructedQuery(String target, String constructedUrl) {
        if (target.contains("?") || StringUtils.isBlank(constructedUrl)) {
            return target;
        }
        int queryStart = constructedUrl.indexOf('?');
        return queryStart >= 0 ? target + constructedUrl.substring(queryStart) : target;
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

    private void addBasicAuth(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        if (authArguments.isBasicAuthSupplied() && !data.isFuzzedHeader("Authorization")
                && data.getSkippedHeaders().stream().noneMatch("Authorization"::equalsIgnoreCase)) {
            headers.add(new KeyValuePair<>("Authorization", authArguments.getBasicAuthHeader()));
        }
    }

    private void removeSkippedHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        for (String skippedHeader : data.getSkippedHeaders()) {
            headers.removeIf(header -> header.getKey().equalsIgnoreCase(skippedHeader));
        }
    }


    private boolean shouldStripBodylessContentType(CatsRequest catsRequest, String currentContentType) {
        if (catsRequest.isPreserveContentType() || currentContentType == null) {
            return false;
        }
        String currentBase = baseMediaType(currentContentType);
        String defaultBase = baseMediaType(processingArguments.getDefaultContentType());
        return currentBase.equalsIgnoreCase(defaultBase)
                || "application/x-www-form-urlencoded".equalsIgnoreCase(currentBase);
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

    private String replacePathParams(String path, String processedPayload, ServiceData data) {
        Set<String> pathVariables = OpenApiUtils.getPathVariables(path);
        if (pathVariables.isEmpty()) {
            return path;
        }
        String payloadAsJson = JsonUtils.parseOrConvertToJsonElement(processedPayload).toString();
        String currentPath = path;

        for (String pathVariable : pathVariables) {
            Object pathElementValue = JsonUtils.getVariableFromJson(payloadAsJson, pathVariable);
            data.getPathParams().add(pathVariable);
            currentPath = currentPath.replace("{" + pathVariable + "}",
                    CatsUtil.urlEncodePathSegment(formatPathVariableValue(pathElementValue)));
        }
        return currentPath;
    }

    private void addMandatoryHeaders(ServiceData data, String contentType, List<KeyValuePair<String, Object>> headers) {
        data.getHeaders().forEach(header -> headers.add(new KeyValuePair<>(header.getName(), header.getValue())));
        String defaultAccept = Optional.ofNullable(data.getAcceptHeader()).orElseGet(processingArguments::getDefaultContentType);
        addIfNotPresent(HttpHeaders.ACCEPT, defaultAccept, data, headers);
        addIfNotPresent(HttpHeaders.CONTENT_TYPE, contentType, data, headers);
        addIfNotPresent(HttpHeaders.USER_AGENT, apiArguments.getUserAgent(testCaseListener.getCurrentTestCaseNumber(), testCaseListener.getCurrentFuzzer()), data, headers);
        addIfNotPresent(CATS_HEADER_UUID, testCaseListener.getTestIdentifier(), data, headers);
    }

    private String getContentType(HttpMethod method, String defaultContentType) {
        return method == HttpMethod.PATCH && processingArguments.isRfc7396() ? JsonUtils.JSON_PATCH : defaultContentType;
    }

    private void addIfNotPresent(String headerName, String headerValue, ServiceData data, List<KeyValuePair<String, Object>> headers) {
        boolean notExists = data.getHeaders().stream().noneMatch(catsHeader -> catsHeader.getName().equalsIgnoreCase(headerName));
        if (notExists) {
            headers.add(new KeyValuePair<>(headerName, headerValue));
        }
    }

    private List<KeyValuePair<String, String>> buildQueryParameters(String payload, ServiceData data) {
        List<KeyValuePair<String, String>> queryParams = new ArrayList<>();
        JsonElement jsonElement = JsonUtils.parseOrConvertToJsonElement(payload);
        if (!jsonElement.isJsonObject()) {
            return queryParams;
        }
        Map<String, QueryParameterSerialization> serializations = Optional.ofNullable(data.getQueryParameterSerializations())
                .orElseGet(Collections::emptyMap);

        for (Map.Entry<String, JsonElement> child : ((JsonObject) jsonElement).entrySet()) {
            boolean namedQueryParameter = data.getQueryParams().contains(child.getKey())
                    || serializations.containsKey(child.getKey())
                    || CatsDSLWords.isExtraField(child.getKey());
            if (child.getValue().isJsonObject() && !namedQueryParameter && !data.getPathParams().contains(child.getKey())) {
                queryParams.addAll(this.buildQueryParameters(child.getValue().toString(), data));
            } else if (!data.getPathParams().contains(child.getKey()) || data.getQueryParams().contains(child.getKey()) || CatsDSLWords.isExtraField(child.getKey())) {
                if (child.getValue().isJsonNull()) {
                    logger.debug("Not adding null query parameter {}", child.getKey());
                } else {
                    queryParams.addAll(buildQueryParameter(child.getKey(), child.getValue(), data));
                }
            }
        }
        return queryParams;
    }

    private List<KeyValuePair<String, String>> buildQueryParameter(String name, JsonElement value, ServiceData data) {
        QueryParameterSerialization serialization = Optional.ofNullable(data.getQueryParameterSerializations())
                .orElseGet(Collections::emptyMap)
                .getOrDefault(name, QueryParameterSerialization.defaults());

        if (value.isJsonObject()) {
            return buildObjectQueryParameter(name, value.getAsJsonObject(), serialization);
        }
        if (!value.isJsonArray()) {
            return List.of(new KeyValuePair<>(name, value.getAsString()));
        }

        List<String> values = queryParameterValues(value.getAsJsonArray());
        if (values.isEmpty()) {
            return Collections.emptyList();
        }

        if (QueryParameterSerialization.FORM.equals(serialization.style()) && serialization.explode()) {
            return values.stream().map(item -> new KeyValuePair<>(name, item)).toList();
        }

        return List.of(new KeyValuePair<>(name, String.join(queryParameterDelimiter(serialization), values)));
    }

    private List<KeyValuePair<String, String>> buildObjectQueryParameter(String name, JsonObject value,
                                                                         QueryParameterSerialization serialization) {
        if (QueryParameterSerialization.DEEP_OBJECT.equals(serialization.style())) {
            List<KeyValuePair<String, String>> parameters = new ArrayList<>();
            value.entrySet().forEach(entry -> addDeepObjectQueryParameters(
                    name + "[" + entry.getKey() + "]", entry.getValue(), parameters));
            return List.copyOf(parameters);
        }

        if (QueryParameterSerialization.FORM.equals(serialization.style()) && serialization.explode()) {
            return value.entrySet().stream()
                    .filter(entry -> !entry.getValue().isJsonNull())
                    .map(entry -> new KeyValuePair<>(entry.getKey(), queryParameterValue(entry.getValue())))
                    .toList();
        }

        List<String> values = new ArrayList<>();
        value.entrySet().stream()
                .filter(entry -> !entry.getValue().isJsonNull())
                .forEach(entry -> {
                    values.add(entry.getKey());
                    values.add(queryParameterValue(entry.getValue()));
                });
        if (values.isEmpty()) {
            return Collections.emptyList();
        }

        return List.of(new KeyValuePair<>(name, String.join(queryParameterDelimiter(serialization), values)));
    }

    private String queryParameterDelimiter(QueryParameterSerialization serialization) {
        return switch (serialization.style()) {
            case "spaceDelimited" -> " ";
            case "pipeDelimited" -> "|";
            default -> ",";
        };
    }

    private void addDeepObjectQueryParameters(String name, JsonElement value,
                                              List<KeyValuePair<String, String>> parameters) {
        if (value.isJsonNull()) {
            return;
        }
        if (value.isJsonObject()) {
            value.getAsJsonObject().entrySet().forEach(entry -> addDeepObjectQueryParameters(
                    name + "[" + entry.getKey() + "]", entry.getValue(), parameters));
        } else if (value.isJsonArray()) {
            value.getAsJsonArray().forEach(item -> addDeepObjectQueryParameters(name, item, parameters));
        } else {
            parameters.add(new KeyValuePair<>(name, value.getAsString()));
        }
    }

    private List<String> queryParameterValues(Iterable<JsonElement> values) {
        List<String> result = new ArrayList<>();
        values.forEach(item -> {
            if (!item.isJsonNull()) {
                result.add(queryParameterValue(item));
            }
        });
        return result;
    }

    private String queryParameterValue(JsonElement value) {
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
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

    private void addSuppliedHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        Map<String, Object> userSuppliedHeaders = Objects.requireNonNullElse(resolveHeadersForOperation(data), Map.of());
        logger.debug("Path {} (including ALL headers) has the following headers: {}", data.getContractPath(),
                SensitiveDataPolicy.maskHeadersForDisplay(userSuppliedHeaders, reportingArguments));

        Map<String, String> headerParserContext = getHeaderParserContext(data);
        Map<String, String> suppliedHeaders = userSuppliedHeaders.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,
                        entry -> Objects.requireNonNullElse(
                                DynamicValueResolver.resolve(String.valueOf(entry.getValue()), headerParserContext), "")));

        for (Map.Entry<String, String> suppliedHeader : suppliedHeaders.entrySet()) {
            if (isProtectedHeader(data, suppliedHeader.getKey())) {
                continue;
            }
            if (data.isAddUserHeaders()) {
                this.replaceHeaderIfNotFuzzed(headers, data, suppliedHeader);
            } else if (this.isSuppliedHeaderInFuzzData(data, suppliedHeader) || this.isAuthenticationHeader(suppliedHeader.getKey())) {
                replaceHeaderWithUserSuppliedHeader(headers, suppliedHeader.getKey(), suppliedHeader.getValue());
            }
        }
    }

    private static boolean isProtectedHeader(ServiceData data, String headerName) {
        return data.getProtectedHeaders() != null
                && data.getProtectedHeaders().stream().anyMatch(h -> h.equalsIgnoreCase(headerName));
    }

    private Map<String, String> getHeaderParserContext(ServiceData data) {
        Map<String, String> context = new HashMap<>(authArguments.getDynamicVariablesContext());
        context.putAll(data.getDynamicVariables());
        return context;
    }

    private static void replaceHeaderWithUserSuppliedHeader(List<KeyValuePair<String, Object>> headers, String headerName, Object headerValue) {
        /* We need to make sure we add the same number of headers back as this is important for some Fuzzers*/
        Predicate<KeyValuePair<String, Object>> headersToFilter = header -> header.getKey().equalsIgnoreCase(headerName);
        long howManyHeadersToRemove = Math.max(headers.stream().filter(headersToFilter).count(), 1);
        headers.removeIf(headersToFilter);

        LongStream.range(0, howManyHeadersToRemove)
                .forEach(_ -> headers.add(new KeyValuePair<>(headerName, headerValue)));
    }

    private boolean isSuppliedHeaderInFuzzData(ServiceData data, Map.Entry<String, String> suppliedHeader) {
        return data.getHeaders().stream().anyMatch(catsHeader -> catsHeader.getName().equalsIgnoreCase(suppliedHeader.getKey()));
    }

    /**
     * Checks if the given header is an authentication header.
     *
     * @param header the header name
     * @return true if the header is an authentication header, false otherwise
     */
    public boolean isAuthenticationHeader(String header) {
        Set<String> wfcHeaders = wfcAuthProvider == null ? Set.of() : wfcAuthProvider.getAuthenticationHeaderNames();
        return SensitiveDataPolicy.isSensitiveHeader(header, wfcHeaders, false);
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

    private void addWfcAuthHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        if (wfcAuthProvider == null) {
            return;
        }
        Map<String, String> wfcHeaders;
        if (StringUtils.isNotBlank(data.getIdentity()) && wfcAuthProvider.isEnabled()) {
            wfcHeaders = wfcAuthProvider.headersFor(data.getIdentity(), okHttpClient);
        } else {
            String method = data.getHttpMethod() == null ? "" : data.getHttpMethod().name();
            wfcHeaders = wfcAuthProvider.getHeaders(okHttpClient, data.getRelativePath(), method);
        }
        wfcHeaders.entrySet().stream().filter(entry -> !data.isFuzzedHeader(entry.getKey()))
                .forEach(entry -> replaceHeaderWithUserSuppliedHeader(headers, entry.getKey(), entry.getValue()));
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

    private void replaceHeaderIfNotFuzzed(List<KeyValuePair<String, Object>> headers, ServiceData data, Map.Entry<String, String> suppliedHeader) {
        if (!data.isFuzzedHeader(suppliedHeader.getKey())) {
            replaceHeaderWithUserSuppliedHeader(headers, suppliedHeader.getKey(), suppliedHeader.getValue());
        } else {
            /* There are 2 cases when we want to mix the supplied header with the fuzzed one: if the fuzzing is TRAIL or PREFIX we want to try this behavior on a valid header value */
            KeyValuePair<String, Object> existingHeader = headers.stream()
                    .filter(header -> header.getKey().equalsIgnoreCase(suppliedHeader.getKey()))
                    .findFirst()
                    .orElse(new KeyValuePair<>("", ""));

            Object finalHeaderValue = FuzzingStrategy.mergeFuzzing(existingHeader.getValue(), suppliedHeader.getValue());
            replaceHeaderWithUserSuppliedHeader(headers, suppliedHeader.getKey(), finalHeaderValue);
            logger.debug("Header's [{}] fuzzing will merge with the supplied header value from headers.yml. Final header value {}", suppliedHeader.getKey(), finalHeaderValue);
        }
    }

    private Map<String, Object> resolveHeadersForOperation(ServiceData data) {
        return FilesArguments.resolveHeaders(filesArguments, data.getContractPath(), data.getHttpMethod());
    }

    private Map<String, Object> resolveRefDataForOperation(ServiceData data) {
        return FilesArguments.resolveRefData(filesArguments, data.getRelativePath(), data.getHttpMethod());
    }

    private String replacePathWithRefData(ServiceData data, String currentUrl) {
        Map<String, Object> currentPathRefData = resolveRefDataForOperation(data);
        logger.debug("Path reference data replacement: path {} has the following reference data: {}", data.getRelativePath(), currentPathRefData);

        for (Map.Entry<String, Object> entry : currentPathRefData.entrySet()) {
            String valueToReplace = DynamicValueResolver.resolve(String.valueOf(entry.getValue()), authArguments.getDynamicVariablesContext());
            currentUrl = currentUrl.replace("{" + entry.getKey() + "}", CatsUtil.urlEncodePathSegment(valueToReplace));
            data.getPathParams().add(entry.getKey());
        }

        return currentUrl;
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
        if (!data.getPayloadFormat().supportsNamedFields() || !data.isReplaceRefData() || "null".equals(initialPayload)) {
            logger.note("Bypassing reference data replacement for path {}!", data.getRelativePath());
            return initialPayload;
        } else {
            Map<String, Object> refDataForCurrentPath = resolveRefDataForOperation(data);
            logger.debug("Payload reference data replacement: path {} has the following reference data: {}",
                    data.getRelativePath(), SensitiveDataPolicy.maskFieldsForDisplay(refDataForCurrentPath, reportingArguments));

            Map<String, Object> refDataWithoutAdditionalProperties =
                    refDataForCurrentPath.entrySet().stream()
                            .filter(e -> !e.getKey().matches(ADDITIONAL_PROPERTIES))
                            .collect(Collectors.toMap(
                                    Map.Entry::getKey,
                                    e -> Objects.requireNonNullElse(e.getValue(), SUBSTITUTE_FOR_NULL)));
            String payload = initialPayload;

            /*this will override refData for DELETE requests in order to provide valid entities that will get deleted*/
            refDataWithoutAdditionalProperties.putAll(this.getPathParamFromCorrespondingPostIfDelete(data));

            for (Map.Entry<String, Object> entry : refDataWithoutAdditionalProperties.entrySet()) {
                payload = replaceRefDataEntry(data, entry, payload);
            }

            payload = CatsUtil.setAdditionalPropertiesToPayload(refDataForCurrentPath, payload);

            logger.debug("Final payload after reference data replacement: {}", SensitiveDataPolicy.maskPayloadForDisplay(payload, reportingArguments));

            return payload;
        }
    }

    public void registerSensitiveFieldIfPresent(String fieldPath, String rawExpression, String resolvedValue) {
        if (reportingArguments == null || StringUtils.isBlank(resolvedValue)
                || EnvVariableParser.isMissing(resolvedValue)
                || CATS_REMOVE_FIELD.equalsIgnoreCase(resolvedValue)
                || SUBSTITUTE_FOR_NULL.equals(resolvedValue)) {
            return;
        }
        SensitiveDataPolicy.extractEnvVariableName(rawExpression)
                .ifPresent(envVar -> reportingArguments.registerSensitiveField(fieldPath, envVar, resolvedValue, rawExpression));
    }

    private String replaceRefDataEntry(ServiceData data, Map.Entry<String, Object> entry, String payload) {
        Object refDataValue = entry.getValue();
        String rawKey = entry.getKey();
        String targetKey = (!JsonUtils.isFieldInJson(payload, rawKey) && rawKey != null && rawKey.contains("."))
                ? FieldCorrelationEvaluator.normalizeFieldPath(rawKey)
                : rawKey;
        if (refDataValue instanceof String str) {
            Map<String, String> context = new HashMap<>(authArguments.getDynamicVariablesContext());
            context.put(Parser.REQUEST, payload);
            refDataValue = DynamicValueResolver.resolveAsTypedValue(str, context);
            if (refDataValue != null) {
                registerSensitiveFieldIfPresent(targetKey, str, String.valueOf(refDataValue));
            }
        }
        if (SUBSTITUTE_FOR_NULL.equals(String.valueOf(refDataValue))) {
            refDataValue = null;
        }
        try {
            String fuzzedFieldKey = FieldCorrelationEvaluator.normalizeFieldPath(targetKey);
            if (isAncestorOfFuzzedField(data, fuzzedFieldKey)) {
                logger.debug("Skipping refData key {} because a child field is deliberately mutated", targetKey);
                return payload;
            }
            if (CATS_REMOVE_FIELD.equalsIgnoreCase(String.valueOf(refDataValue))) {
                payload = JsonUtils.deleteNode(payload, targetKey);
            } else {
                logger.debug("Replacing field {} with value {}", targetKey,
                        SensitiveDataPolicy.maskFieldValueForDisplay(targetKey, refDataValue, reportingArguments));
                FuzzingStrategy fuzzingStrategy = FuzzingStrategy.replace().withData(refDataValue);
                boolean mergeFuzzing = isFuzzedTarget(data, targetKey, fuzzedFieldKey);
                payload = FuzzingStrategy.replaceField(payload, targetKey, fuzzingStrategy, mergeFuzzing).json();
            }
        } catch (PathNotFoundException _) {
            logger.debug("Ref data key {} was not found within the payload!", targetKey);
        }
        return payload;
    }

    private static boolean isFuzzedTarget(ServiceData data, String rawKey, String normalizedKey) {
        return isFuzzedAtAnyPayloadLocation(data, normalizedKey)
                || (!normalizedKey.equals(rawKey) && isFuzzedAtAnyPayloadLocation(data, rawKey));
    }

    private static boolean isFuzzedAtAnyPayloadLocation(ServiceData data, String fieldKey) {
        return data.isFuzzedField(fieldKey, RequestTarget.Location.BODY)
                || data.isFuzzedField(fieldKey, RequestTarget.Location.PATH)
                || data.isFuzzedField(fieldKey, RequestTarget.Location.QUERY);
    }

    private static boolean isAncestorOfFuzzedField(ServiceData data, String normalizedKey) {
        if (StringUtils.isBlank(normalizedKey)) {
            return false;
        }
        String prefix = normalizedKey + "#";
        return data.getAllMutationTargets().stream()
                .filter(target -> target.location() == RequestTarget.Location.BODY
                        || target.location() == RequestTarget.Location.QUERY)
                .map(target -> FieldCorrelationEvaluator.normalizeFieldPath(target.name()))
                .anyMatch(targetPath -> targetPath.regionMatches(true, 0, prefix, 0, prefix.length()));
    }

    private record EncodedRequestBody(String payload, String contentType, byte[] body) {
        EncodedRequestBody(String payload, String contentType) {
            this(payload, contentType, null);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof EncodedRequestBody(String otherPayload, String otherContentType, byte[] otherBody)
                    && Objects.equals(payload, otherPayload)
                    && Objects.equals(contentType, otherContentType)
                    && Arrays.equals(body, otherBody);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(payload, contentType) + Arrays.hashCode(body);
        }

        @Override
        public String toString() {
            return "EncodedRequestBody[payload=" + payload + ", contentType=" + contentType
                    + ", body=" + Arrays.toString(body) + "]";
        }
    }
}
