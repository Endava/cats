package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.error.extract.EmptyBody;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.ContentTypeUtils;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Probes documented {@code GET} endpoints with {@code HEAD} (which {@link HttpMethodsFuzzer} skips) to detect
 * verb-based authentication bypasses ({@code GET} 401/403 vs. unauthenticated {@code HEAD} 2xx), non-empty
 * {@code HEAD} response bodies (RFC 9110 section 9.3.2), {@code HEAD} crashes, and media-type divergence.
 */
@Singleton
@HttpFuzzer
public class HeadGetParityAndAuthBypassFuzzer implements Fuzzer {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final Set<String> fuzzedPaths = new HashSet<>();
    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final FilesArguments filesArguments;
    private final ServiceCaller serviceCaller;

    public HeadGetParityAndAuthBypassFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                                            FilesArguments filesArguments, ServiceCaller serviceCaller) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.filesArguments = filesArguments;
        this.serviceCaller = serviceCaller;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (data.getMethod() != HttpMethod.GET) {
            return;
        }
        if (!fuzzedPaths.add(data.getPath())) {
            logger.skip("Skip path {} as HEAD/GET parity and auth bypass was already tested", data.getPath());
            return;
        }
        sendAuthenticatedHeadProbe(data);
        AuthenticationTargets auth = AuthenticationTargets.resolve(data, filesArguments, serviceCaller, HttpMethod.HEAD);
        if (!auth.isEmpty()) {
            sendUnauthenticatedHeadProbe(data, auth);
        }
    }

    private void sendAuthenticatedHeadProbe(FuzzingData data) {
        simpleExecutor.execute(SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(data)
                .logger(logger)
                .httpMethod(HttpMethod.HEAD)
                .mutationTarget(RequestTarget.httpMethod())
                .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_TWOXX)
                .scenario("Send authenticated HEAD on documented GET endpoint to verify RFC 9110 section 9.3.2 parity")
                .responseProcessor(this::judgeAuthenticatedHead)
                .build());
    }

    private void judgeAuthenticatedHead(CatsResponse headResponse, FuzzingData data) {
        int code = headResponse.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "HEAD on documented GET endpoint returned server error {}", code);
            return;
        }
        if (hasUnexpectedHeadBody(headResponse)) {
            testCaseListener.reportResultError(logger, data, Reason.HEAD_RESPONSE_WITH_BODY.value(),
                    "HEAD response returned a non-empty body (%d bytes), violating RFC 9110 section 9.3.2"
                            .formatted(effectiveBodyLength(headResponse)));
            return;
        }
        if (ResponseCodeFamily.is2xxCode(code)) {
            compareHeadWithGetBaseline(headResponse, data);
            return;
        }
        testCaseListener.reportResultInfo(logger, data, "HEAD on documented GET returned {}; no RFC 9110 parity violation", code);
    }

    private void compareHeadWithGetBaseline(CatsResponse headResponse, FuzzingData data) {
        CatsResponse getBaseline = simpleExecutor.replayOriginal(data);
        if (getBaseline == null || !ResponseCodeFamily.is2xxCode(getBaseline.getResponseCode())) {
            testCaseListener.reportResultInfo(logger, data, "HEAD returned {} with empty body", headResponse.getResponseCode());
            return;
        }
        String headType = headResponse.getResponseContentType();
        String getType = getBaseline.getResponseContentType();
        if (isComparableMediaType(headType) && isComparableMediaType(getType)
                && !ContentTypeUtils.areContentTypesEquivalent(headType, getType)) {
            testCaseListener.reportResultWarn(logger, data, Reason.HEAD_GET_CONTENT_TYPE_MISMATCH.value(),
                    "HEAD returned Content-Type [{}] while GET returned [{}] on the same endpoint", headType, getType);
            return;
        }
        testCaseListener.reportResultInfo(logger, data, "HEAD returned {} consistently with GET", headResponse.getResponseCode());
    }

    private void sendUnauthenticatedHeadProbe(FuzzingData data, AuthenticationTargets auth) {
        simpleExecutor.execute(SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(data)
                .logger(logger)
                .httpMethod(HttpMethod.HEAD)
                .skippedHeaders(auth.headers())
                .mutationTargets(auth.toMutationTargetsWith(RequestTarget.httpMethod()))
                .expectedResponseCode(ResponseCodeFamilyPredefined.FOURXX_AA)
                .scenario("Send unauthenticated HEAD on documented GET endpoint to check for verb-based auth bypass")
                .responseProcessor((response, fuzzData) -> judgeUnauthenticatedHead(response, fuzzData, auth))
                .build());
    }

    private void judgeUnauthenticatedHead(CatsResponse headResponse, FuzzingData data, AuthenticationTargets auth) {
        int code = headResponse.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Unauthenticated HEAD returned server error {}", code);
            return;
        }
        if (!ResponseCodeFamily.is2xxCode(code)) {
            testCaseListener.reportResultInfo(logger, data, "Unauthenticated HEAD properly rejected with status {}", code);
            return;
        }
        CatsResponse unauthGet = simpleExecutor.replay(unauthenticatedGetContext(data, auth));
        if (unauthGet != null && isAuthRejected(unauthGet.getResponseCode()) && !isAuthRejected(CatsResponse.wireCode(unauthGet))) {
            testCaseListener.reportResultInfo(logger, data, CatsResultFactory.UNKNOWN_EFFECTIVE_STATUS, code);
            return;
        }
        if (unauthGet != null && isAuthRejected(unauthGet.getResponseCode())) {
            String message = "Unauthenticated HEAD returned %d while unauthenticated GET returned %d on %s"
                    .formatted(code, unauthGet.getResponseCode(), data.getPath());
            testCaseListener.reportSecurityFinding(logger, data, headResponse,
                    new SecurityFinding(Reason.HEAD_AUTH_BYPASS.value(), message, FindingConfidence.CONFIRMED));
            return;
        }
        testCaseListener.reportResultInfo(logger, data,
                "Unauthenticated GET returned {}; endpoint is not auth-protected, no HEAD auth bypass",
                unauthGet == null ? "unknown" : unauthGet.responseCodeAsString());
    }

    private SimpleExecutorContext unauthenticatedGetContext(FuzzingData data, AuthenticationTargets auth) {
        return SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(data)
                .logger(logger)
                .httpMethod(HttpMethod.GET)
                .skippedHeaders(auth.headers())
                .mutationTargets(auth.toMutationTargets())
                .build();
    }

    private static boolean hasUnexpectedHeadBody(CatsResponse response) {
        return response.getCapturedBodyBytes() > 0 || !EmptyBody.isEmpty(response.getBody());
    }

    private static long effectiveBodyLength(CatsResponse response) {
        if (response.getCapturedBodyBytes() > 0) {
            return response.getCapturedBodyBytes();
        }
        return response.getBody() == null ? 0 : response.getBody().length();
    }

    private static boolean isComparableMediaType(String mediaType) {
        return StringUtils.isNotBlank(mediaType) && !CatsResponse.unknownContentType().equalsIgnoreCase(mediaType.trim());
    }

    private static boolean isAuthRejected(int code) {
        return code == ResponseCodeFamily.STATUS_UNAUTHORIZED || code == ResponseCodeFamily.STATUS_FORBIDDEN;
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Override
    public String description() {
        return "probes documented GET endpoints with HEAD to detect verb-based auth bypasses, non-empty HEAD bodies, and GET/HEAD parity bugs";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }
}
