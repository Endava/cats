package com.endava.cats.report;

import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.report.error.mask.GenericMasks;
import com.endava.cats.report.problem.OccurrenceDelta.NotComparableReason;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Which tests a run saved, so a difference counts only when the other run exercised an equivalent test: the same
 * operation, fuzzer and masked scenario. Unseeded runs send different requests for the same scenario, so the request
 * itself ({@link RequestFingerprint}) is only required to confirm a fix, or when the scenario got different statuses
 * within either run, which shows that its outcome depends on the request. An equivalent test that was blocked before
 * reaching the endpoint logic is no evidence, see {@link #blockedBeforeLogic}. Tests whose summary is not saved fall back to the operation and fuzzer.
 */
final class ComparisonEvidence {
    private static final String SEED_ONLY_DIAGNOSTIC_PREFIX = "[SEED_ONLY producer diagnostic]";
    private static final int NOT_FOUND = 404;
    private static final int UNAUTHORIZED = 401;
    private static final Set<Integer> AUTH_CODES = Set.of(401, 403);
    private static final Set<Integer> TRANSIENT_CODES = Set.of(429, 503);
    private static final int TRANSPORT_CODE_FLOOR = 900;
    private static final Set<String> ABSENCE_CODES = Set.of("404", "405", "410");
    private static final Pattern TRAILING_NUMBER = Pattern.compile("(\\d+)$");
    private static final String SEPARATOR = "\0";
    private final Map<String, CatsTestCaseSummary> testsById;
    private final Map<String, List<CatsTestCaseSummary>> testsByScenario;
    private final Set<String> operations;
    private final Set<String> operationFuzzers;
    private final Set<String> unscopedFuzzers;
    private final Set<String> authBlockedOperations;
    private final IdentityHashMap<CatsTestCaseSummary, Integer> testOrder;
    private final Map<String, Integer> lastNonAuthOrderByOperation;

    /** What the other run must show for a difference to count. */
    enum Proof {
        /** An equivalent test: enough for a new occurrence, which the other run's test did not show. */
        EQUIVALENT_TEST,
        /**
         * The same request when both runs recorded it: a fix is only claimed after resending the failing input, and a
         * transport failure, which is not a deterministic response, only counts as new for the same input.
         */
        SAME_REQUEST
    }

    /**
     * An observation in the other run.
     *
     * @param testIds   the tests behind it
     * @param fuzzers   the fuzzers behind it
     * @param operation the HTTP method and contract path
     */
    record Observation(List<String> testIds, List<String> fuzzers, String operation) {
    }

    private ComparisonEvidence(List<CatsTestCaseSummary> tests) {
        this.testsById = tests.stream().filter(test -> test.getId() != null)
                .collect(Collectors.toMap(CatsTestCaseSummary::getId, Function.identity(), (first, _) -> first));
        List<CatsTestCaseSummary> exercised = tests.stream().filter(test -> test.getFuzzer() != null).filter(test -> !isDiagnostic(test)).toList();
        this.testsByScenario = exercised.stream().filter(test -> operation(test).isPresent())
                .collect(Collectors.groupingBy(test -> scenarioKey(test).orElseThrow()));
        this.operations = exercised.stream().map(ComparisonEvidence::operation).flatMap(Optional::stream).collect(Collectors.toSet());
        this.operationFuzzers = exercised.stream().map(ComparisonEvidence::operationFuzzer).flatMap(Optional::stream).collect(Collectors.toSet());
        this.unscopedFuzzers = exercised.stream().filter(test -> operation(test).isEmpty()).map(CatsTestCaseSummary::getFuzzer)
                .collect(Collectors.toSet());
        this.authBlockedOperations = exercised.stream()
                .filter(test -> BaselineFailureRegistry.isSeedFuzzer(test.getFuzzer()))
                .filter(test -> AUTH_CODES.contains(test.getHttpResponseCode()))
                .map(ComparisonEvidence::operation).flatMap(Optional::stream).collect(Collectors.toSet());
        this.testOrder = new IdentityHashMap<>(exercised.size());
        this.lastNonAuthOrderByOperation = new HashMap<>();
        indexAuthTimeline(exercised);
    }

    private void indexAuthTimeline(List<CatsTestCaseSummary> exercised) {
        for (int index = 0; index < exercised.size(); index++) {
            CatsTestCaseSummary test = exercised.get(index);
            int order = orderOf(test, index);
            testOrder.put(test, order);
            if (!AUTH_CODES.contains(test.getHttpResponseCode())) {
                operation(test).ifPresent(op -> lastNonAuthOrderByOperation.merge(op, order, Math::max));
            }
        }
    }

    private static int orderOf(CatsTestCaseSummary test, int fallbackIndex) {
        String id = test.getId();
        if (id == null) {
            return fallbackIndex;
        }
        Matcher matcher = TRAILING_NUMBER.matcher(id);
        if (!matcher.find()) {
            return fallbackIndex;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException _) {
            return fallbackIndex;
        }
    }

    static ComparisonEvidence of(CatsTestReport report) {
        return new ComparisonEvidence(Optional.ofNullable(report.getTestCases()).orElse(List.of()).stream().filter(Objects::nonNull).toList());
    }

    /**
     * Tells why this run cannot confirm an observation of the other run.
     *
     * @param observation the observation
     * @param other       the evidence of the run that holds its tests
     * @param proof       what this run must show
     * @return empty when one of its tests has an equivalent here, otherwise the reason that got furthest
     */
    Optional<NotComparableReason> gap(Observation observation, ComparisonEvidence other, Proof proof) {
        List<CatsTestCaseSummary> observed = Optional.ofNullable(observation.testIds()).orElse(List.of()).stream().filter(Objects::nonNull)
                .map(other.testsById::get).filter(Objects::nonNull).filter(test -> operation(test).isPresent()).toList();
        if (observed.isEmpty()) {
            return coverageGap(observation);
        }
        if (observed.stream().anyMatch(test -> gap(test, other, proof).isEmpty())) {
            return Optional.empty();
        }
        return observed.stream().map(test -> gap(test, other, proof)).flatMap(Optional::stream).max(Comparator.naturalOrder());
    }

    /**
     * Returns which of the given tests this run saved as errors.
     *
     * @param testIds the tests of an observation in this run
     * @return the error tests, or empty when none of the tests is saved
     */
    Optional<List<String>> errorTests(List<String> testIds) {
        List<CatsTestCaseSummary> saved = Optional.ofNullable(testIds).orElse(List.of()).stream().filter(Objects::nonNull)
                .map(testsById::get).filter(Objects::nonNull).toList();
        return saved.isEmpty() ? Optional.empty() : Optional.of(saved.stream().filter(CatsTestCaseSummary::getError).map(CatsTestCaseSummary::getId).toList());
    }

    private Optional<NotComparableReason> gap(CatsTestCaseSummary observed, ComparisonEvidence other, Proof proof) {
        String scenario = scenarioKey(observed).orElseThrow();
        List<CatsTestCaseSummary> equivalent = testsByScenario.getOrDefault(scenario, List.of());
        if (equivalent.isEmpty()) {
            return Optional.of(coverageReason(operation(observed).orElseThrow(), operationFuzzer(observed).orElseThrow()));
        }
        boolean needsSameRequest = proof == Proof.SAME_REQUEST || !consistent(equivalent)
                || !consistent(other.testsByScenario.getOrDefault(scenario, List.of(observed)));
        List<CatsTestCaseSummary> sent = needsSameRequest
                ? equivalent.stream().filter(test -> sameRequest(test, observed)).toList() : equivalent;
        if (sent.isEmpty()) {
            return Optional.of(proof == Proof.SAME_REQUEST ? NotComparableReason.DIFFERENT_REQUEST : NotComparableReason.UNSTABLE_SCENARIO);
        }
        boolean reached = sent.stream().anyMatch(test -> !blockedBeforeLogic(test, observed));
        return reached ? Optional.empty() : Optional.of(NotComparableReason.PRECONDITION_NOT_MET);
    }

    private Optional<NotComparableReason> coverageGap(Observation observation) {
        boolean ran = Optional.ofNullable(observation.fuzzers()).orElse(List.of()).stream()
                .anyMatch(fuzzer -> unscopedFuzzers.contains(fuzzer) || operationFuzzers.contains(observation.operation() + SEPARATOR + fuzzer));
        return ran ? Optional.empty() : Optional.of(coverageReason(observation.operation(), ""));
    }

    private NotComparableReason coverageReason(String operation, String operationFuzzer) {
        if (operationFuzzers.contains(operationFuzzer)) {
            return NotComparableReason.SCENARIO_NOT_RUN;
        }
        return operations.contains(operation) ? NotComparableReason.FUZZER_NOT_RUN : NotComparableReason.OPERATION_NOT_RUN;
    }

    // When one scenario gets different statuses within either run, its outcome depends on the request, not the scenario.
    private static boolean consistent(List<CatsTestCaseSummary> equivalent) {
        return equivalent.stream().map(CatsTestCaseSummary::getHttpResponseCode).distinct().limit(2).count() == 1;
    }

    private static boolean sameRequest(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        return evidence.getRequestFingerprint() == null || observed.getRequestFingerprint() == null
                || evidence.getRequestFingerprint().equals(observed.getRequestFingerprint());
    }

    /**
     * Whether an equivalent test was blocked before reaching the endpoint logic that the other run's test reached:
     * a missing resource (404 on a parameterized path), an unexpected auth block (401 with no later non-auth response
     * on the same operation, or 401/403 when the operation's seed test was also auth-blocked), or a transient/transport
     * failure (429/503/9xx).
     */
    private boolean blockedBeforeLogic(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        return missedResource(evidence, observed)
                || blockedByAuth(evidence, observed)
                || blockedByInfrastructure(evidence, observed);
    }

    private static boolean missedResource(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        return evidence.getHttpResponseCode() == NOT_FOUND && observed.getHttpResponseCode() != NOT_FOUND
                && Strings.CS.contains(evidence.getPath(), "{") && !probesMissingResource(evidence);
    }

    private boolean blockedByAuth(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        int code = evidence.getHttpResponseCode();
        if (!AUTH_CODES.contains(code) || AUTH_CODES.contains(observed.getHttpResponseCode()) || expectsExactCode(evidence, code)) {
            return false;
        }
        String op = operation(evidence).orElse("");
        if (authBlockedOperations.contains(op)) {
            return true;
        }
        if (code != UNAUTHORIZED) {
            return false;
        }
        int order = testOrder.getOrDefault(evidence, Integer.MAX_VALUE);
        return lastNonAuthOrderByOperation.getOrDefault(op, Integer.MIN_VALUE) <= order;
    }

    private static boolean blockedByInfrastructure(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        int code = evidence.getHttpResponseCode();
        return isInfrastructureCode(code) && !isInfrastructureCode(observed.getHttpResponseCode()) && !expectsExactCode(evidence, code);
    }

    private static boolean isInfrastructureCode(int code) {
        return TRANSIENT_CODES.contains(code) || code >= TRANSPORT_CODE_FLOOR;
    }

    private static boolean expectsExactCode(CatsTestCaseSummary test, int code) {
        return test.getExpectedResponseCodes().contains(String.valueOf(code));
    }

    // Most fuzzers merely allow 404 among the rejections they accept, and RandomResources also accepts validation
    // errors because its random ids may exist; only a probe that expects nothing but absence reached its logic.
    private static boolean probesMissingResource(CatsTestCaseSummary test) {
        return !test.getExpectedResponseCodes().isEmpty() && ABSENCE_CODES.containsAll(test.getExpectedResponseCodes());
    }

    private static Optional<String> scenarioKey(CatsTestCaseSummary test) {
        String scenario = GenericMasks.normalizeErrorMessage(StringUtils.defaultString(test.getScenario()));
        return operationFuzzer(test).map(operationFuzzer -> operationFuzzer + SEPARATOR + scenario);
    }

    private static Optional<String> operationFuzzer(CatsTestCaseSummary test) {
        return operation(test).map(operation -> operation + SEPARATOR + test.getFuzzer());
    }

    private static Optional<String> operation(CatsTestCaseSummary test) {
        if (StringUtils.isAnyBlank(test.getHttpMethod(), test.getPath(), test.getFuzzer())) {
            return Optional.empty();
        }
        return Optional.of(test.getHttpMethod().toUpperCase(Locale.ROOT) + " " + test.getPath());
    }

    private static boolean isDiagnostic(CatsTestCaseSummary test) {
        return test.isDiagnosticOnly() || Strings.CS.startsWith(test.getResultDetails(), SEED_ONLY_DIAGNOSTIC_PREFIX);
    }
}
