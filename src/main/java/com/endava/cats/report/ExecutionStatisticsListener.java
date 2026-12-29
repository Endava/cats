package com.endava.cats.report;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.util.AnsiUtils;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.Getter;
import org.fusesource.jansi.Ansi;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

/**
 * Listener for tracking execution statistics of CATS tests, including errors, warnings, successes, and results
 * intentionally omitted by reporting options.
 * This listener is confined to the execution thread and is not safe for concurrent use. Parallel execution requires
 * a coordinated redesign of test context, lifecycle events, statistics aggregation, and report generation.
 */
@ApplicationScoped
@DryRun
public class ExecutionStatisticsListener {
    /**
     * Map to track the count of errors per path.
     */
    private final Map<String, Long> errors = new HashMap<>();

    /**
     * Map to track the count of warnings per path.
     */
    private final Map<String, Long> warns = new HashMap<>();

    /**
     * Map to track the count of successful executions per path.
     */
    private final Map<String, Long> success = new HashMap<>();

    /**
     * Map to track results intentionally not reported because of reporting options, grouped by path.
     */
    private final Map<String, Long> skippedFromReporting = new HashMap<>();

    /**
     * Map to track the distribution of HTTP response codes.
     */
    private final Map<Integer, Integer> responseCodes = new HashMap<>();

    /**
     * Count of executed test cases (excluding pre-execution fuzzer skips) used to enforce {@code --stopAfterTests}.
     */
    @Getter
    private long processedTests;

    /**
     * Count of HTTP requests handed to the HTTP client for execution.
     */
    @Getter
    private long requestsAttempted;

    /**
     * Count of authentication errors.
     */
    @Getter
    private int authErrors;

    /**
     * Count of I/O errors.
     */
    @Getter
    private int ioErrors;

    /**
     * Count of logical requests that encountered HTTP 429 or 503+Retry-After throttling.
     */
    @Getter
    private long throttledRequests;

    /**
     * Count of throttled requests that recovered after retrying.
     */
    @Getter
    private long throttledRequestsRetried;

    private final Set<String> throttledOperations = new LinkedHashSet<>();

    @Getter
    private int effectiveRequestsPerMinute;

    private int lowestEffectiveRequestsPerMinute;

    @Getter
    private int configuredRequestsPerMinute;

    private final Map<String, Integer> operationTotalResponses = new LinkedHashMap<>();
    private final Map<String, Integer> operation429Responses = new LinkedHashMap<>();
    private final Set<String> operation2xx = new LinkedHashSet<>();
    private final Set<String> operation5xx = new LinkedHashSet<>();
    private final Set<String> operation405 = new LinkedHashSet<>();
    private final Set<String> operationNon405 = new LinkedHashSet<>();

    @Getter
    private RunOutcome runOutcome = RunOutcome.completed();

    /**
     * Resets all statistics and outcome metadata for a new execution session.
     */
    public void startSession() {
        errors.clear();
        warns.clear();
        success.clear();
        skippedFromReporting.clear();
        responseCodes.clear();
        throttledOperations.clear();
        operationTotalResponses.clear();
        operation429Responses.clear();
        operation2xx.clear();
        operation5xx.clear();
        operation405.clear();
        operationNon405.clear();
        processedTests = 0;
        requestsAttempted = 0;
        authErrors = 0;
        ioErrors = 0;
        throttledRequests = 0;
        throttledRequestsRetried = 0;
        effectiveRequestsPerMinute = 0;
        lowestEffectiveRequestsPerMinute = 0;
        configuredRequestsPerMinute = 0;
        runOutcome = RunOutcome.completed();
    }

    /**
     * Records that execution ended cooperatively after a configured limit was reached.
     *
     * @param details the limit that stopped execution
     */
    public void markLimitReached(String details) {
        runOutcome = RunOutcome.limitReached(details);
    }

    /**
     * Records that execution was cancelled.
     *
     * @param details cancellation details
     */
    public void markCancelled(String details) {
        runOutcome = RunOutcome.cancelled(details);
    }

    /**
     * Records that execution failed before normal completion.
     *
     * @param details failure details
     */
    public void markFailed(String details) {
        runOutcome = RunOutcome.failed(details);
    }

    /**
     * Captures the current statistics and outcome in one immutable representation.
     *
     * @param qualityGatePassed      whether the configured quality gate passed
     * @param qualityGateDescription human-readable configured quality gate
     * @return execution summary for reports and presentation layers
     */
    public ExecutionSummary snapshot(boolean qualityGatePassed, String qualityGateDescription) {
        return snapshotWithQualityGate(qualityGatePassed, qualityGateDescription);
    }

    /**
     * Evaluates the quality gate from the counts used to construct the session summary. Callers must honor this
     * listener's single-thread confinement.
     *
     * @param shouldFailBuild        quality-gate predicate receiving error and warning counts
     * @param qualityGateDescription human-readable configured quality gate
     * @return execution summary based on one coherent statistics snapshot
     */
    public ExecutionSummary snapshot(BiPredicate<Long, Long> shouldFailBuild,
                                     String qualityGateDescription) {
        long errorCount = getErrors();
        long warningCount = getWarns();
        return snapshotWithQualityGate(!shouldFailBuild.test(errorCount, warningCount), qualityGateDescription);
    }

    private ExecutionSummary snapshotWithQualityGate(boolean qualityGatePassed, String qualityGateDescription) {
        int reportedEffectiveRpm = resolveReportedEffectiveRpm();
        boolean gateEvaluated = runOutcome.status() == RunOutcome.Status.COMPLETED
                || runOutcome.status() == RunOutcome.Status.LIMIT_REACHED;
        return new ExecutionSummary(requestsAttempted, getAll(), getSuccess(), getWarns(), getErrors(),
                getSkippedFromReporting(), authErrors, ioErrors, getResponseCodeDistribution(),
                getTopFailingPaths(10), qualityGatePassed && gateEvaluated,
                qualityGateDescription, runOutcome,
                throttledRequests, throttledRequestsRetried, throttledOperations.size(),
                reportedEffectiveRpm, configuredRequestsPerMinute, getRateLimitedOperations());
    }

    private int resolveReportedEffectiveRpm() {
        if (effectiveRequestsPerMinute > 0 && configuredRequestsPerMinute > 0
                && effectiveRequestsPerMinute < configuredRequestsPerMinute) {
            return effectiveRequestsPerMinute;
        }
        if (lowestEffectiveRequestsPerMinute > 0 && lowestEffectiveRequestsPerMinute < configuredRequestsPerMinute) {
            return lowestEffectiveRequestsPerMinute;
        }
        return effectiveRequestsPerMinute;
    }

    public void recordThrottledRequest(String operation, int effectiveRpm, int configuredRpm) {
        this.throttledRequests++;
        if (operation != null && !operation.isBlank()) {
            this.throttledOperations.add(operation);
        }
        recordEffectiveRate(effectiveRpm, configuredRpm);
    }

    public void recordThrottledRequestRetried() {
        this.throttledRequestsRetried++;
    }

    public void recordEffectiveRate(int effectiveRpm, int configuredRpm) {
        if (configuredRpm > 0) {
            this.configuredRequestsPerMinute = configuredRpm;
        }
        if (effectiveRpm > 0) {
            this.effectiveRequestsPerMinute = effectiveRpm;
            if (this.lowestEffectiveRequestsPerMinute == 0 || effectiveRpm < this.lowestEffectiveRequestsPerMinute) {
                this.lowestEffectiveRequestsPerMinute = effectiveRpm;
            }
        }
    }

    public void recordOperationResponse(String operation, int responseCode, boolean expectsRateLimit) {
        if (operation == null || operation.isBlank()) {
            return;
        }
        recordOperationOutcome(operation, responseCode);
        if (expectsRateLimit) {
            return;
        }
        this.operationTotalResponses.merge(operation, 1, Integer::sum);
        if (responseCode == ResponseCodeFamily.STATUS_TOO_MANY_REQUESTS) {
            this.operation429Responses.merge(operation, 1, Integer::sum);
        }
    }

    private void recordOperationOutcome(String operation, int responseCode) {
        if (responseCode < 100 || responseCode >= 600) {
            return;
        }
        if (ResponseCodeFamily.is2xxCode(responseCode)) {
            this.operation2xx.add(operation);
        } else if (ResponseCodeFamily.is5xxCode(responseCode)) {
            this.operation5xx.add(operation);
        }
        if (responseCode == 405) {
            this.operation405.add(operation);
        } else {
            this.operationNon405.add(operation);
        }
    }

    public boolean hasObserved2xx(String operation) {
        return operation != null && this.operation2xx.contains(operation);
    }

    public boolean hasObserved5xx(String operation) {
        return operation != null && this.operation5xx.contains(operation);
    }

    public boolean hasObservedOnly405(String operation) {
        return operation != null && this.operation405.contains(operation) && !this.operationNon405.contains(operation);
    }

    public boolean hasObservedNon405(String operation) {
        return operation != null && this.operationNon405.contains(operation);
    }

    public int getThrottledOperationsCount() {
        return this.throttledOperations.size();
    }

    public List<String> getRateLimitedOperations() {
        return operationTotalResponses.entrySet().stream()
                .filter(entry -> entry.getValue() > 0
                        && operation429Responses.getOrDefault(entry.getKey(), 0) * 2 > entry.getValue())
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    /**
     * Increases the count of authentication errors.
     */
    public void increaseAuthErrors() {
        this.authErrors++;
    }

    /**
     * Increases the count of I/O errors.
     */
    public void increaseIoErrors() {
        this.ioErrors++;
    }

    /**
     * Records an HTTP request immediately before it is handed to the HTTP client.
     */
    public void increaseRequestsAttempted() {
        this.requestsAttempted++;
    }

    /**
     * Records a processed test-case boundary for execution stop limits.
     */
    public void increaseProcessedTests() {
        this.processedTests++;
    }


    /**
     * Increases the count of results intentionally not reported for a specific path.
     *
     * @param path the path for which the not-reported count is increased
     */
    public void increaseSkippedFromReporting(String path) {
        this.skippedFromReporting.merge(path, 1L, Long::sum);
    }

    /**
     * Increases the count of errors for a specific path.
     *
     * @param path The path for which errors are increased.
     */
    public void increaseErrors(String path) {
        this.errors.merge(path, 1L, Long::sum);
    }

    /**
     * Increases the count of warnings for a specific path.
     *
     * @param path The path for which warnings are increased.
     */
    public void increaseWarns(String path) {
        this.warns.merge(path, 1L, Long::sum);
    }

    /**
     * Increases the count of successful executions for a specific path.
     *
     * @param path The path for which successful executions are increased.
     */
    public void increaseSuccess(String path) {
        this.success.merge(path, 1L, Long::sum);
    }

    /**
     * Records an HTTP response code occurrence.
     *
     * @param responseCode The HTTP response code to record.
     */
    public void recordResponseCode(int responseCode) {
        this.responseCodes.merge(responseCode, 1, Integer::sum);
    }

    /**
     * Gets the distribution of HTTP response codes.
     *
     * @return A map of response codes to their occurrence counts.
     */
    public Map<Integer, Integer> getResponseCodeDistribution() {
        return new HashMap<>(this.responseCodes);
    }

    /**
     * Gets the top failing paths sorted by error count in descending order.
     *
     * @param limit The maximum number of paths to return.
     * @return A map of paths to their error counts, limited to the specified number.
     */
    public Map<String, Long> getTopFailingPaths(int limit) {
        return this.errors.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(limit)
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (e1, _) -> e1,
                        LinkedHashMap::new
                ));
    }

    /**
     * Gets the total count of errors across all paths.
     *
     * @return The total count of errors.
     */
    public long getErrors() {
        return this.errors.values().stream().reduce(0L, Long::sum);
    }

    /**
     * Gets the total count of warnings across all paths.
     *
     * @return The total count of warnings.
     */
    public long getWarns() {
        return this.warns.values().stream().reduce(0L, Long::sum);
    }

    /**
     * Gets the total count of successful executions across all paths.
     *
     * @return The total count of successful executions.
     */
    public long getSuccess() {
        return this.success.values().stream().reduce(0L, Long::sum);
    }

    /**
     * Gets the total count of results intentionally not reported because of reporting options.
     *
     * @return the total count of results not reported
     */
    public long getSkippedFromReporting() {
        return this.skippedFromReporting.values().stream().reduce(0L, Long::sum);
    }

    /**
     * Gets the total count of all executions (successes + warnings + errors).
     *
     * @return The total count of all executions.
     */
    public long getAll() {
        return this.getSuccess() + this.getWarns() + this.getErrors();
    }

    /**
     * Checks if there are many authentication errors, considering their ratio to the total number of executions.
     *
     * @return {@code true} if there are many authentication errors, {@code false} otherwise.
     */
    public boolean areManyAuthErrors() {
        return authErrors > 0 && authErrors <= getAll() && authErrors >= this.getAll() / 2;
    }

    /**
     * Checks if there are many I/O errors, considering their ratio to the total number of executions.
     *
     * @return {@code true} if there are many I/O errors, {@code false} otherwise.
     */
    public boolean areManyIoErrors() {
        return ioErrors > 0 && ioErrors >= this.getAll() / 2;
    }

    /**
     * Formats error, warning, and success counters using CATS console styling.
     *
     * @param errorCount   number of errors
     * @param warnCount    number of warnings
     * @param successCount number of successes
     * @return formatted result summary string
     */
    public static String formatResultCounts(long errorCount, long warnCount, long successCount) {
        String errorsString = errorCount > 0 ? AnsiUtils.boldRed("✖ " + errorCount) : AnsiUtils.dim("✖ 0");
        String warnsString = warnCount > 0 ? AnsiUtils.boldColor("⚠ " + warnCount, Ansi.Color.YELLOW) : AnsiUtils.dim("⚠ 0");
        String successString = successCount > 0 ? AnsiUtils.green("✔ " + successCount) : AnsiUtils.dim("✔ 0");
        return "%s  %s  %s".formatted(errorsString, warnsString, successString);
    }

    /**
     * Gets the total count of all executions (successes + warnings + errors) for a specific path.
     *
     * @param path The path for which to get the total count of executions.
     * @return The total count of executions for the specified path.
     */
    public long getExecutionsPerPath(String path) {
        return getErrorsPerPath(path) + getWarnsPerPath(path) + getSuccessPerPath(path);
    }

    /**
     * Gets the count of errors for a specific path.
     *
     * @param path the path key
     * @return error count for that path
     */
    public long getErrorsPerPath(String path) {
        return this.errors.getOrDefault(path, 0L);
    }

    /**
     * Gets the count of warnings for a specific path.
     *
     * @param path the path key
     * @return warning count for that path
     */
    public long getWarnsPerPath(String path) {
        return this.warns.getOrDefault(path, 0L);
    }

    /**
     * Gets the count of successful executions for a specific path.
     *
     * @param path the path key
     * @return success count for that path
     */
    public long getSuccessPerPath(String path) {
        return this.success.getOrDefault(path, 0L);
    }

}
