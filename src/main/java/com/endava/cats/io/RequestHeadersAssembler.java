package com.endava.cats.io;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.strategy.FuzzingStrategy;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import okhttp3.OkHttpClient;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

final class RequestHeadersAssembler {
    private static final String CATS_HEADER_UUID = "X-Cats-Trace-Id";

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(RequestHeadersAssembler.class);
    private final Arguments arguments;
    private final Observers observers;
    private final Supplier<WfcAuthProvider> wfcAuthSupplier;
    private final Supplier<OkHttpClient> httpClientSupplier;

    record Arguments(ApiArguments api, AuthArguments auth, FilesArguments files, ProcessingArguments processing) {
    }

    record Observers(ReportingArguments reporting, TestCaseListener listener, RuntimeResourcePool pool) {
    }

    RequestHeadersAssembler(Arguments arguments, Observers observers,
                            Supplier<WfcAuthProvider> wfcAuthSupplier,
                            Supplier<OkHttpClient> httpClientSupplier) {
        this.arguments = arguments;
        this.observers = observers;
        this.wfcAuthSupplier = wfcAuthSupplier;
        this.httpClientSupplier = httpClientSupplier;
    }

    List<KeyValuePair<String, Object>> buildHeaders(ServiceData data, String contentType) {
        List<KeyValuePair<String, Object>> headers = new ArrayList<>();
        String effectiveContentType = getContentType(data.getHttpMethod(), contentType);

        addMandatoryHeaders(data, effectiveContentType, headers);
        removeGeneratedContentLength(data, headers);
        addSuppliedHeaders(data, headers);
        if (!data.isFuzzedHeader(HttpHeaders.CONTENT_TYPE)) {
            replaceHeaderWithUserSuppliedHeader(headers, HttpHeaders.CONTENT_TYPE, effectiveContentType);
        }
        addWfcAuthHeaders(data, headers);
        mergeDeclaredCookies(data, headers);
        WfcAuthProvider wfcAuth = wfcAuthSupplier.get();
        if (wfcAuth != null && observers.reporting() != null) {
            observers.reporting().registerSensitiveHeaders(wfcAuth.getAuthenticationHeaderNames());
            observers.reporting().registerSensitiveQueryParams(wfcAuth.getAuthenticationQueryParamNames());
        }
        removeSkippedHeaders(data, headers);
        addBasicAuth(data, headers);

        return Collections.unmodifiableList(headers);
    }

    boolean isAcceptHeaderControlled(ServiceData data) {
        return data.isFuzzedHeader(HttpHeaders.ACCEPT)
                || isProtectedHeader(data, HttpHeaders.ACCEPT)
                || isSkippedHeader(data, HttpHeaders.ACCEPT)
                || hasExplicitAcceptHeader(data)
                || hasUserSuppliedAcceptHeader(data)
                || isAuthenticationHeader(HttpHeaders.ACCEPT);
    }

    boolean hasNonWildcardAcceptHeader(CatsRequest request) {
        if (request.getHeaders() == null) {
            return false;
        }
        List<KeyValuePair<String, Object>> acceptHeaders = request.getHeaders().stream()
                .filter(Objects::nonNull)
                .filter(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                .toList();
        return !acceptHeaders.isEmpty()
                && acceptHeaders.stream().noneMatch(header -> ContentTypeUtils.containsWildcardMediaType(String.valueOf(header.getValue())));
    }

    List<KeyValuePair<String, Object>> replaceAcceptWithWildcard(List<KeyValuePair<String, Object>> headers) {
        List<KeyValuePair<String, Object>> updated = new ArrayList<>();
        if (headers != null) {
            headers.stream()
                    .filter(Objects::nonNull)
                    .filter(header -> !HttpHeaders.ACCEPT.equalsIgnoreCase(header.getKey()))
                    .forEach(updated::add);
        }
        updated.add(new KeyValuePair<>(HttpHeaders.ACCEPT, ContentTypeUtils.WILDCARD_MEDIA_TYPE));
        return Collections.unmodifiableList(updated);
    }

    boolean isAuthenticationHeader(String header) {
        return isAuthenticationHeader(header, wfcAuthSupplier.get());
    }

    static boolean isAuthenticationHeader(String header, WfcAuthProvider wfcAuth) {
        Set<String> wfcHeaders = wfcAuth == null ? Set.of() : wfcAuth.getAuthenticationHeaderNames();
        return SensitiveDataPolicy.isSensitiveHeader(header, wfcHeaders, false);
    }

    boolean hasConfiguredAuthentication(ServiceData data) {
        WfcAuthProvider wfcAuth = wfcAuthSupplier.get();
        if ((wfcAuth != null && wfcAuth.isEnabled())
                || (arguments.auth() != null && arguments.auth().isBasicAuthSupplied())) {
            return true;
        }
        Map<String, Object> suppliedHeaders = Objects.requireNonNullElse(resolveHeadersForOperation(data), Map.of());
        return suppliedHeaders.keySet().stream().anyMatch(this::isAuthenticationHeader)
                || safeHeaders(data).stream().anyMatch(h -> isAuthenticationHeader(h.getName()));
    }

    boolean hasConfiguredCookieHeader(ServiceData data) {
        if (isSkippedHeader(data, HttpHeaders.COOKIE)) {
            return false;
        }
        WfcAuthProvider wfcAuth = wfcAuthSupplier.get();
        boolean wfcProvidesCookie = wfcAuth != null && wfcAuth.isEnabled()
                && wfcAuth.getAuthenticationHeaderNames().stream().anyMatch(HttpHeaders.COOKIE::equalsIgnoreCase);
        Map<String, Object> suppliedHeaders = Objects.requireNonNullElse(resolveHeadersForOperation(data), Map.of());
        boolean userProvidesCookie = suppliedHeaders.keySet().stream().anyMatch(HttpHeaders.COOKIE::equalsIgnoreCase);
        boolean explicitCookieHeader = safeHeaders(data).stream()
                .anyMatch(header -> HttpHeaders.COOKIE.equalsIgnoreCase(header.getName()));
        return wfcProvidesCookie || userProvidesCookie || explicitCookieHeader;
    }

    Map<String, Object> resolveHeadersForOperation(ServiceData data) {
        return FilesArguments.resolveHeaders(arguments.files(), data.getContractPath(), data.getHttpMethod());
    }

    private void addMandatoryHeaders(ServiceData data, String contentType, List<KeyValuePair<String, Object>> headers) {
        safeHeaders(data).forEach(header -> headers.add(new KeyValuePair<>(header.getName(), header.getValue())));
        String defaultAccept = resolveDefaultAcceptHeader(data);
        addIfNotPresent(HttpHeaders.ACCEPT, defaultAccept, data, headers);
        addIfNotPresent(HttpHeaders.CONTENT_TYPE, contentType, data, headers);
        addIfNotPresent(HttpHeaders.USER_AGENT, arguments.api().getUserAgent(
                observers.listener().getCurrentTestCaseNumber(), observers.listener().getCurrentFuzzer()), data, headers);
        addIfNotPresent(CATS_HEADER_UUID, observers.listener().getTestIdentifier(), data, headers);
    }

    private String resolveDefaultAcceptHeader(ServiceData data) {
        if (usesWildcardAcceptFallback(data)) {
            return ContentTypeUtils.WILDCARD_MEDIA_TYPE;
        }
        return Optional.ofNullable(data.getAcceptHeader()).orElseGet(arguments.processing()::getDefaultContentType);
    }

    private boolean usesWildcardAcceptFallback(ServiceData data) {
        return observers.pool() != null
                && observers.pool().usesWildcardAcceptFallback(currentServer(), data)
                && !isAcceptHeaderControlled(data);
    }

    private String currentServer() {
        return arguments.api() == null ? "" : Objects.requireNonNullElse(arguments.api().getServer(), "");
    }

    private String getContentType(HttpMethod method, String defaultContentType) {
        return method == HttpMethod.PATCH && arguments.processing().isRfc7396() ? JsonUtils.JSON_PATCH : defaultContentType;
    }

    private static void addIfNotPresent(String headerName, String headerValue, ServiceData data,
                                        List<KeyValuePair<String, Object>> headers) {
        boolean notExists = safeHeaders(data).stream().noneMatch(catsHeader -> catsHeader.getName().equalsIgnoreCase(headerName));
        if (notExists) {
            headers.add(new KeyValuePair<>(headerName, headerValue));
        }
    }

    private void addSuppliedHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        Map<String, Object> userSuppliedHeaders = Objects.requireNonNullElse(resolveHeadersForOperation(data), Map.of());
        logger.debug("Path {} (including ALL headers) has the following headers: {}", data.getContractPath(),
                SensitiveDataPolicy.maskHeadersForDisplay(userSuppliedHeaders, observers.reporting()));

        Map<String, String> headerParserContext = getHeaderParserContext(data);
        Map<String, String> suppliedHeaders = userSuppliedHeaders.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,
                        entry -> Objects.requireNonNullElse(
                                DynamicValueResolver.resolve(String.valueOf(entry.getValue()), headerParserContext), "")));

        for (Map.Entry<String, String> suppliedHeader : suppliedHeaders.entrySet()) {
            applySuppliedHeader(data, headers, suppliedHeader);
        }
    }

    private void applySuppliedHeader(ServiceData data, List<KeyValuePair<String, Object>> headers,
                                     Map.Entry<String, String> suppliedHeader) {
        if (isProtectedHeader(data, suppliedHeader.getKey())) {
            return;
        }
        if (data.isAddUserHeaders()) {
            replaceHeaderIfNotFuzzed(headers, data, suppliedHeader);
        } else if (isSuppliedHeaderInFuzzData(data, suppliedHeader) || isAuthenticationHeader(suppliedHeader.getKey())) {
            replaceHeaderWithUserSuppliedHeader(headers, suppliedHeader.getKey(), suppliedHeader.getValue());
        }
    }

    private void replaceHeaderIfNotFuzzed(List<KeyValuePair<String, Object>> headers, ServiceData data,
                                          Map.Entry<String, String> suppliedHeader) {
        if (!data.isFuzzedHeader(suppliedHeader.getKey())) {
            replaceHeaderWithUserSuppliedHeader(headers, suppliedHeader.getKey(), suppliedHeader.getValue());
            return;
        }
        /* There are 2 cases when we want to mix the supplied header with the fuzzed one: if the fuzzing is TRAIL or PREFIX we want to try this behavior on a valid header value */
        KeyValuePair<String, Object> existingHeader = headers.stream()
                .filter(header -> header.getKey().equalsIgnoreCase(suppliedHeader.getKey()))
                .findFirst()
                .orElse(new KeyValuePair<>("", ""));
        Object finalHeaderValue = FuzzingStrategy.mergeFuzzing(existingHeader.getValue(), suppliedHeader.getValue());
        replaceHeaderWithUserSuppliedHeader(headers, suppliedHeader.getKey(), finalHeaderValue);
        Object displayValue = observers.reporting() != null && observers.reporting().shouldMaskHeader(suppliedHeader.getKey())
                ? SensitiveDataPolicy.REDACTED : finalHeaderValue;
        logger.debug("Header's [{}] fuzzing will merge with the supplied header value from headers.yml. Final header value {}",
                suppliedHeader.getKey(), displayValue);
    }

    private void addWfcAuthHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        WfcAuthProvider wfcAuth = wfcAuthSupplier.get();
        if (wfcAuth == null) {
            return;
        }
        Map<String, String> wfcHeaders = resolveWfcHeaders(wfcAuth, data);
        wfcHeaders.entrySet().stream()
                .filter(entry -> !data.isFuzzedHeader(entry.getKey()))
                .forEach(entry -> replaceHeaderWithUserSuppliedHeader(headers, entry.getKey(), entry.getValue()));
    }

    private Map<String, String> resolveWfcHeaders(WfcAuthProvider wfcAuth, ServiceData data) {
        OkHttpClient client = httpClientSupplier.get();
        if (StringUtils.isNotBlank(data.getIdentity()) && wfcAuth.isEnabled()) {
            return wfcAuth.headersFor(data.getIdentity(), client);
        }
        String method = data.getHttpMethod() == null ? "" : data.getHttpMethod().name();
        return wfcAuth.getHeaders(client, data.getRelativePath(), method);
    }

    private void addBasicAuth(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        if (arguments.auth() != null && arguments.auth().isBasicAuthSupplied()
                && !data.isFuzzedHeader("Authorization")
                && !isSkippedHeader(data, "Authorization")) {
            headers.add(new KeyValuePair<>("Authorization", arguments.auth().getBasicAuthHeader()));
        }
    }

    /**
     * The value generated for a declared {@code Content-Length} header does not match the body, which makes servers wait for
     * missing bytes. Without it, the HTTP client sends the actual length.
     */
    private static void removeGeneratedContentLength(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        if (!data.isFuzzedHeader(HttpHeaders.CONTENT_LENGTH) && !isProtectedHeader(data, HttpHeaders.CONTENT_LENGTH)) {
            headers.removeIf(header -> HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(header.getKey()));
        }
    }

    private static void removeSkippedHeaders(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        if (data.getSkippedHeaders() == null) {
            return;
        }
        for (String skippedHeader : data.getSkippedHeaders()) {
            headers.removeIf(header -> header.getKey().equalsIgnoreCase(skippedHeader));
        }
    }

    private static Collection<CatsHeader> safeHeaders(ServiceData data) {
        if (data.getHeaders() == null) {
            return List.of();
        }
        return data.getHeaders().stream().filter(Objects::nonNull).toList();
    }

    private static Collection<CatsHeader> safeCookies(ServiceData data) {
        if (data.getCookies() == null) {
            return List.of();
        }
        return data.getCookies().stream().filter(Objects::nonNull).toList();
    }

    private static void mergeDeclaredCookies(ServiceData data, List<KeyValuePair<String, Object>> headers) {
        Collection<CatsHeader> declaredCookies = safeCookies(data);
        if (declaredCookies.isEmpty()
                || data.isFuzzedHeader(HttpHeaders.COOKIE)
                || isProtectedHeader(data, HttpHeaders.COOKIE)
                || isSkippedHeader(data, HttpHeaders.COOKIE)) {
            return;
        }
        Map<String, String> cookiePairs = parseExistingCookiePairs(headers);
        declaredCookies.stream()
                .filter(cookie -> StringUtils.isNotBlank(cookie.getName()))
                .forEach(cookie -> cookiePairs.putIfAbsent(cookie.getName().trim(), sanitizeCookieValue(cookie.getValue())));
        if (cookiePairs.isEmpty()) {
            return;
        }
        String serialized = cookiePairs.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("; "));
        headers.removeIf(header -> HttpHeaders.COOKIE.equalsIgnoreCase(header.getKey()));
        headers.add(new KeyValuePair<>(HttpHeaders.COOKIE, serialized));
    }

    private static Map<String, String> parseExistingCookiePairs(List<KeyValuePair<String, Object>> headers) {
        Map<String, String> pairs = new LinkedHashMap<>();
        headers.stream()
                .filter(header -> HttpHeaders.COOKIE.equalsIgnoreCase(header.getKey()) && header.getValue() != null)
                .map(header -> String.valueOf(header.getValue()))
                .forEach(raw -> addCookieHeaderPairs(raw, pairs));
        return pairs;
    }

    private static void addCookieHeaderPairs(String rawHeader, Map<String, String> pairs) {
        for (String segment : rawHeader.split(";", -1)) {
            int separator = segment.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String name = segment.substring(0, separator).trim();
            if (!name.isEmpty()) {
                pairs.put(name, segment.substring(separator + 1).trim());
            }
        }
    }

    private static String sanitizeCookieValue(String rawValue) {
        if (rawValue == null) {
            return "";
        }
        return rawValue.replace("\r", "").replace("\n", "").replace("\0", "").replace(";", "").trim();
    }

    private static boolean isProtectedHeader(ServiceData data, String headerName) {
        return data.getProtectedHeaders() != null
                && data.getProtectedHeaders().stream().anyMatch(h -> h.equalsIgnoreCase(headerName));
    }

    private static boolean isSkippedHeader(ServiceData data, String headerName) {
        return data.getSkippedHeaders() != null
                && data.getSkippedHeaders().stream().anyMatch(headerName::equalsIgnoreCase);
    }

    private static boolean hasExplicitAcceptHeader(ServiceData data) {
        return safeHeaders(data).stream()
                .anyMatch(header -> HttpHeaders.ACCEPT.equalsIgnoreCase(header.getName()));
    }

    private boolean hasUserSuppliedAcceptHeader(ServiceData data) {
        if (!data.isAddUserHeaders()) {
            return false;
        }
        Map<String, Object> suppliedHeaders = Objects.requireNonNullElse(resolveHeadersForOperation(data), Map.of());
        return suppliedHeaders.keySet().stream().anyMatch(HttpHeaders.ACCEPT::equalsIgnoreCase);
    }

    private Map<String, String> getHeaderParserContext(ServiceData data) {
        Map<String, String> context = arguments.auth() == null
                ? new HashMap<>()
                : new HashMap<>(arguments.auth().getDynamicVariablesContext());
        if (data.getDynamicVariables() != null) {
            context.putAll(data.getDynamicVariables());
        }
        return context;
    }

    private static void replaceHeaderWithUserSuppliedHeader(List<KeyValuePair<String, Object>> headers,
                                                            String headerName, Object headerValue) {
        /* We need to make sure we add the same number of headers back as this is important for some Fuzzers*/
        Predicate<KeyValuePair<String, Object>> headersToFilter = header -> header.getKey().equalsIgnoreCase(headerName);
        long howManyHeadersToRemove = Math.max(headers.stream().filter(headersToFilter).count(), 1);
        headers.removeIf(headersToFilter);

        LongStream.range(0, howManyHeadersToRemove)
                .forEach(_ -> headers.add(new KeyValuePair<>(headerName, headerValue)));
    }

    private static boolean isSuppliedHeaderInFuzzData(ServiceData data, Map.Entry<String, String> suppliedHeader) {
        return safeHeaders(data).stream().anyMatch(catsHeader -> catsHeader.getName().equalsIgnoreCase(suppliedHeader.getKey()));
    }
}
