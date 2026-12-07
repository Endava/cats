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
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleUtils;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Probes protected endpoints (verified to return {@code 401}/{@code 403} on the canonical path without credentials)
 * using raw non-normalized request targets ({@code /../}, {@code /%2e%2e/}, {@code /..;/}, {@code //}, trailing slash,
 * and encoded slash) to detect gateway/proxy/router path-normalization ACL bypasses.
 */
@Singleton
@HttpFuzzer
public class PathNormalizationAclBypassFuzzer implements Fuzzer {
    private static final String DECOY_SEGMENT = "cats-pub";
    private static final String NON_EXISTENT_SIBLING = "cats-nonexistent-acl-probe-9f3a";

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(getClass());
    private final Set<String> fuzzedOperations = new HashSet<>();
    private final SimpleExecutor simpleExecutor;
    private final TestCaseListener testCaseListener;
    private final FilesArguments filesArguments;
    private final ServiceCaller serviceCaller;

    public PathNormalizationAclBypassFuzzer(SimpleExecutor simpleExecutor, TestCaseListener testCaseListener,
                                            FilesArguments filesArguments, ServiceCaller serviceCaller) {
        this.simpleExecutor = simpleExecutor;
        this.testCaseListener = testCaseListener;
        this.filesArguments = filesArguments;
        this.serviceCaller = serviceCaller;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (StringUtils.isBlank(data.getPath()) || "/".equals(data.getPath().trim())) {
            logger.skip("Skip path {} as root/blank paths have no segments to normalize", data.getPath());
            return;
        }
        String operationKey = data.getMethod() + " " + data.getPath();
        if (!fuzzedOperations.add(operationKey)) {
            logger.skip("Skip {} as path-normalization ACL bypass was already tested", operationKey);
            return;
        }
        AuthenticationTargets auth = AuthenticationTargets.resolve(data, filesArguments, serviceCaller);
        CatsResponse canonicalBaseline = probeCanonicalUnauthenticatedBaseline(data, auth);
        if (canonicalBaseline == null || !isAuthRejected(canonicalBaseline.getResponseCode())) {
            return;
        }
        buildNormalizationVariants(data.getPath())
                .forEach(variant -> sendNormalizationProbe(data, auth, variant, canonicalBaseline));
    }

    private CatsResponse probeCanonicalUnauthenticatedBaseline(FuzzingData data, AuthenticationTargets auth) {
        AtomicReference<CatsResponse> baseline = new AtomicReference<>();
        simpleExecutor.execute(buildUnauthenticatedContext(
                data, auth, null, null, ResponseCodeFamilyPredefined.FOURXX_TWOXX,
                "Check canonical unauthenticated baseline status before path-normalization ACL probes",
                (response, fuzzData) -> {
                    baseline.set(response);
                    reportBaselineOutcome(response, fuzzData);
                }));
        return baseline.get();
    }

    private void reportBaselineOutcome(CatsResponse response, FuzzingData data) {
        int code = response.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Canonical unauthenticated baseline request returned server error {}", code);
            return;
        }
        if (isAuthRejected(code)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Canonical unauthenticated request returned {}; probing non-normalized path variants", code);
            return;
        }
        testCaseListener.reportResultInfo(logger, data,
                "Canonical unauthenticated request returned {}; endpoint is not ACL-protected, skipping normalization probes", code);
    }

    private void sendNormalizationProbe(FuzzingData data, AuthenticationTargets auth,
                                        PathVariant variant, CatsResponse canonicalBaseline) {
        simpleExecutor.execute(buildUnauthenticatedContext(
                data, auth, variant.rawTarget(), RequestTarget.path(variant.label()),
                ResponseCodeFamilyPredefined.FOURXX,
                "Send %s unauthenticated request with %s raw target [%s] to test path-normalization ACL bypass"
                        .formatted(data.getMethod(), variant.label(), variant.rawTarget()),
                (response, fuzzData) -> judgeVariantResponse(response, fuzzData, auth, variant, canonicalBaseline)));
    }

    private void judgeVariantResponse(CatsResponse response, FuzzingData data, AuthenticationTargets auth,
                                      PathVariant variant, CatsResponse canonicalBaseline) {
        int code = response.getResponseCode();
        if (ResponseCodeFamily.is5xxCode(code)) {
            testCaseListener.reportResultError(logger, data, Reason.SERVER_ERROR.value(),
                    "Raw path variant [{}] caused server error {}", variant.rawTarget(), code);
            return;
        }
        if (!ResponseCodeFamily.is2xxCode(code)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Path variant [{}] properly rejected with status {}", variant.rawTarget(), code);
            return;
        }
        if (isCatchAllFallback(response, data, auth, canonicalBaseline)) {
            testCaseListener.reportResultInfo(logger, data,
                    "Path variant [{}] returned {} matching catch-all/HTML fallback behavior; not an ACL bypass",
                    variant.rawTarget(), code);
            return;
        }
        String message = "Unauthenticated %s with %s raw target [%s] returned %d while canonical path [%s] returned %d"
                .formatted(data.getMethod(), variant.label(), variant.rawTarget(), code, data.getPath(),
                        canonicalBaseline.getResponseCode());
        testCaseListener.reportSecurityFinding(logger, data, response,
                new SecurityFinding(Reason.PATH_NORMALIZATION_ACL_BYPASS.value(), message, FindingConfidence.CONFIRMED));
    }

    private boolean isCatchAllFallback(CatsResponse variantResponse, FuzzingData data,
                                       AuthenticationTargets auth, CatsResponse canonicalBaseline) {
        CatsResponse siblingResponse = simpleExecutor.replay(nonExistentSiblingContext(data, auth));
        if (siblingResponse != null && ResponseCodeFamily.is2xxCode(siblingResponse.getResponseCode())) {
            return true;
        }
        if (!isHtmlMediaType(variantResponse.getResponseContentType())) {
            return false;
        }
        if (!auth.isEmpty()) {
            CatsResponse authenticatedBaseline = simpleExecutor.replayOriginal(data);
            return authenticatedBaseline != null
                    && ResponseCodeFamily.is2xxCode(authenticatedBaseline.getResponseCode())
                    && !isHtmlMediaType(authenticatedBaseline.getResponseContentType());
        }
        return isJsonMediaType(canonicalBaseline.getResponseContentType());
    }

    private SimpleExecutorContext nonExistentSiblingContext(FuzzingData data, AuthenticationTargets auth) {
        return buildUnauthenticatedContext(
                data, auth, buildNonExistentSiblingPath(data.getPath()),
                RequestTarget.path("nonexistent-sibling"), null, null, null);
    }

    private SimpleExecutorContext buildUnauthenticatedContext(FuzzingData data, AuthenticationTargets auth,
                                                              String rawRequestTarget, RequestTarget extraTarget,
                                                              ResponseCodeFamily expectedCode, String scenario,
                                                              java.util.function.BiConsumer<CatsResponse, FuzzingData> processor) {
        List<RequestTarget> targets = auth.isEmpty()
                ? (extraTarget == null ? List.of() : List.of(extraTarget))
                : (extraTarget == null ? auth.toMutationTargets() : auth.toMutationTargetsWith(extraTarget));
        return SimpleExecutorContext.builder()
                .fuzzer(this)
                .fuzzingData(data)
                .logger(logger)
                .rawRequestTarget(rawRequestTarget)
                .expectedResponseCode(expectedCode)
                .scenario(scenario)
                .responseProcessor(processor)
                .skippedHeaders(auth.headers())
                .mutationTargets(targets)
                .build();
    }

    static List<PathVariant> buildNormalizationVariants(String canonicalPath) {
        String normalized = canonicalPath.startsWith("/") ? canonicalPath : "/" + canonicalPath;
        int splitIndex = findPivotSlash(normalized);
        String prefix = normalized.substring(0, splitIndex);
        String tail = normalized.substring(splitIndex + 1);

        Map<String, PathVariant> unique = new LinkedHashMap<>();
        addVariant(unique, normalized, "dot-segment", prefix + "/" + DECOY_SEGMENT + "/../" + tail);
        addVariant(unique, normalized, "encoded-dot-segment", prefix + "/" + DECOY_SEGMENT + "/%2e%2e/" + tail);
        addVariant(unique, normalized, "semicolon-matrix", prefix + "/" + DECOY_SEGMENT + "/..;/" + tail);
        addVariant(unique, normalized, "double-slash", "//" + normalized.substring(1));
        String toggledTrailing = normalized.endsWith("/")
                ? normalized.substring(0, normalized.length() - 1)
                : normalized + "/";
        addVariant(unique, normalized, "trailing-slash", toggledTrailing);
        int lastSlash = normalized.lastIndexOf('/');
        if (lastSlash > 0 && lastSlash < normalized.length() - 1) {
            addVariant(unique, normalized, "encoded-slash",
                    normalized.substring(0, lastSlash) + "%2f" + normalized.substring(lastSlash + 1));
        }
        return List.copyOf(unique.values());
    }

    static String buildNonExistentSiblingPath(String canonicalPath) {
        String normalized = canonicalPath.startsWith("/") ? canonicalPath : "/" + canonicalPath;
        int splitIndex = findPivotSlash(normalized);
        String prefix = normalized.substring(0, splitIndex);
        return prefix + "/" + NON_EXISTENT_SIBLING;
    }

    private static int findPivotSlash(String normalized) {
        int secondSlash = normalized.indexOf('/', 1);
        return secondSlash > 0 && secondSlash < normalized.length() - 1 ? secondSlash : 0;
    }

    private static void addVariant(Map<String, PathVariant> unique, String canonical, String label, String rawTarget) {
        if (!canonical.equals(rawTarget)) {
            unique.putIfAbsent(rawTarget, new PathVariant(label, rawTarget));
        }
    }

    private static boolean isAuthRejected(int code) {
        return code == ResponseCodeFamily.STATUS_UNAUTHORIZED || code == ResponseCodeFamily.STATUS_FORBIDDEN;
    }

    private static boolean isHtmlMediaType(String contentType) {
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/html");
    }

    private static boolean isJsonMediaType(String contentType) {
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json");
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.TRACE);
    }

    @Override
    public String description() {
        return "sends non-normalized raw request targets to protected endpoints to detect path-normalization ACL bypasses";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(this.getClass().getSimpleName());
    }

    record PathVariant(String label, String rawTarget) {
    }
}
