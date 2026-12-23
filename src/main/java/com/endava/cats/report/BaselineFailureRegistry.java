package com.endava.cats.report;

import com.endava.cats.http.RedirectLocationClassifier;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.report.error.contract.ErrorResponseContract;
import com.endava.cats.report.error.contract.ErrorResponseContracts;
import com.endava.cats.report.error.extract.EmptyBody;
import com.endava.cats.report.error.mask.ErrorSignatureMasker;
import com.endava.cats.report.problem.OccurrenceKey;
import com.endava.cats.report.problem.ProblemKey;
import com.endava.cats.util.ConsoleUtils;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Tracks baseline seed-wave failures ({@code HappyPath}, {@code OnlyRequiredFields}) per operation during a run
 * and annotates subsequent fuzzed tests that fail on the same operation with the same HTTP status, verdict and online
 * error signature key. The verdict ({@link ProblemKey#verdict}) is part of the key because successful responses that
 * echo the created resource have near-identical signatures whatever the finding is; its wording is not, so a seed 500
 * and a fuzzer 500 with the same body correlate.
 */
@Singleton
public class BaselineFailureRegistry {
    private static final Set<String> SEED_FUZZERS = Set.of("HappyPath", "OnlyRequiredFields");

    private final Map<BaselineKey, BaselineOrigin> failures = new LinkedHashMap<>();

    /**
     * Clears all recorded baseline failures at the start of a new session.
     */
    public void clear() {
        failures.clear();
    }

    /**
     * Records a seed-fuzzer failure or annotates a non-seed error/warning test case when its online signature
     * and HTTP status match a recorded baseline failure for the same operation.
     *
     * @param testCase the completed test case
     */
    public void recordOrAnnotate(CatsTestCase testCase) {
        recordOrAnnotate(testCase, null);
    }

    /**
     * Records a seed-fuzzer failure or annotates a non-seed error/warning test case using the OpenAPI contract's
     * declared error response schema (when available) and the same error discriminator precedence as {@link OccurrenceKey}.
     *
     * @param testCase the completed test case
     * @param openAPI  the OpenAPI specification, or {@code null} when unavailable
     */
    public void recordOrAnnotate(CatsTestCase testCase, OpenAPI openAPI) {
        if (testCase == null || !isErrorOrWarning(testCase.getResult())) {
            return;
        }
        String fuzzer = normalizeFuzzer(testCase.getFuzzer());
        if (fuzzer.isEmpty()) {
            return;
        }
        computeKey(testCase, openAPI).ifPresent(key -> applyKey(testCase, fuzzer, key));
    }

    private void applyKey(CatsTestCase testCase, String fuzzer, BaselineKey key) {
        if (isSeedFuzzer(fuzzer)) {
            if (StringUtils.isNotBlank(testCase.getTestId())
                    && failures.putIfAbsent(key, new BaselineOrigin(testCase.getTestId(), fuzzer)) == null) {
                testCase.setBaselineFailure(true);
            }
            return;
        }
        Optional.ofNullable(failures.get(key)).ifPresent(origin -> {
            testCase.setSameErrorAsBaselineTest(origin.testId());
            testCase.setSameErrorAsBaselineFuzzer(origin.fuzzer());
        });
    }

    private static Optional<BaselineKey> computeKey(CatsTestCase testCase, OpenAPI openAPI) {
        String operation = resolveOperation(testCase);
        if (operation.isEmpty() || testCase.getResponse() == null) {
            return Optional.empty();
        }
        int statusCode = testCase.getResponse().getResponseCode();
        if (ResponseCodeFamily.is3xxCode(statusCode)) {
            return computeRedirectBaselineKey(operation, testCase);
        }
        String body = extractResponseBody(testCase.getResponse());
        if (EmptyBody.isEmpty(body)) {
            return Optional.empty();
        }
        CatsRequest request = Optional.ofNullable(testCase.getRequest()).orElse(CatsRequest.empty());
        String contractPath = StringUtils.defaultIfBlank(testCase.getContractPath(), testCase.getPath());
        String url = StringUtils.defaultIfBlank(request.getUrl(), testCase.getFullRequestPath());
        ErrorResponseContract declaredBody = ErrorResponseContracts.lookup(openAPI, request.getHttpMethod(), contractPath, statusCode);
        ErrorSignature signature = ErrorSignatureMasker.signatureOf(body, null,
                RequestVocabulary.fromRequest(request.toBuilder().url(url).build(), contractPath, testCase.mutationTargetLabels()), declaredBody);
        if (isEmptySignature(signature)) {
            return Optional.empty();
        }
        return Optional.of(new BaselineKey(operation, statusCode, verdict(testCase), signatureHash(signature, statusCode)));
    }

    private static Optional<BaselineKey> computeRedirectBaselineKey(String operation, CatsTestCase testCase) {
        CatsResponse response = testCase.getResponse();
        if (!ResponseCodeFamily.is3xxCode(response.getResponseCode())) {
            return Optional.empty();
        }
        String locationKey = response.getLocationHeader()
                .map(RedirectLocationClassifier::normalizeSignatureKey)
                .filter(StringUtils::isNotBlank)
                .orElse("redirect:none");
        return Optional.of(new BaselineKey(operation, response.getResponseCode(), verdict(testCase), locationKey));
    }

    private static String verdict(CatsTestCase testCase) {
        return ProblemKey.verdict(testCase.getResponse().getResponseCode(), testCase.getResultReason());
    }

    private static boolean isEmptySignature(ErrorSignature signature) {
        return ErrorSignatureMasker.EMPTY_TYPE.equals(signature.errorType())
                || (signature.errorType().isEmpty() && signature.tokens().isEmpty() && signature.stackFrame().isEmpty());
    }

    static String signatureHash(ErrorSignature signature, int statusCode) {
        String raw = OccurrenceKey.discriminator(signature, statusCode);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String resolveOperation(CatsTestCase testCase) {
        String method = Optional.ofNullable(testCase.getRequest())
                .map(CatsRequest::getHttpMethod)
                .orElse("")
                .trim()
                .toUpperCase(Locale.ROOT);
        String path = StringUtils.defaultIfBlank(testCase.getContractPath(), testCase.getPath());
        if (method.isEmpty() || "####".equals(method) || StringUtils.isBlank(path) || "####".equals(path)) {
            return "";
        }
        return method + " " + path.trim();
    }

    private static String extractResponseBody(CatsResponse response) {
        return response == null ? "" : response.rawBody();
    }

    private static boolean isErrorOrWarning(String result) {
        return "error".equalsIgnoreCase(result)
                || CatsResultFactory.WARN.equalsIgnoreCase(result)
                || "warning".equalsIgnoreCase(result);
    }

    private static String normalizeFuzzer(String fuzzer) {
        if (StringUtils.isBlank(fuzzer)) {
            return "";
        }
        return ConsoleUtils.removeFuzzerSuffix(ConsoleUtils.sanitizeFuzzerName(fuzzer.trim()));
    }

    public static boolean isSeedFuzzer(String fuzzer) {
        String normalized = normalizeFuzzer(fuzzer);
        return SEED_FUZZERS.stream().anyMatch(seed -> seed.equalsIgnoreCase(normalized));
    }

    /**
     * Checks whether the given test case was produced by a seed-wave fuzzer ({@code HappyPath} or {@code OnlyRequiredFields}).
     *
     * @param testCase the test case to inspect
     * @return {@code true} if the test case is a seed test
     */
    public static boolean isSeedTestCase(CatsTestCase testCase) {
        return testCase != null && isSeedFuzzer(normalizeFuzzer(testCase.getFuzzer()));
    }

    record BaselineKey(String operation, int statusCode, String verdict, String signatureKey) {
    }

    record BaselineOrigin(String testId, String fuzzer) {
    }
}
