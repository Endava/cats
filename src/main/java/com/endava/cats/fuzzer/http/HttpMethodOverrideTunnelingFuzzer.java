package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.PathItem;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Sends documented {@code POST} requests carrying HTTP method-override headers
 * ({@code X-HTTP-Method-Override}, {@code X-Method-Override}, {@code X-HTTP-Method})
 * set to an undocumented verb (e.g. {@code DELETE}, {@code PUT}) or invalid verb,
 * and documented {@code GET}/{@code HEAD} requests overriding to a documented mutating verb
 * on the same path, to detect OWASP API5:2023 HTTP verb tunneling and filter crashes.
 */
@Singleton
@HttpFuzzer
public class HttpMethodOverrideTunnelingFuzzer implements Fuzzer {
    static final List<String> OVERRIDE_HEADERS = List.of(
            "X-HTTP-Method-Override", "X-Method-Override", "X-HTTP-Method");
    static final String SAFE_METHOD_OVERRIDE_BODY = "{\"cats\":\"method_override_probe\"}";
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final Set<String> fuzzedOperations = new HashSet<>();
    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;

    public HttpMethodOverrideTunnelingFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!isSupportedMethod(data.getMethod())) {
            return;
        }
        String operationKey = data.getMethod() + " " + data.getPath();
        if (!fuzzedOperations.add(operationKey)) {
            logger.skip("Skip {} as method-override tunneling was already tested", operationKey);
            return;
        }
        if (data.getMethod() == HttpMethod.POST) {
            String targetVerb = selectUndocumentedVerb(data.getPathItem()).orElse("CATS_OVERRIDE");
            OVERRIDE_HEADERS.forEach(headerName -> sendPostOverrideProbe(data, headerName, targetVerb));
            return;
        }
        selectDocumentedMutatingVerb(data.getPathItem()).ifPresentOrElse(
                targetVerb -> OVERRIDE_HEADERS.forEach(headerName -> sendSafeMethodOverrideProbe(data, headerName, targetVerb)),
                () -> logger.skip("Skip {} {} as path has no documented mutating verb to tunnel", data.getMethod(), data.getPath()));
    }

    private static boolean isSupportedMethod(HttpMethod method) {
        return method == HttpMethod.POST || method == HttpMethod.GET || method == HttpMethod.HEAD;
    }

    private void sendPostOverrideProbe(FuzzingData data, String headerName, String targetVerb) {
        List<CatsHeader> headers = buildHeadersWithOverride(data.getHeaders(), headerName, targetVerb, false);
        simpleExecutor.execute(
                SimpleExecutorContext.builder()
                        .fuzzer(this)
                        .fuzzingData(data)
                        .logger(logger)
                        .headers(headers)
                        .payload(data.getPayload())
                        .mutationTarget(RequestTarget.header(headerName))
                        .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_TWOXX)
                        .scenario("Send POST with %s: %s to test HTTP verb tunneling to undocumented method"
                                .formatted(headerName, targetVerb))
                        .responseProcessor((response, fuzzData) -> processResponse(response, fuzzData, headerName, targetVerb, false))
                        .build());
    }

    private void sendSafeMethodOverrideProbe(FuzzingData data, String headerName, String targetVerb) {
        boolean attachBody = !"DELETE".equals(targetVerb);
        List<CatsHeader> headers = buildHeadersWithOverride(data.getHeaders(), headerName, targetVerb, attachBody);
        SimpleExecutorContext.SimpleExecutorContextBuilder context = SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(data)
                .logger(logger)
                .headers(headers)
                .mutationTarget(RequestTarget.header(headerName))
                .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_TWOXX)
                .scenario("Send %s with %s: %s to test write-verb tunneling through a safe method"
                        .formatted(data.getMethod(), headerName, targetVerb))
                .responseProcessor((response, fuzzData) -> processResponse(response, fuzzData, headerName, targetVerb, true));
        if (attachBody) {
            String pathParams = StringUtils.isNotBlank(data.getPathParamsPayload())
                    ? data.getPathParamsPayload() : data.getPayload();
            context.payload(SAFE_METHOD_OVERRIDE_BODY)
                    .pathParamsPayload(pathParams)
                    .mutationTarget(RequestTarget.requestBody());
        } else {
            context.payload(data.getPayload());
        }
        simpleExecutor.execute(context.build());
    }

    static Optional<String> selectUndocumentedVerb(PathItem pathItem) {
        if (pathItem == null || pathItem.getDelete() == null) {
            return Optional.of("DELETE");
        }
        if (pathItem.getPut() == null) {
            return Optional.of("PUT");
        }
        if (pathItem.getPatch() == null) {
            return Optional.of("PATCH");
        }
        return Optional.empty();
    }

    static Optional<String> selectDocumentedMutatingVerb(PathItem pathItem) {
        if (pathItem == null) {
            return Optional.empty();
        }
        if (pathItem.getDelete() != null) {
            return Optional.of("DELETE");
        }
        if (pathItem.getPost() != null) {
            return Optional.of("POST");
        }
        if (pathItem.getPut() != null) {
            return Optional.of("PUT");
        }
        if (pathItem.getPatch() != null) {
            return Optional.of("PATCH");
        }
        return Optional.empty();
    }

    private static List<CatsHeader> buildHeadersWithOverride(Set<CatsHeader> baseHeaders, String headerName,
                                                             String verb, boolean ensureJsonContentType) {
        List<CatsHeader> headers = baseHeaders == null ? new ArrayList<>() : new ArrayList<>(baseHeaders);
        headers.removeIf(h -> h.getName().equalsIgnoreCase(headerName));
        headers.add(CatsHeader.from(headerName, verb, false, null));
        if (ensureJsonContentType && headers.stream().noneMatch(h -> "Content-Type".equalsIgnoreCase(h.getName()))) {
            headers.add(CatsHeader.from("Content-Type", "application/json", false, null));
        }
        return headers;
    }

    private void processResponse(CatsResponse response, FuzzingData data, String headerName,
                                 String targetVerb, boolean tunneledFromSafeMethod) {
        int code = response.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, CatsResultFactory.Reason.SERVER_ERROR.value(),
                    "Server returned %d error when processing %s: %s".formatted(code, headerName, targetVerb));
            return;
        }
        if (isConfirmedMethodOverrideExecution(code, targetVerb, tunneledFromSafeMethod, data)) {
            testCaseListener.reportResultError(logger, data, CatsResultFactory.Reason.HTTP_METHOD_OVERRIDE_ACCEPTED.value(),
                    "%s request with %s: %s returned %d, indicating verb tunneling executed %s"
                            .formatted(data.getMethod(), headerName, targetVerb, code, targetVerb));
            return;
        }
        testCaseListener.reportResult(logger, data, response, ResponseCodeFamilyPredefined.FOURXX_TWOXX);
    }

    private boolean isConfirmedMethodOverrideExecution(int code, String targetVerb,
                                                       boolean tunneledFromSafeMethod, FuzzingData data) {
        if (!tunneledFromSafeMethod) {
            return code == 204 && "DELETE".equals(targetVerb);
        }
        if (code != 201 && code != 204) {
            return false;
        }
        CatsResponse baseline = simpleExecutor.replayOriginal(data);
        return baseline == null || baseline.getResponseCode() != code;
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.TRACE);
    }

    @Override
    public String description() {
        return "sends POST, GET, and HEAD requests with HTTP method-override headers to detect verb tunneling";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
