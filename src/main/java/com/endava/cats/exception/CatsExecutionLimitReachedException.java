package com.endava.cats.exception;

/**
 * Signals that a configured execution limit was reached at a safe test-case boundary.
 */
public final class CatsExecutionLimitReachedException extends RuntimeException {
    private final boolean serverUnavailable;

    /**
     * Creates an exception describing the reached limit.
     *
     * @param message a user-facing description of the reached limit
     */
    public CatsExecutionLimitReachedException(String message) {
        this(message, false);
    }

    /**
     * Creates an exception describing the reached limit, indicating whether the stop was triggered by
     * target unavailability (so post-limit cleanup against the target can be skipped).
     *
     * @param message           a user-facing description of the reached limit
     * @param serverUnavailable {@code true} when execution stopped due to consecutive target unavailability
     */
    public CatsExecutionLimitReachedException(String message, boolean serverUnavailable) {
        super(message, null, false, false);
        this.serverUnavailable = serverUnavailable;
    }

    public boolean isServerUnavailable() {
        return serverUnavailable;
    }
}
