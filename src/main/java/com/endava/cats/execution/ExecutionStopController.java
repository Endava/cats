package com.endava.cats.execution;

import com.endava.cats.args.StopArguments;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.report.ExecutionStatisticsListener;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.Set;

/**
 * Enforces global execution limits and the target-unavailable circuit breaker at test-case boundaries.
 */
@ApplicationScoped
public class ExecutionStopController {
    private static final int MAX_REQUIRED_DISTINCT_PATHS = 3;
    private static final Set<Integer> UNAVAILABLE_STATUS_CODES = Set.of(
            502, 503, 504,
            CatsResponse.ExceptionalResponse.CONNECTION_REFUSED.responseCode(),
            CatsResponse.ExceptionalResponse.CONNECTION_TIMEOUT.responseCode(),
            CatsResponse.ExceptionalResponse.CONNECTION_RESET.responseCode());

    private final StopArguments stopArguments;
    private final ExecutionStatisticsListener executionStatisticsListener;

    private boolean active;
    private boolean sessionOpen;
    private long startedAtMillis;
    private long initialErrors;
    private long initialProcessedTests;
    private int pathsInScope = 1;
    private long consecutiveUnavailable;
    private final Set<String> unavailablePaths = new HashSet<>();

    /**
     * Creates the controller.
     *
     * @param stopArguments               configured execution limits
     * @param executionStatisticsListener current execution statistics
     */
    @Inject
    public ExecutionStopController(StopArguments stopArguments,
                                   ExecutionStatisticsListener executionStatisticsListener) {
        this.stopArguments = stopArguments;
        this.executionStatisticsListener = executionStatisticsListener;
    }

    /**
     * Starts tracking a new session. Statistics accumulated by previous sessions are excluded.
     */
    public synchronized void startSession() {
        active = stopArguments.isAnyStopConditionProvided();
        sessionOpen = true;
        startedAtMillis = System.currentTimeMillis();
        initialErrors = executionStatisticsListener.getErrors();
        initialProcessedTests = executionStatisticsListener.getProcessedTests();
        pathsInScope = 1;
        resetUnavailableStreak();
    }

    /**
     * Records the number of distinct contract paths in scope for the current session so the
     * target-unavailable circuit breaker requires multi-path spread before aborting.
     *
     * @param pathsInScope number of paths scheduled to be fuzzed
     */
    public synchronized void setPathsInScope(int pathsInScope) {
        this.pathsInScope = Math.max(1, pathsInScope);
    }

    /**
     * Records the HTTP/transport outcome of a completed test case for the target-unavailable circuit breaker.
     *
     * @param contractPath the contract path of the test case
     * @param statusCode   the observed HTTP status code or synthetic CATS transport code
     */
    public synchronized void recordResponse(String contractPath, int statusCode) {
        if (!sessionOpen || !stopArguments.isStopAfterConsecutiveUnavailableEnabled()) {
            return;
        }
        if (UNAVAILABLE_STATUS_CODES.contains(statusCode)) {
            consecutiveUnavailable++;
            unavailablePaths.add(StringUtils.defaultIfBlank(contractPath, "<unknown>"));
            return;
        }
        if (statusCode > 0 && statusCode < 900) {
            resetUnavailableStreak();
        }
    }

    /**
     * Prevents a new test from starting when a limit was reached since the previous test.
     */
    public synchronized void checkBeforeTest() {
        checkLimits();
    }

    /**
     * Stops when a limit or the target-unavailable circuit breaker is reached after a test completes.
     */
    public synchronized void checkAfterTest() {
        checkUnavailableCircuitBreaker();
        checkLimits();
    }

    /**
     * Disables limit checks until another session starts.
     */
    public synchronized void finishSession() {
        active = false;
        sessionOpen = false;
        resetUnavailableStreak();
    }

    /**
     * Checks whether waiting for {@code waitMillis} would exceed the configured {@code --stopAfterTimeInSec} deadline.
     *
     * @param waitMillis proposed wait duration in milliseconds
     * @param nowMillis  current epoch time in milliseconds
     * @return {@code true} when a time limit is active and {@code nowMillis + waitMillis > deadlineMillis}
     */
    public synchronized boolean wouldExceedTimeLimit(long waitMillis, long nowMillis) {
        if (!active || stopArguments == null || stopArguments.getStopAfterTimeInSec() <= 0) {
            return false;
        }
        long deadlineMillis = startedAtMillis + stopArguments.getStopAfterTimeInSec() * 1_000L;
        return nowMillis + waitMillis > deadlineMillis;
    }

    private void checkLimits() {
        if (!active) {
            return;
        }

        long sessionErrors = Math.max(0, executionStatisticsListener.getErrors() - initialErrors);
        long sessionProcessedTests = Math.max(0,
                executionStatisticsListener.getProcessedTests() - initialProcessedTests);
        stopArguments.triggeredCondition(sessionErrors, sessionProcessedTests, startedAtMillis)
                .ifPresent(this::stopExecution);
    }

    private void checkUnavailableCircuitBreaker() {
        if (!sessionOpen || !stopArguments.isStopAfterConsecutiveUnavailableEnabled()) {
            return;
        }
        int requiredPaths = Math.min(MAX_REQUIRED_DISTINCT_PATHS, pathsInScope);
        if (consecutiveUnavailable < stopArguments.getStopAfterConsecutiveUnavailable()
                || unavailablePaths.size() < requiredPaths) {
            return;
        }
        long count = consecutiveUnavailable;
        int distinctPaths = unavailablePaths.size();
        finishSession();
        String pathNoun = distinctPaths == 1 ? "path" : "paths";
        throw new CatsExecutionLimitReachedException(
                "Stopped early: target unavailable for %d consecutive requests across %d %s (pass --stopAfterConsecutiveUnavailable=0 to disable)"
                        .formatted(count, distinctPaths, pathNoun),
                true);
    }

    private void resetUnavailableStreak() {
        consecutiveUnavailable = 0;
        unavailablePaths.clear();
    }

    private void stopExecution(StopArguments.StopCondition condition) {
        finishSession();
        throw new CatsExecutionLimitReachedException(stopArguments.describe(condition));
    }
}
