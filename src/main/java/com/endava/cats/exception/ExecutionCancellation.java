package com.endava.cats.exception;

/**
 * Coordinates cancellation with the worker's report writes and tracks its current blocking operation.
 * Each invocation binds its own instance to the execution thread.
 */
public final class ExecutionCancellation {
    private static final ScopedValue<ExecutionCancellation> CURRENT = ScopedValue.newInstance();

    private Thread worker;
    private volatile boolean requested;
    private boolean writingReport;
    private boolean finished;
    private Runnable abort;

    /** Runs the command with this cancellation state bound to the current thread. */
    public void run(Runnable command) {
        bindWorker();
        ScopedValue.where(CURRENT, this).run(command);
    }

    private synchronized void bindWorker() {
        worker = Thread.currentThread();
        if (requested) {
            worker.interrupt();
        }
    }

    /** Requests cancellation and wakes the worker unless it is writing reports. */
    public boolean request() {
        Runnable operation;
        synchronized (this) {
            if (finished || requested) {
                return false;
            }
            requested = true;
            if (worker != null && !writingReport) {
                worker.interrupt();
            }
            operation = abort;
        }
        abortOperation(operation);
        return true;
    }

    private static void abortOperation(Runnable operation) {
        if (operation != null) {
            try {
                operation.run();
            } catch (RuntimeException _) {
                // The worker still observes cancellation at its next checkpoint.
            }
        }
    }

    /** Whether the current execution has been cancelled, even if a library consumed its interrupt. */
    public static boolean isRequested() {
        return Thread.currentThread().isInterrupted() || (CURRENT.isBound() && CURRENT.get().requested);
    }

    /**
     * Registers an abort action before starting blocking work. A raced cancellation aborts the
     * operation before the worker enters it. The caller clears the action when the work completes.
     */
    public static void onCancel(Runnable abort) {
        if (CURRENT.isBound()) {
            CURRENT.get().register(abort);
        }
    }

    private void register(Runnable operation) {
        synchronized (this) {
            if (!requested) {
                abort = operation;
                return;
            }
        }
        abortOperation(operation);
        CatsExecutionCancelledException.check();
    }

    /** Releases the abort action after the response body or process output has been consumed. */
    public static void clearAbortAction() {
        if (CURRENT.isBound()) {
            CURRENT.get().clearAbort();
        }
    }

    private synchronized void clearAbort() {
        abort = null;
    }

    /** Writes a completed test without exposing its files to an asynchronous CLI interrupt. */
    public static void writeReport(Runnable write) {
        ExecutionCancellation cancellation = CURRENT.isBound() ? CURRENT.get() : null;
        boolean interrupted = cancellation == null ? Thread.interrupted() : cancellation.beginReport();
        try {
            write.run();
        } finally {
            if (cancellation != null) {
                cancellation.endReport();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private synchronized boolean beginReport() {
        writingReport = true;
        return Thread.interrupted();
    }

    private synchronized void endReport() {
        writingReport = false;
    }

    /** Freezes the execution outcome before summary generation and clears the worker interrupt. */
    public static boolean finish() {
        return CURRENT.isBound() ? CURRENT.get().finishExecution() : Thread.interrupted();
    }

    private synchronized boolean finishExecution() {
        finished = true;
        return Thread.interrupted() || requested;
    }
}
