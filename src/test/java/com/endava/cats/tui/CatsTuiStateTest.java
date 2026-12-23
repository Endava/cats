package com.endava.cats.tui;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.tui.model.RunConfigurationSnapshot;
import com.endava.cats.tui.model.TestResultSnapshot;
import dev.tamboui.tui.event.KeyCode;
import dev.tamboui.tui.event.KeyEvent;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

@QuarkusTest
class CatsTuiStateTest {
    private static final Instant NOW = Instant.parse("2026-07-31T10:00:00Z");

    @Test
    void shouldTrackLiveProgress() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.SessionStarted(NOW, "cats", "1", "today", "test"));
        state.accept(new CatsExecutionEvent.ConfigurationLoaded(NOW,
                new RunConfigurationSnapshot("1", "openapi.yml", "http://localhost", List.of("GET"),
                        2, 4, 2, 2)));
        state.accept(new CatsExecutionEvent.PathStarted(NOW, "/pets"));
        state.accept(new CatsExecutionEvent.FuzzerStarted(NOW, "MissingFields", "/pets", "POST"));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("success")));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("warning")));
        state.accept(new CatsExecutionEvent.Throttled(NOW, 1000L, 300));
        state.accept(new CatsExecutionEvent.PathCompleted(NOW, "/pets"));

        Assertions.assertThat(state.pathProgress()).isEqualTo(0.5);
        Assertions.assertThat(state.pathProgressLabel()).isEqualTo("1 / 2 paths");
        Assertions.assertThat(state.currentPath()).isEqualTo("/pets");
        Assertions.assertThat(state.currentFuzzer()).isEqualTo("MissingFields (POST)");
        Assertions.assertThat(state.reportedResults()).isEqualTo(2);
        Assertions.assertThat(state.success()).isEqualTo(1);
        Assertions.assertThat(state.warnings()).isEqualTo(1);
        Assertions.assertThat(state.throttledRequests()).isEqualTo(1);
        Assertions.assertThat(state.lastThrottleWaitMs()).isEqualTo(1000L);
        Assertions.assertThat(state.effectiveRpm()).isEqualTo(300);

    }

    @Test
    void shouldReplaceLiveCountsWithFinalSummary() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.SessionStarted(NOW, "cats", "1", "today", "test"));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("success")));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("warning")));

        state.accept(new CatsExecutionEvent.SessionEnded(NOW.plusSeconds(5),
                new ExecutionSummary(20, 18, 10, 3, 5, 2, 0, 0, Map.of(200, 10),
                        Map.of("/pets", 5L), false, "Default: fail on any error", RunOutcome.completed())));

        Assertions.assertThat(state.running()).isFalse();
        Assertions.assertThat(state.status()).isEqualTo("Finished");
        Assertions.assertThat(state.success()).isEqualTo(10);
        Assertions.assertThat(state.warnings()).isEqualTo(3);
        Assertions.assertThat(state.errors()).isEqualTo(5);
        Assertions.assertThat(state.reportedResults()).isEqualTo(18);
        Assertions.assertThat(state.requestsAttempted()).isEqualTo(20);
        Assertions.assertThat(state.reportedResults()).isEqualTo(18);
        Assertions.assertThat(state.skippedFromReporting()).isEqualTo(2);
        Assertions.assertThat(state.topFailingPaths()).contains("/pets (5)");
        Assertions.assertThat(state.qualityGatePassed()).isFalse();
        Assertions.assertThat(state.qualityGateStatus()).isEqualTo("FAILED");
        Assertions.assertThat(state.qualityGateDescription()).isEqualTo("Default: fail on any error");
        Assertions.assertThat(state.elapsed()).isEqualTo("00:00:05");

        state.handleKey(KeyEvent.ofChar('3'));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.SUMMARY);
    }

    @Test
    void shouldExposeSessionFailure() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.SessionEnded(NOW,
                new ExecutionSummary(7, 6, 4, 1, 1, 1, 0, 0, Map.of(), Map.of(),
                        false, "failed", RunOutcome.failed("Contract cannot be read"))));

        Assertions.assertThat(state.running()).isFalse();
        Assertions.assertThat(state.status()).isEqualTo("Failed");
        Assertions.assertThat(state.qualityGateStatus()).isEqualTo("NOT EVALUATED");
        Assertions.assertThat(state.failureMessage()).isEqualTo("Contract cannot be read");
        Assertions.assertThat(state.requestsAttempted()).isEqualTo(7);
    }

    @Test
    void shouldExposeTerminalFailureWithoutASessionSummary() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.TerminalFailed(NOW, "Worker failed before session completion"));

        Assertions.assertThat(state.running()).isFalse();
        Assertions.assertThat(state.status()).isEqualTo("Failed");
        Assertions.assertThat(state.qualityGateStatus()).isEqualTo("PENDING");
        Assertions.assertThat(state.failureMessage()).isEqualTo("Worker failed before session completion");
        Assertions.assertThat(state.summary()).isNull();
    }

    @Test
    void shouldExposeSessionCancellation() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.SessionEnded(NOW,
                new ExecutionSummary(5, 4, 3, 1, 0, 1, 0, 0, Map.of(), Map.of(),
                        false, "Default: fail on any error", RunOutcome.cancelled("Execution cancelled by user"))));

        Assertions.assertThat(state.running()).isFalse();
        Assertions.assertThat(state.status()).isEqualTo("Cancelled");
        Assertions.assertThat(state.qualityGatePassed()).isFalse();
        Assertions.assertThat(state.qualityGateStatus()).isEqualTo("NOT EVALUATED");
        Assertions.assertThat(state.failureMessage()).isEqualTo("Execution cancelled by user");
        Assertions.assertThat(state.requestsAttempted()).isEqualTo(5);
    }

    @Test
    void shouldExposeLimitReachedAsANormalCompletion() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.SessionEnded(NOW,
                new ExecutionSummary(10, 10, 8, 1, 1, 0, 0, 0, Map.of(), Map.of(),
                        true, "done", RunOutcome.limitReached("Maximum tests reached"))));

        Assertions.assertThat(state.running()).isFalse();
        Assertions.assertThat(state.status()).isEqualTo("Limit reached");
        Assertions.assertThat(state.qualityGateStatus()).isEqualTo("PASSED");
        Assertions.assertThat(state.failureMessage()).isNull();
        Assertions.assertThat(state.summary().outcome().details()).isEqualTo("Maximum tests reached");
    }

    @Test
    void shouldFilterNavigateAndOpenTestDetails() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "success", 200, 10)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("2", "warning", 422, 20)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("3", "error", 500, 90)));

        state.handleKey(KeyEvent.ofChar('2'));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
        Assertions.assertThat(state.filteredResults()).hasSize(3);
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("1");

        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("2");

        state.handleKey(KeyEvent.ofChar('e'));
        Assertions.assertThat(state.filter()).isEqualTo(CatsTuiState.ResultFilter.ERROR);
        Assertions.assertThat(state.filteredResults()).extracting(TestResultSnapshot::id).containsExactly("3");

        state.updateViewport(80, 100);
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.DETAIL);
        Assertions.assertThat(state.visibleDetailLines()).anyMatch(line -> line.startsWith("Scenario:"))
                .anyMatch(line -> line.startsWith("Expected Result:"))
                .anyMatch(line -> line.startsWith("Result Reason:"))
                .anyMatch(line -> line.startsWith("Result Details:"))
                .anyMatch(line -> line.startsWith("Test Trace Id:"))
                .anyMatch(line -> line.startsWith("Contract Path:"))
                .anyMatch(line -> line.startsWith("Full Request Path:"))
                .anyMatch(line -> line.equals("REQUEST DETAILS"))
                .anyMatch(line -> line.startsWith("Http Method:"))
                .anyMatch(line -> line.startsWith("HTTP Response Code:") && line.contains("Response Time:"))
                .anyMatch(line -> line.startsWith("Content Type:") && line.contains("Content Length:"))
                .anyMatch(line -> line.startsWith("CATS Replay:"));
        Assertions.assertThat(state.visibleDetailLines()).noneMatch(line -> line.indexOf('\u001b') >= 0);
        Assertions.assertThat(state.visibleDetailLines()).allMatch(line -> line.length() <= 76);

        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
    }

    @Test
    void shouldBuildCategoryResponseAndTimingSummary() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "success", 200, 10)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("2", "error", 500, 90)));

        Assertions.assertThat(state.averageResponseTime()).isEqualTo(50);
        Assertions.assertThat(state.maximumResponseTime()).isEqualTo(90);
        Assertions.assertThat(state.responseCodeSummary()).contains("200: 1", "500: 1");
        Assertions.assertThat(state.categorySummary())
                .contains("fuzzer: 2 tests, 1 Errors, 0 Skipped, Average Response Time 50ms");
        Assertions.assertThat(state.fuzzerStatistics(5)).singleElement().satisfies(row -> {
            Assertions.assertThat(row.fuzzer()).isEqualTo("fuzzer");
            Assertions.assertThat(row.total()).isEqualTo(2);
            Assertions.assertThat(row.success()).isEqualTo(1);
            Assertions.assertThat(row.errors()).isEqualTo(1);
        });
    }

    @Test
    void shouldUseAvailableHeightAndScrollThroughEveryFuzzer() {
        CatsTuiState state = new CatsTuiState();
        for (int index = 1; index <= 6; index++) {
            state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                    test(String.valueOf(index), "success", 200, 10, "fuzzer-" + index)));
        }

        state.updateViewport(80, 24);
        Assertions.assertThat(state.fuzzerPageSize(CatsTuiState.Screen.OVERVIEW)).isEqualTo(1);
        Assertions.assertThat(state.fuzzerStatistics(state.fuzzerOffset(),
                state.fuzzerPageSize(CatsTuiState.Screen.OVERVIEW))).hasSize(1);

        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        Assertions.assertThat(state.fuzzerOffset()).isEqualTo(1);
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        Assertions.assertThat(state.fuzzerOffset()).isEqualTo(2);

        state.handleKey(KeyEvent.ofChar('3'));
        Assertions.assertThat(state.fuzzerPageSize(CatsTuiState.Screen.SUMMARY)).isEqualTo(2);
        Assertions.assertThat(state.fuzzerOffset()).isEqualTo(2);
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        Assertions.assertThat(state.fuzzerOffset()).isEqualTo(4);
        Assertions.assertThat(state.fuzzerStatistics(state.fuzzerOffset(),
                state.fuzzerPageSize(CatsTuiState.Screen.SUMMARY))).hasSize(2);

        state.updateViewport(80, 40);
        Assertions.assertThat(state.fuzzerStatistics(state.fuzzerOffset(),
                state.fuzzerPageSize(CatsTuiState.Screen.SUMMARY))).hasSize(6);
        Assertions.assertThat(state.fuzzerOffset()).isZero();
    }

    @Test
    void shouldUseTheAvailableTerminalHeightAndWidthForDetails() {
        CatsTuiState state = new CatsTuiState();
        state.updateViewport(120, 40);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "error", 500, 90)));
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));

        Assertions.assertThat(state.visibleDetailLines()).hasSizeGreaterThan(20)
                .allMatch(line -> line.length() <= 116);
    }

    @Test
    void shouldSearchRetainedTestsWithoutTriggeringNavigationKeys() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                test("1", "error", 500, 90, "SchemaFuzzer", "/pets", "Schema validation failed", "invalid pet")));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                test("2", "warning", 422, 20, "BoundaryFuzzer", "/orders", "Unexpected code", "large order")));
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofChar('/'));
        "schema".chars().forEach(character -> state.handleKey(KeyEvent.ofChar(character)));

        Assertions.assertThat(state.searchEditing()).isTrue();
        Assertions.assertThat(state.filteredResults()).extracting(TestResultSnapshot::id).containsExactly("1");
        Assertions.assertThat(state.status()).isEqualTo("Starting CATS");

        state.handleKey(KeyEvent.ofChar(0x1F63A));
        state.handleKey(KeyEvent.ofKey(KeyCode.BACKSPACE));
        Assertions.assertThat(state.searchQuery()).isEqualTo("schema");
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.searchEditing()).isFalse();
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.searchQuery()).isEmpty();
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.OVERVIEW);
    }

    @Test
    void shouldAggregateIssuesAndPathsBeyondRetainedDetailsAndDrillDown() {
        CatsTuiState state = new CatsTuiState(2);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                test("1", "error", 500, 90, "First", "/pets", "Schema failed", "one")));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                test("2", "warning", 422, 20, "Second", "/pets", "Schema failed", "two")));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                test("3", "error", 503, 70, "Third", "/orders", "Unavailable", "three")));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                test("4", "warning", 0, 0, "Contract", "/contract", "Contract issue", "four")));

        Assertions.assertThat(state.issueStatistics()).hasSize(3);
        Assertions.assertThat(state.issueStatistics()).filteredOn(row -> row.reason().equals("Schema failed"))
                .singleElement().satisfies(row -> {
                    Assertions.assertThat(row.total()).isEqualTo(2);
                    Assertions.assertThat(row.errors()).isEqualTo(1);
                    Assertions.assertThat(row.warnings()).isEqualTo(1);
                    Assertions.assertThat(row.pathCount()).isEqualTo(1);
                });
        Assertions.assertThat(state.issueStatistics()).filteredOn(row -> row.reason().equals("Contract issue"))
                .singleElement().extracting(CatsTuiState.IssueStatisticsRow::responseCodes).isEqualTo("n/a");
        Assertions.assertThat(state.pathStatistics()).filteredOn(row -> row.path().equals("/pets"))
                .singleElement().satisfies(row -> Assertions.assertThat(row.total()).isEqualTo(2));

        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofChar('s'));
        state.handleKey(KeyEvent.ofChar('4'));
        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
        Assertions.assertThat(state.filter()).isEqualTo(CatsTuiState.ResultFilter.ALL);
        Assertions.assertThat(state.filteredResults()).allMatch(test -> test.resultReason().equals("Contract issue"));
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.ISSUES);

        state.handleKey(KeyEvent.ofChar('5'));
        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.resultsContext()).startsWith("Path: ");
        Assertions.assertThat(state.filteredResults()).allMatch(test ->
                test.contractPath().equals(state.filteredResults().getFirst().contractPath()));
    }

    @Test
    void shouldOrderSlowTestsAndReturnToPerformanceScreenFromDetails() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("fast", "success", 200, 5)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("slow", "error", 500, 900)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("skip", "skipped", 0, 5000)));

        List<TestResultSnapshot> initialRanking = state.slowestResults();
        Assertions.assertThat(initialRanking).extracting(TestResultSnapshot::id)
                .containsExactly("slow", "fast");
        Assertions.assertThat(state.slowestResults()).isSameAs(initialRanking);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("slowest", "warning", 429, 1200)));
        Assertions.assertThat(state.slowestResults()).isNotSameAs(initialRanking)
                .extracting(TestResultSnapshot::id).containsExactly("slowest", "slow", "fast");
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofChar('e'));
        state.handleKey(KeyEvent.ofChar('6'));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.DETAIL);
        Assertions.assertThat(state.filter()).isEqualTo(CatsTuiState.ResultFilter.ALL);
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("slowest");
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.SLOWEST);
    }

    @Test
    void shouldPageThroughLongIssuePathAndSlowestTables() {
        CatsTuiState state = new CatsTuiState();
        state.updateViewport(80, 24);
        for (int index = 0; index < 20; index++) {
            state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                    test("id-%02d".formatted(index), "error", 500, index, "fuzzer",
                            "/path-%02d".formatted(index), "issue-%02d".formatted(index), "scenario")));
        }

        state.handleKey(KeyEvent.ofChar('4'));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.resultsContext()).isEqualTo("Result Reason: issue-14");

        state.handleKey(KeyEvent.ofChar('5'));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.resultsContext()).isEqualTo("Path: /path-14");

        state.handleKey(KeyEvent.ofChar('6'));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("id-05");
    }

    @Test
    void shouldUseConfiguredPathsForProgress() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.ConfigurationLoaded(NOW,
                new RunConfigurationSnapshot("1", "openapi.yml", "http://localhost", List.of("GET"),
                        2, 20, 2, 10)));
        state.accept(new CatsExecutionEvent.PathCompleted(NOW, "/pets"));

        Assertions.assertThat(state.pathProgress()).isEqualTo(0.5);
        Assertions.assertThat(state.pathProgressLabel()).isEqualTo("1 / 2 paths");
    }

    @Test
    void shouldTrackAndFilterSkippedResultsWithoutPollutingTimingOrCodes() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.RequestAttempted(NOW));
        state.accept(new CatsExecutionEvent.RequestAttempted(NOW));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "success", 200, 10)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("2", "skip_reporting", 503, 90)));

        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofChar('i'));

        Assertions.assertThat(state.filteredResults()).extracting(TestResultSnapshot::id).containsExactly("2");
        Assertions.assertThat(state.skippedFromReporting()).isEqualTo(1);
        Assertions.assertThat(state.requestsAttempted()).isEqualTo(2);
        Assertions.assertThat(state.averageResponseTime()).isEqualTo(10);
        Assertions.assertThat(state.responseCodeSummary()).contains("200: 1").doesNotContain("503");

        state.accept(new CatsExecutionEvent.SessionEnded(NOW,
                new ExecutionSummary(2, 1, 1, 0, 0, 1, 0, 0,
                        Map.of(200, 1), Map.of(), true, "", RunOutcome.completed())));

        Assertions.assertThat(state.skippedFromReporting()).isEqualTo(1);
        Assertions.assertThat(state.requestsAttempted()).isEqualTo(2);
    }

    @Test
    void shouldBoundRetainedDetailsWhileKeepingCompleteCounts() {
        CatsTuiState state = new CatsTuiState(2);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "success", 200, 10)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("2", "warning", 400, 20)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("3", "error", 500, 30)));

        Assertions.assertThat(state.reportedResults()).isEqualTo(3);
        Assertions.assertThat(state.retainedResults()).isEqualTo(2);
        Assertions.assertThat(state.discardedResults()).isEqualTo(1);
        Assertions.assertThat(state.filteredResults()).extracting(TestResultSnapshot::id).containsExactly("2", "3");
    }

    @Test
    void shouldKeepTheSameSelectionWhenAnOlderResultIsDiscarded() {
        CatsTuiState state = new CatsTuiState(3);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "success", 200, 10)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("2", "warning", 400, 20)));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("3", "error", 500, 30)));
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));

        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("4", "success", 201, 40)));

        Assertions.assertThat(state.selectedTest().id()).isEqualTo("2");
        Assertions.assertThat(state.selectedIndex()).isZero();
    }

    @Test
    void shouldSanitizeControlCharactersOutsideTheDetailView() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.PathStarted(NOW, "/pets\u001b[2J\nnext"));
        state.accept(new CatsExecutionEvent.FuzzerStarted(NOW, "fuzzer\u0007", "/pets", "G\tET"));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "success-error", 200, 10)));

        Assertions.assertThat(state.currentPath()).doesNotContain("\u001b", "\n");
        Assertions.assertThat(state.currentFuzzer()).doesNotContain("\u0007", "\t");
        Assertions.assertThat(state.errors()).isZero();
        Assertions.assertThat(state.success()).isZero();
    }

    @Test
    void shouldDrainQueuedEventsAndRejectAnInvalidRetentionLimit() {
        Assertions.assertThatThrownBy(() -> new CatsTuiState(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");

        ConcurrentLinkedQueue<CatsExecutionEvent> events = new ConcurrentLinkedQueue<>();
        events.offer(new CatsExecutionEvent.SessionStarted(NOW, "cats", "1", "today", "test"));
        events.offer(new CatsExecutionEvent.FuzzerCompleted(NOW, "fuzzer", "/pets", "GET"));
        events.offer(new CatsExecutionEvent.PathCompleted(NOW, "/pets"));
        CatsTuiState state = new CatsTuiState();

        state.drain(events);

        Assertions.assertThat(events).isEmpty();
        Assertions.assertThat(state.status()).isEqualTo("Loading configuration");
        Assertions.assertThat(state.pathProgressLabel()).isEqualTo("1 / ? paths");
        Assertions.assertThat(state.categorySummary()).isEqualTo("No completed tests yet");
        Assertions.assertThat(state.responseCodeSummary()).isEqualTo("-");
        Assertions.assertThat(state.elapsed()).isNotBlank();
    }

    @Test
    void shouldTrackReportDirectoryCleanupStatusAndRestorePreviousPhase() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.SessionStarted(NOW, "cats", "1", "today", "test"));

        state.accept(new CatsExecutionEvent.ReportCleanupProgress(NOW, "cats-report", 0L, false));
        Assertions.assertThat(state.status()).isEqualTo("Cleaning cats-report");

        state.accept(new CatsExecutionEvent.ReportCleanupProgress(NOW, "cats-report", 12_500L, false));
        Assertions.assertThat(state.status()).isEqualTo("Cleaning cats-report (12,500 files)");

        state.accept(new CatsExecutionEvent.ReportCleanupProgress(NOW, "cats-report", 50_000L, true));
        Assertions.assertThat(state.status()).isEqualTo("Loading configuration");

        state.accept(new CatsExecutionEvent.ConfigurationLoaded(NOW,
                new RunConfigurationSnapshot("1", "openapi.yml", "http://localhost", List.of("GET"), 1, 1, 1, 1)));
        state.accept(new CatsExecutionEvent.ReportCleanupProgress(NOW, "cats-report", 100L, false));
        Assertions.assertThat(state.status()).isEqualTo("Cleaning cats-report (100 files)");

        state.accept(new CatsExecutionEvent.ReportCleanupProgress(NOW, "cats-report", 100L, true));
        Assertions.assertThat(state.status()).isEqualTo("Fuzzing");
    }

    @Test
    void shouldHandleAllNavigationDirectionsAndBoundaries() {
        CatsTuiState state = new CatsTuiState();
        state.updateViewport(80, 24);
        for (int index = 0; index < 20; index++) {
            state.accept(new CatsExecutionEvent.TestCompleted(NOW,
                    test("id-" + index, "error", 500, index + 1, "fuzzer-" + index,
                            "/path-" + index, "issue-" + index, "scenario")));
        }

        state.handleKey(KeyEvent.ofChar('4'));
        navigateAggregate(state);
        state.handleKey(KeyEvent.ofKey(KeyCode.LEFT));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.OVERVIEW);

        state.handleKey(KeyEvent.ofChar('5'));
        navigateAggregate(state);
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.OVERVIEW);

        state.handleKey(KeyEvent.ofChar('6'));
        navigateAggregate(state);
        state.handleKey(KeyEvent.ofKey(KeyCode.LEFT));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.OVERVIEW);

        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.UP));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_UP));
        state.handleKey(KeyEvent.ofChar('j'));
        state.handleKey(KeyEvent.ofChar('k'));
        state.handleKey(KeyEvent.ofChar('3'));
        state.handleKey(KeyEvent.ofKey(KeyCode.LEFT));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.OVERVIEW);
    }

    @Test
    void shouldScrollDetailsAndKeepOffsetsInsideTheViewport() {
        CatsTuiState state = new CatsTuiState();
        state.updateViewport(20, 8);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, test("1", "error", 500, 90)));
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));

        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        Assertions.assertThat(state.detailOffset()).isPositive();
        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        state.handleKey(KeyEvent.ofChar('j'));
        state.handleKey(KeyEvent.ofKey(KeyCode.UP));
        state.handleKey(KeyEvent.ofChar('k'));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_UP));
        state.updateViewport(200, 200);
        Assertions.assertThat(state.detailOffset()).isZero();

        state.handleKey(KeyEvent.ofKey(KeyCode.LEFT));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
    }

    @Test
    void shouldBoundSearchAndRenderNullOrBlankDetailValuesSafely() {
        CatsTuiState state = new CatsTuiState();
        TestResultSnapshot sparse = new TestResultSnapshot(null, null, "x".repeat(9) + "😺" + "y".repeat(30),
                null, null, null, null, null, null, null, null, null, null, false,
                new TestResultSnapshot.RequestSnapshot(null, null, null, null,
                        List.of(new TestResultSnapshot.HeaderSnapshot(null, null))),
                new TestResultSnapshot.ResponseSnapshot(0, null, 0, 0, -1, false, 0, 0,
                        null, " ", List.of(new TestResultSnapshot.HeaderSnapshot(null, null))), null);
        state.updateViewport(20, 24);
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, sparse));
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofChar('/'));
        state.handleKey(KeyEvent.ofKey(KeyCode.BACKSPACE));
        for (int index = 0; index < 121; index++) {
            state.handleKey(KeyEvent.ofChar('x'));
        }
        Assertions.assertThat(state.searchQuery()).hasSize(120);
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        state.updateViewport(20, 200);

        Assertions.assertThat(state.visibleDetailLines()).isNotEmpty()
                .anyMatch(line -> line.contains("<empty>"));
        Assertions.assertThat(state.visibleDetailLines().subList(0, 3))
                .allMatch(line -> line.length() <= 20);
        Assertions.assertThat(CatsTuiView.render(state)).isNotNull();
        Assertions.assertThat(CatsTuiState.singleLine(null)).isEmpty();

        CatsTuiState running = new CatsTuiState();
        running.handleKey(KeyEvent.ofChar('Q'));
        Assertions.assertThat(running.status()).isEqualTo("Cancellation requested");
        running.accept(new CatsExecutionEvent.SessionEnded(NOW, new ExecutionSummary(0, 0, 0, 0, 0,
                0, 0, 0, Map.of(), Map.of(), true, "done", RunOutcome.completed())));
        running.handleKey(KeyEvent.ofChar('q'));
        Assertions.assertThat(running.status()).isEqualTo("Finished");
    }

    @Test
    void shouldTrackWaveProgressAndDrillDownFromFuzzerTable() {
        CatsTuiState state = ordersWaveState();

        Assertions.assertThat(state.currentPath()).isEqualTo("/orders");
        Assertions.assertThat(state.pathProgressLabel()).isEqualTo("0 / 4 paths • Wave 2/4 (Coverage)");
        Assertions.assertThat(state.pathProgress()).isEqualTo(0.25);

        state.accept(new CatsExecutionEvent.TestCompleted(NOW, removeFieldsServerCrash()));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, removeFieldsUndocumentedCode()));
        Assertions.assertThat(state.topFailingPaths()).isEqualTo("/orders (1)");

        // Add a second fuzzer and verify j/Down moves selection to the second fuzzer on a tall viewport
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, happyPathSuccess()));
        state.updateViewport(120, 40);
        state.handleKey(KeyEvent.ofChar('j'));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
        Assertions.assertThat(state.resultsContext()).isEqualTo("Fuzzer: HappyPath");
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        state.handleKey(KeyEvent.ofChar('k'));

        // Press Enter on OVERVIEW first fuzzer row to drill down into RemoveFields fuzzer results
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
        Assertions.assertThat(state.resultsContext()).isEqualTo("Fuzzer: RemoveFields");
        Assertions.assertThat(state.filteredResults()).hasSize(2);
    }

    @Test
    void shouldNavigateNextPreviousCopyCurlAndToggleHelpInDetailView() {
        CatsTuiState state = ordersResultsState();
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.resultsContext()).isEqualTo("Fuzzer: RemoveFields");

        // Open Detail view on Test 1, check curl/mutation/correlation lines, then press 'n' and 'p'
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.DETAIL);
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("Test 1");
        Assertions.assertThat(state.visibleDetailLines())
                .anyMatch(line -> line.contains("Mutation Targets: body:a"))
                .anyMatch(line -> line.contains("Resource Correlations:"))
                .anyMatch(line -> line.contains("cURL Command:"));

        state.handleKey(KeyEvent.ofChar('n'));
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("Test 2");
        state.handleKey(KeyEvent.ofChar('p'));
        Assertions.assertThat(state.selectedTest().id()).isEqualTo("Test 1");
        state.handleKey(KeyEvent.ofChar('c'));
        Assertions.assertThat(state.lastCopiedCurl()).isEqualTo("curl -X POST http://localhost/orders");
        Assertions.assertThat(state.copyFeedbackMessage()).contains("Test 1");

        state.handleKey(KeyEvent.ofChar('?'));
        Assertions.assertThat(state.helpVisible()).isTrue();
        Assertions.assertThat(CatsTuiView.render(state)).isNotNull();
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.helpVisible()).isFalse();

        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.RESULTS);
        state.handleKey(KeyEvent.ofKey(KeyCode.ESCAPE));
        Assertions.assertThat(state.screen()).isEqualTo(CatsTuiState.Screen.OVERVIEW);

        // Copy curl from RESULTS and SLOWEST screens
        state.handleKey(KeyEvent.ofChar('6'));
        state.handleKey(KeyEvent.ofChar('c'));
        Assertions.assertThat(state.copyFeedbackMessage()).isNotBlank();

        // Cover 'k' / UP in RESULTS screen, unhandled keys across screens, and live test arrival while on DETAIL screen
        state.handleKey(KeyEvent.ofChar('2'));
        state.handleKey(KeyEvent.ofChar('a'));
        state.handleKey(KeyEvent.ofChar('j'));
        state.handleKey(KeyEvent.ofChar('k'));
        state.handleKey(KeyEvent.ofChar('x'));
        state.handleKey(KeyEvent.ofKey(KeyCode.ENTER));
        state.handleKey(KeyEvent.ofChar('x'));
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, happyPathSuccess()));
        state.handleKey(KeyEvent.ofChar(']'));
        state.handleKey(KeyEvent.ofChar('['));
        state.handleKey(KeyEvent.ofChar('4'));
        state.handleKey(KeyEvent.ofChar('x'));
        state.handleKey(KeyEvent.ofChar('5'));
        state.handleKey(KeyEvent.ofChar('x'));
        state.handleKey(KeyEvent.ofChar('6'));
        state.handleKey(KeyEvent.ofChar('x'));
        state.handleKey(KeyEvent.ofChar('1'));
        state.handleKey(KeyEvent.ofChar('x'));
    }

    @Test
    void shouldReportCopyFeedbackWhenNoTestOrCurlIsAvailable() {
        CatsTuiState emptyState = new CatsTuiState();
        emptyState.handleKey(KeyEvent.ofChar('2'));
        emptyState.handleKey(KeyEvent.ofChar('c'));
        Assertions.assertThat(emptyState.copyFeedbackMessage()).contains("No test selected");

        TestResultSnapshot noCurl = new TestResultSnapshot("T-no-curl", "tr", "sc", "2XX", "error",
                "reason", "det", "ignored warning", "Fuzzer", "/p", "/p", "/p", "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("GET", "/p", "now", "{}", List.of()),
                new TestResultSnapshot.ResponseSnapshot(500, "GET", 5, 10, 100, true, 1, 1, "application/json", "{}", List.of()),
                "", "", List.of(), List.of());
        emptyState.accept(new CatsExecutionEvent.TestCompleted(NOW, noCurl));
        emptyState.handleKey(KeyEvent.ofChar('c'));
        Assertions.assertThat(emptyState.copyFeedbackMessage()).contains("No cURL command available");
        Assertions.assertThat(CatsTuiDetailFormatter.format(noCurl, 80))
                .anyMatch(line -> line.contains("Warning: ignored warning"))
                .anyMatch(line -> line.contains("Declared Content Length: 100 bytes"));
        Assertions.assertThat(CatsTuiDetailFormatter.format(null, 80)).containsExactly("No test selected");
    }

    @Test
    void shouldPointToReplayWhenTheRequestBodyIsTooLargeForCurl() {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 7");
        testCase.setResult("error");
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/files").payload("{}").headers(List.of())
                .encodedBody(Base64.getEncoder().encodeToString(new byte[2 * 1024 * 1024])).build());
        TestResultSnapshot upload = TestResultSnapshot.from(testCase, new ReportingArguments());
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.TestCompleted(NOW, upload));
        state.handleKey(KeyEvent.ofChar('2'));

        state.handleKey(KeyEvent.ofChar('c'));

        Assertions.assertThat(state.lastCopiedCurl()).isEqualTo("cats replay Test7 --curl");
        Assertions.assertThat(state.copyFeedbackMessage()).contains("replay command for Test 7").doesNotContain("cURL");
        Assertions.assertThat(CatsTuiDetailFormatter.format(upload, 120)).hasSizeLessThan(100)
                .contains("The request body is 2.0 MB, too large to show here. It is stored in Test7.json.",
                        "Get the full command: cats replay Test7 --curl");
    }

    private static CatsTuiState ordersWaveState() {
        CatsTuiState state = new CatsTuiState();
        state.accept(new CatsExecutionEvent.ConfigurationLoaded(NOW,
                new RunConfigurationSnapshot("1", "openapi.yml", "http://localhost", List.of("GET", "POST"),
                        2, 10, 4, 4)));
        state.accept(new CatsExecutionEvent.WaveStarted(NOW, 2, 4, "Coverage"));
        state.accept(new CatsExecutionEvent.FuzzerStarted(NOW, "RemoveFields", "/orders", "POST"));
        return state;
    }

    private static CatsTuiState ordersResultsState() {
        CatsTuiState state = ordersWaveState();
        List.of(removeFieldsServerCrash(), removeFieldsUndocumentedCode(), happyPathSuccess())
                .forEach(result -> state.accept(new CatsExecutionEvent.TestCompleted(NOW, result)));
        state.updateViewport(120, 40);
        return state;
    }

    private static TestResultSnapshot removeFieldsServerCrash() {
        return new TestResultSnapshot("Test 1", "trace-1", "scenario 1", "2XX", "error",
                "Server crash", "detail 1", "", "RemoveFields", "/orders", "/orders", "/orders",
                "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("POST", "http://localhost/orders", "now", "{\"a\":1}", List.of()),
                new TestResultSnapshot.ResponseSnapshot(500, "POST", 15, 2, 2, false, 1, 1, "application/json", "{}", List.of()),
                "cats replay Test1", "curl -X POST http://localhost/orders",
                List.of("body:a"), List.of("path:orderId <- POST /orders (response.body.$.id)"));
    }

    private static TestResultSnapshot removeFieldsUndocumentedCode() {
        return new TestResultSnapshot("Test 2", "trace-2", "scenario 2", "4XX", "warning",
                "Undocumented code", "detail 2", "", "RemoveFields", "/orders", "/orders", "/orders",
                "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("POST", "http://localhost/orders", "now", "{\"b\":2}", List.of()),
                new TestResultSnapshot.ResponseSnapshot(422, "POST", 25, 2, 2, false, 1, 1, "application/json", "{}", List.of()),
                "cats replay Test2", "curl -X POST http://localhost/orders -d '{}'",
                List.of(), List.of());
    }

    private static TestResultSnapshot happyPathSuccess() {
        return new TestResultSnapshot("Test 3", "trace-3", "scenario 3", "2XX", "success",
                "OK", "detail 3", "", "HappyPath", "/orders", "/orders", "/orders",
                "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("GET", "http://localhost/orders", "now", "", List.of()),
                new TestResultSnapshot.ResponseSnapshot(200, "GET", 10, 2, 2, false, 1, 1, "application/json", "{}", List.of()),
                "cats replay Test3", "curl -X GET http://localhost/orders", List.of(), List.of());
    }

    private static void navigateAggregate(CatsTuiState state) {
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.PAGE_UP));
        state.handleKey(KeyEvent.ofKey(KeyCode.DOWN));
        state.handleKey(KeyEvent.ofKey(KeyCode.UP));
        state.handleKey(KeyEvent.ofChar('j'));
        state.handleKey(KeyEvent.ofChar('k'));
    }

    private static TestResultSnapshot test(String result) {
        return test("1", result, 200, 10);
    }

    private static TestResultSnapshot test(String id, String result, int responseCode, long responseTime) {
        return test(id, result, responseCode, responseTime, "fuzzer");
    }

    private static TestResultSnapshot test(String id, String result, int responseCode, long responseTime, String fuzzer) {
        return test(id, result, responseCode, responseTime, fuzzer, "/pets", "reason",
                "scenario\u001b" + "x".repeat(100));
    }

    private static TestResultSnapshot test(String id, String result, int responseCode, long responseTime,
                                           String fuzzer, String path, String reason, String scenario) {
        return new TestResultSnapshot(id, "trace", scenario, "expected", result, reason, "details", "",
                fuzzer, path, path, path, "http://localhost", true,
                new TestResultSnapshot.RequestSnapshot("GET", path, "now", "", List.of()),
                new TestResultSnapshot.ResponseSnapshot(responseCode, "GET", responseTime, 0, -1, false, 0, 0,
                        "application/json", "{}", List.of()),
                "cats replay");
    }
}
