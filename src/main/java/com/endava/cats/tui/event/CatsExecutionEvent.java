package com.endava.cats.tui.event;

import com.endava.cats.tui.model.RunConfigurationSnapshot;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.tui.model.TestResultSnapshot;

import java.time.Instant;

/**
 * Events emitted by the CATS execution engine for presentation layers such as the TUI.
 */
public sealed interface CatsExecutionEvent {
    /**
     * The time at which the event was created.
     *
     * @return event creation time
     */
    Instant occurredAt();

    /**
     * Signals that a CATS execution session has started.
     */
    record SessionStarted(Instant occurredAt, String applicationName, String applicationVersion,
                          String buildTime, String platform) implements CatsExecutionEvent {
    }

    /**
     * Signals progress while an existing report output directory is being cleaned.
     */
    record ReportCleanupProgress(Instant occurredAt, String folder, long removedFiles, boolean finished)
            implements CatsExecutionEvent {
    }

    /**
     * Signals that the effective run configuration is available.
     */
    record ConfigurationLoaded(Instant occurredAt,
                               RunConfigurationSnapshot configuration) implements CatsExecutionEvent {
    }

    /**
     * Signals that CATS started processing an OpenAPI path.
     */
    record PathStarted(Instant occurredAt, String path) implements CatsExecutionEvent {
    }

    /**
     * Signals that CATS finished processing an OpenAPI path.
     */
    record PathCompleted(Instant occurredAt, String path) implements CatsExecutionEvent {
    }

    /**
     * Signals that CATS started a breadth-first fuzzing wave across paths.
     */
    record WaveStarted(Instant occurredAt, int waveIndex, int totalWaves,
                       String waveName) implements CatsExecutionEvent {
    }

    /**
     * Signals that a fuzzer started for a path and HTTP method.
     */
    record FuzzerStarted(Instant occurredAt, String fuzzer, String path,
                         String httpMethod) implements CatsExecutionEvent {
    }

    /**
     * Signals that a fuzzer finished for a path and HTTP method.
     */
    record FuzzerCompleted(Instant occurredAt, String fuzzer, String path,
                           String httpMethod) implements CatsExecutionEvent {
    }

    /**
     * Signals that an HTTP request is about to be handed to the HTTP client.
     */
    record RequestAttempted(Instant occurredAt) implements CatsExecutionEvent {
    }

    /**
     * Signals that an HTTP request was throttled (HTTP 429 or 503 with Retry-After) and exposes the wait duration
     * and updated effective request rate.
     */
    record Throttled(Instant occurredAt, long waitMs, int effectiveRpm) implements CatsExecutionEvent {
    }

    /**
     * Signals that a single test case has completed.
     */
    record TestCompleted(Instant occurredAt, TestResultSnapshot test) implements CatsExecutionEvent {
    }

    /**
     * Signals that the complete execution and report generation lifecycle has ended.
     * The summary outcome distinguishes normal completion, limits, cancellation, and failure.
     */
    record SessionEnded(Instant occurredAt, ExecutionSummary summary) implements CatsExecutionEvent {
    }

    /**
     * Signals that the terminal worker failed before CATS could produce a final execution summary.
     */
    record TerminalFailed(Instant occurredAt, String message) implements CatsExecutionEvent {
    }
}
