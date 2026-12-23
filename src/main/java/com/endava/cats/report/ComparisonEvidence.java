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
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Which tests a run saved, so a difference counts only when the other run exercised an equivalent test: the same
 * operation, fuzzer and masked scenario (scoped by {@link RequestShape} when both runs recorded shapes). Unseeded
 * runs send different requests for the same scenario, so the request itself ({@link RequestFingerprint}) is only
 * required to confirm a fix, a transport failure, or when the evidence run itself got different statuses for that
 * scenario, which shows its baseline outcome depended on the exact request. A target run's own partial failure never
 * excuses itself from being reported as new when the baseline was consistent. An equivalent test that was blocked
 * before reaching the endpoint logic is no evidence, see {@link #blockedBeforeLogic}. Tests whose summary is not saved
 * fall back to the operation and fuzzer.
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
    private final String side;
    private final Map<String, CatsTestCaseSummary> testsById;
    private final Map<String, List<CatsTestCaseSummary>> testsByScenario;
    private final Map<String, List<CatsTestCaseSummary>> testsByScenarioAndShape;
    private final boolean hasRequestShapes;
    private final Set<String> operations;
    private final Set<String> operationFuzzers;
    private final Set<String> unscopedFuzzers;
    private final Set<String> authBlockedOperations;
    private final IdentityHashMap<CatsTestCaseSummary, Integer> testOrder;
    private final Map<String, Integer> lastNonAuthOrderByOperation;

    /** Why an observation could not be confirmed, with an optional concrete diagnostic message. */
    record Gap(NotComparableReason reason, String detail) {
        static Gap of(NotComparableReason reason) {
            return new Gap(reason, null);
        }
    }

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

    private ComparisonEvidence(String side, List<CatsTestCaseSummary> tests) {
        this.side = side;
        this.testsById = tests.stream().filter(test -> test.getId() != null)
                .collect(Collectors.toMap(CatsTestCaseSummary::getId, Function.identity(), (first, _) -> first));
        List<CatsTestCaseSummary> exercised = tests.stream().filter(test -> test.getFuzzer() != null).filter(test -> !isDiagnostic(test)).toList();
        this.testsByScenario = exercised.stream().filter(test -> operation(test).isPresent())
                .collect(Collectors.groupingBy(test -> scenarioKey(test).orElseThrow()));
        this.testsByScenarioAndShape = exercised.stream()
                .filter(test -> operation(test).isPresent() && test.getRequestShape() != null)
                .collect(Collectors.groupingBy(test -> shapeKey(scenarioKey(test).orElseThrow(), test.getRequestShape())));
        this.hasRequestShapes = !this.testsByScenarioAndShape.isEmpty();
        this.operations = exercised.stream().map(ComparisonEvidence::operation).flatMap(Optional::stream).collect(Collectors.toSet());
        this.operationFuzzers = exercised.stream().map(ComparisonEvidence::operationFuzzer).flatMap(Optional::stream).collect(Collectors.toSet());
        this.unscopedFuzzers = exercised.stream().filter(test -> operation(test).isEmpty()).map(CatsTestCaseSummary::getFuzzer)
                .collect(Collectors.toSet());
        this.authBlockedOperations = exercised.stream()
                .filter(test -> BaselineFailureRegistry.isSeedFuzzer(test.getFuzzer()))
                .filter(ComparisonEvidence::authRejected)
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
            if (!authRejected(test)) {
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
        return of(report, "run");
    }

    static ComparisonEvidence of(CatsTestReport report, String side) {
        return new ComparisonEvidence(side, Optional.ofNullable(report.getTestCases()).orElse(List.of()).stream().filter(Objects::nonNull).toList());
    }

    /**
     * Tells why this run cannot confirm an observation of the other run.
     *
     * @param observation the observation
     * @param other       the evidence of the run that holds its tests
     * @param proof       what this run must show
     * @return empty when one of its tests has an equivalent here, otherwise the reason that got furthest
     */
    Optional<Gap> gap(Observation observation, ComparisonEvidence other, Proof proof) {
        List<CatsTestCaseSummary> observed = Optional.ofNullable(observation.testIds()).orElse(List.of()).stream().filter(Objects::nonNull)
                .map(other.testsById::get).filter(Objects::nonNull).filter(test -> operation(test).isPresent()).toList();
        if (observed.isEmpty()) {
            return coverageGap(observation);
        }
        List<Optional<Gap>> gaps = observed.stream().map(test -> gap(test, other, proof)).toList();
        if (gaps.stream().anyMatch(Optional::isEmpty)) {
            return Optional.empty();
        }
        return gaps.stream().flatMap(Optional::stream).max(Comparator.comparing(Gap::reason));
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

    private Optional<Gap> gap(CatsTestCaseSummary observed, ComparisonEvidence other, Proof proof) {
        String scenario = scenarioKey(observed).orElseThrow();
        List<CatsTestCaseSummary> scenarioTests = testsByScenario.getOrDefault(scenario, List.of());
        if (scenarioTests.isEmpty()) {
            return Optional.of(Gap.of(coverageReason(operation(observed).orElseThrow(), operationFuzzer(observed).orElseThrow())));
        }
        boolean useShape = hasRequestShapes && other.hasRequestShapes && observed.getRequestShape() != null;
        List<CatsTestCaseSummary> shapeMatches = useShape
                ? testsByScenarioAndShape.getOrDefault(shapeKey(scenario, observed.getRequestShape()), List.of()) : List.of();
        List<CatsTestCaseSummary> equivalent = shapeMatches.isEmpty() ? scenarioTests : shapeMatches;
        return evaluateEquivalent(observed, equivalent, proof);
    }

    private Optional<Gap> evaluateEquivalent(CatsTestCaseSummary observed, List<CatsTestCaseSummary> equivalent, Proof proof) {
        boolean needsSameRequest = proof == Proof.SAME_REQUEST || !consistent(equivalent);
        List<CatsTestCaseSummary> sent = needsSameRequest
                ? equivalent.stream().filter(test -> sameRequest(test, observed)).toList() : equivalent;
        if (sent.isEmpty()) {
            return Optional.of(proof == Proof.SAME_REQUEST
                    ? Gap.of(NotComparableReason.DIFFERENT_REQUEST)
                    : new Gap(NotComparableReason.UNSTABLE_SCENARIO, unstableDetail(observed.getFuzzer(), equivalent)));
        }
        boolean reached = sent.stream().anyMatch(test -> !blockedBeforeLogic(test, observed));
        return reached ? Optional.empty() : Optional.of(Gap.of(NotComparableReason.PRECONDITION_NOT_MET));
    }

    private String unstableDetail(String fuzzer, List<CatsTestCaseSummary> mixed) {
        List<Integer> statuses = mixed.stream().map(CatsTestCaseSummary::getHttpResponseCode).distinct().sorted().toList();
        return "%s got mixed HTTP statuses %s across %d tests for the same scenario of %s, so only the same request in the %s can confirm it"
                .formatted(side, statuses, mixed.size(), fuzzer, side);
    }

    private static String shapeKey(String scenario, String requestShape) {
        return scenario + SEPARATOR + requestShape;
    }

    private Optional<Gap> coverageGap(Observation observation) {
        boolean ran = Optional.ofNullable(observation.fuzzers()).orElse(List.of()).stream()
                .anyMatch(fuzzer -> unscopedFuzzers.contains(fuzzer) || operationFuzzers.contains(observation.operation() + SEPARATOR + fuzzer));
        return ran ? Optional.empty() : Optional.of(Gap.of(coverageReason(observation.operation(), "")));
    }

    private NotComparableReason coverageReason(String operation, String operationFuzzer) {
        if (operationFuzzers.contains(operationFuzzer)) {
            return NotComparableReason.SCENARIO_NOT_RUN;
        }
        return operations.contains(operation) ? NotComparableReason.FUZZER_NOT_RUN : NotComparableReason.OPERATION_NOT_RUN;
    }

    // When one scenario gets different statuses within the evidence run, its outcome depends on the request, not the scenario.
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
        return hasStatus(evidence, code -> code == NOT_FOUND) && !hasStatus(observed, code -> code == NOT_FOUND)
                && Strings.CS.contains(evidence.getPath(), "{") && !probesMissingResource(evidence);
    }

    private boolean blockedByAuth(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        if (authRejected(observed) || !hasStatus(evidence, code -> AUTH_CODES.contains(code) && !expectsExactCode(evidence, code))) {
            return false;
        }
        String op = operation(evidence).orElse("");
        if (authBlockedOperations.contains(op)) {
            return true;
        }
        if (!hasStatus(evidence, code -> code == UNAUTHORIZED) || expectsExactCode(evidence, UNAUTHORIZED)) {
            return false;
        }
        int order = testOrder.getOrDefault(evidence, Integer.MAX_VALUE);
        return lastNonAuthOrderByOperation.getOrDefault(op, Integer.MIN_VALUE) <= order;
    }

    private static boolean blockedByInfrastructure(CatsTestCaseSummary evidence, CatsTestCaseSummary observed) {
        return !hasStatus(observed, ComparisonEvidence::isInfrastructureCode)
                && hasStatus(evidence, code -> isInfrastructureCode(code) && !expectsExactCode(evidence, code));
    }

    private static boolean authRejected(CatsTestCaseSummary test) {
        return hasStatus(test, AUTH_CODES::contains);
    }

    // Either layer can block the operation. Older summaries contain only the effective status.
    private static boolean hasStatus(CatsTestCaseSummary test, IntPredicate matches) {
        return matches.test(test.getHttpResponseCode())
                || (test.isStatusRemapped() && matches.test(test.effectiveWireHttpResponseCode()));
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
