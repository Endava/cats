package com.endava.cats.command;

import com.endava.cats.exception.ExecutionCancellation;
import sun.misc.Signal;
import sun.misc.SignalHandler;

import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Owns the CLI's SIGINT and SIGTERM handlers for one execution, including report finalization. */
final class ExecutionInterruptGuard implements AutoCloseable {
    static final String INTERRUPT_NOTICE = "Interrupted (Ctrl+C). Writing reports. Press Ctrl+C again to exit immediately.";
    static final String TERMINATION_NOTICE = "Terminated (SIGTERM). Writing reports. Press Ctrl+C to exit immediately.";
    private static final String INTERRUPT = "INT";
    private static final String TERMINATE = "TERM";

    @FunctionalInterface
    interface SignalRegistrar {
        SignalHandler handle(Signal signal, SignalHandler handler);
    }

    private final SignalRegistrar registrar;
    private final ExecutionCancellation cancellation;
    private final PrintStream noticeStream;
    private final Runnable forceExit;
    private final Map<Signal, SignalHandler> previousHandlers = new LinkedHashMap<>();
    private boolean cancelling;
    private boolean closed;

    ExecutionInterruptGuard(SignalRegistrar registrar, ExecutionCancellation cancellation, PrintStream noticeStream, Runnable forceExit) {
        this.registrar = registrar;
        this.cancellation = cancellation;
        this.noticeStream = noticeStream;
        this.forceExit = forceExit;
        install(INTERRUPT);
        install(TERMINATE);
    }

    static void run(Runnable command, boolean suppressConsoleNotice) {
        ExecutionCancellation cancellation = new ExecutionCancellation();
        PrintStream notice = suppressConsoleNotice ? null : System.err;
        try (var _ = new ExecutionInterruptGuard(Signal::handle, cancellation,
                notice, () -> Runtime.getRuntime().halt(CatsExitCode.CANCELLED))) {
            cancellation.run(command);
        }
    }

    private synchronized void install(String name) {
        try {
            Signal signal = new Signal(name);
            SignalHandler previous = registrar.handle(signal, this::onSignal);
            if (previous == SignalHandler.SIG_IGN) {
                registrar.handle(signal, previous);
            } else {
                previousHandlers.put(signal, previous);
            }
        } catch (IllegalArgumentException | UnsupportedOperationException | LinkageError _) {
            // The runtime owns the signal or does not provide signal handling.
        }
    }

    private void onSignal(Signal received) {
        boolean terminate = TERMINATE.equals(received.getName());
        synchronized (this) {
            if (!previousHandlers.containsKey(received)) {
                return;
            }
            if (cancelling || closed) {
                exitUnlessWritingReports(terminate);
                return;
            }
            cancelling = true;
        }
        cancellation.request();
        if (noticeStream != null) {
            noticeStream.println(System.lineSeparator() + (terminate ? TERMINATION_NOTICE : INTERRUPT_NOTICE));
        }
    }

    /** CI systems follow up with SIGTERM while reports are still being written, so only the user can force the exit. */
    private void exitUnlessWritingReports(boolean terminate) {
        if (closed || !terminate) {
            forceExit.run();
        }
    }

    @Override
    public void close() {
        if (!restoreHandlers() && noticeStream != null) {
            noticeStream.println("Could not restore the previous Ctrl+C handler. Ctrl+C will exit immediately.");
        }
    }

    private synchronized boolean restoreHandlers() {
        List.copyOf(previousHandlers.keySet()).reversed().forEach(this::restore);
        closed = true;
        return previousHandlers.isEmpty();
    }

    private void restore(Signal signal) {
        SignalHandler previous = previousHandlers.get(signal);
        if (previous == null) {
            return;
        }
        try {
            registrar.handle(signal, previous);
            previousHandlers.remove(signal);
        } catch (IllegalArgumentException | UnsupportedOperationException | LinkageError _) {
            // The installed handler remains available to process the next signal.
        }
    }
}
