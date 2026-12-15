package com.endava.cats.command;

import com.endava.cats.exception.ExecutionCancellation;
import sun.misc.Signal;
import sun.misc.SignalHandler;

import java.io.PrintStream;

/** Owns the CLI's SIGINT handler for one execution, including report finalization. */
final class ExecutionInterruptGuard implements AutoCloseable {
    static final String INTERRUPT_NOTICE = "Interrupted (Ctrl+C). Writing reports. Press Ctrl+C again to exit immediately.";

    @FunctionalInterface
    interface SignalRegistrar {
        SignalHandler handle(Signal signal, SignalHandler handler);
    }

    private final SignalRegistrar registrar;
    private final ExecutionCancellation cancellation;
    private final PrintStream noticeStream;
    private final Runnable forceExit;
    private Signal signal;
    private SignalHandler previous;
    private boolean forceOnNextSignal;

    ExecutionInterruptGuard(SignalRegistrar registrar, ExecutionCancellation cancellation, PrintStream noticeStream, Runnable forceExit) {
        this.registrar = registrar;
        this.cancellation = cancellation;
        this.noticeStream = noticeStream;
        this.forceExit = forceExit;
        install();
    }

    static void run(Runnable command, boolean suppressConsoleNotice) {
        ExecutionCancellation cancellation = new ExecutionCancellation();
        PrintStream notice = suppressConsoleNotice ? null : System.err;
        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(Signal::handle, cancellation,
                notice, () -> Runtime.getRuntime().halt(CatsExitCode.CANCELLED))) {
            cancellation.run(command);
        }
    }

    private synchronized void install() {
        try {
            Signal sigint = new Signal("INT");
            previous = registrar.handle(sigint, this::onInterrupt);
            if (previous == SignalHandler.SIG_IGN) {
                registrar.handle(sigint, previous);
            } else {
                signal = sigint;
            }
        } catch (IllegalArgumentException | UnsupportedOperationException | LinkageError _) {
            // The runtime owns SIGINT or does not provide signal handling.
        }
    }

    private void onInterrupt(Signal ignored) {
        synchronized (this) {
            if (signal == null) {
                return;
            }
            if (forceOnNextSignal) {
                forceExit.run();
                return;
            }
            forceOnNextSignal = true;
        }
        cancellation.request();
        if (noticeStream != null) {
            noticeStream.println(System.lineSeparator() + INTERRUPT_NOTICE);
        }
    }

    @Override
    public void close() {
        if (!restoreHandler() && noticeStream != null) {
            noticeStream.println("Could not restore the previous Ctrl+C handler. Ctrl+C will exit immediately.");
        }
    }

    private synchronized boolean restoreHandler() {
        if (signal == null) {
            return true;
        }
        try {
            if (previous != null) {
                registrar.handle(signal, previous);
                signal = null;
                return true;
            }
        } catch (IllegalArgumentException | UnsupportedOperationException | LinkageError _) {
            // The installed handler remains available to process the next signal.
        }
        forceOnNextSignal = true;
        return false;
    }
}
