package com.endava.cats.command;

import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.ExecutionCancellation;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sun.misc.Signal;
import sun.misc.SignalHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@QuarkusTest
class ExecutionInterruptGuardTest {
    @Test
    void shouldCancelOnFirstSignalForceExitOnSecondAndRestorePreviousHandlerOnClose() {
        SignalHandler previous = _ -> { };
        AtomicReference<SignalHandler> active = new AtomicReference<>(previous);
        AtomicBoolean forceExit = new AtomicBoolean();
        ExecutionCancellation cancellation = new ExecutionCancellation();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream notice = new PrintStream(output, true, StandardCharsets.UTF_8);
        notice.print("Progress");

        try (var _ = new ExecutionInterruptGuard(
                (_, handler) -> active.getAndSet(handler), cancellation,
                notice, () -> forceExit.set(true))) {
            cancellation.run(() -> {
                active.get().handle(new Signal("INT"));
                Assertions.assertThat(Thread.interrupted()).isTrue();
                Assertions.assertThatThrownBy(CatsExecutionCancelledException::check)
                        .isInstanceOf(CatsExecutionCancelledException.class);
                Assertions.assertThat(ExecutionCancellation.finish()).isTrue();
            });
            Assertions.assertThat(forceExit).isFalse();
            Assertions.assertThat(output.toString(StandardCharsets.UTF_8))
                    .contains("Progress" + System.lineSeparator() + ExecutionInterruptGuard.INTERRUPT_NOTICE);
            active.get().handle(new Signal("INT"));
            Assertions.assertThat(forceExit).isTrue();
        } finally {
            Thread.interrupted();
        }
        Assertions.assertThat(active.get()).isSameAs(previous);
        Assertions.assertThat(ExecutionCancellation.isRequested()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"INT", "TERM"})
    void shouldCancelOnTheFirstSignalAndForceExitOnlyOnALaterCtrlC(String first) {
        Map<String, SignalHandler> active = new HashMap<>(Map.of("INT", SignalHandler.SIG_DFL, "TERM", SignalHandler.SIG_DFL));
        AtomicInteger forcedExits = new AtomicInteger();
        ExecutionCancellation cancellation = new ExecutionCancellation();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        try (var _ = new ExecutionInterruptGuard((signal, handler) -> active.put(signal.getName(), handler), cancellation,
                new PrintStream(output, true, StandardCharsets.UTF_8), forcedExits::incrementAndGet)) {
            cancellation.run(() -> {
                active.get(first).handle(new Signal(first));
                Assertions.assertThat(ExecutionCancellation.finish()).isTrue();
            });
            active.get("TERM").handle(new Signal("TERM"));
            active.get("TERM").handle(new Signal("TERM"));
            Assertions.assertThat(forcedExits).hasValue(0);

            active.get("INT").handle(new Signal("INT"));
            Assertions.assertThat(forcedExits).hasValue(1);
        } finally {
            Thread.interrupted();
        }

        Assertions.assertThat(active).containsOnly(Map.entry("INT", SignalHandler.SIG_DFL), Map.entry("TERM", SignalHandler.SIG_DFL));
        Assertions.assertThat(output.toString(StandardCharsets.UTF_8)).containsOnlyOnce("Writing reports")
                .contains("INT".equals(first) ? ExecutionInterruptGuard.INTERRUPT_NOTICE : ExecutionInterruptGuard.TERMINATION_NOTICE);
    }

    @Test
    void shouldStillHandleCtrlCWhenSigtermIsNotSupported() {
        AtomicReference<SignalHandler> active = new AtomicReference<>(SignalHandler.SIG_DFL);
        ExecutionCancellation cancellation = new ExecutionCancellation();
        ExecutionInterruptGuard.SignalRegistrar registrar = (signal, handler) -> {
            if ("TERM".equals(signal.getName())) {
                throw new IllegalArgumentException("Signal already used by VM");
            }
            return active.getAndSet(handler);
        };

        try (var _ = new ExecutionInterruptGuard(registrar, cancellation, null, () -> { })) {
            cancellation.run(() -> {
                active.get().handle(new Signal("INT"));
                Assertions.assertThat(ExecutionCancellation.finish()).isTrue();
            });
        } finally {
            Thread.interrupted();
        }
        Assertions.assertThat(active.get()).isSameAs(SignalHandler.SIG_DFL);
    }

    @Test
    void shouldExitOnAnySignalReceivedAfterCloseWhenHandlersCannotBeRestored() {
        Map<String, SignalHandler> active = new HashMap<>();
        AtomicInteger forcedExits = new AtomicInteger();
        try (var _ = new ExecutionInterruptGuard((signal, handler) -> active.put(signal.getName(), handler), new ExecutionCancellation(),
                null, forcedExits::incrementAndGet)) {
            Assertions.assertThat(forcedExits).hasValue(0);
        }

        active.get("TERM").handle(new Signal("TERM"));

        Assertions.assertThat(forcedExits).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldKeepForceExitAvailableWhenRestorationIsUnavailable(boolean hasPreviousHandler) {
        AtomicReference<SignalHandler> active = new AtomicReference<>(hasPreviousHandler ? SignalHandler.SIG_DFL : null);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicBoolean forceExit = new AtomicBoolean();
        ExecutionInterruptGuard.SignalRegistrar registrar = (_, handler) -> {
            if (handler == SignalHandler.SIG_DFL) {
                throw new UnsupportedOperationException("Cannot restore SIGINT handler");
            }
            return active.getAndSet(handler);
        };
        try (var _ = new ExecutionInterruptGuard(registrar, new ExecutionCancellation(),
                new PrintStream(output, true, StandardCharsets.UTF_8), () -> forceExit.set(true))) {
            Assertions.assertThat(forceExit).isFalse();
        }
        Assertions.assertThat(output.toString(StandardCharsets.UTF_8)).contains("Could not restore the previous Ctrl+C handler");
        active.get().handle(new Signal("INT"));
        Assertions.assertThat(forceExit).isTrue();
    }

    @Test
    void shouldFinishAReportWriteWhenSignalArrivesDuringTheWrite(@TempDir Path tempDir) throws IOException {
        ExecutionCancellation cancellation = new ExecutionCancellation();
        AtomicReference<SignalHandler> active = new AtomicReference<>(SignalHandler.SIG_DFL);
        Path report = tempDir.resolve("report.json");

        try (var _ = new ExecutionInterruptGuard(
                (_, handler) -> active.getAndSet(handler), cancellation, null, () -> { })) {
            cancellation.run(() -> {
                ExecutionCancellation.writeReport(() -> {
                    active.get().handle(new Signal("INT"));
                    Assertions.assertThat(Thread.currentThread().isInterrupted()).isFalse();
                    try {
                        Files.writeString(report, "{}");
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
                Assertions.assertThat(ExecutionCancellation.finish()).isTrue();
            });
        }
        Assertions.assertThat(Files.readString(report)).isEqualTo("{}");
    }

    @Test
    void shouldLeaveFinalizationUninterruptedWhenFirstSignalArrivesAfterOutcomeIsFrozen() {
        ExecutionCancellation cancellation = new ExecutionCancellation();
        AtomicReference<SignalHandler> active = new AtomicReference<>(SignalHandler.SIG_DFL);
        try (var _ = new ExecutionInterruptGuard(
                (_, handler) -> active.getAndSet(handler), cancellation, null, () -> { })) {
            cancellation.run(() -> {
                Assertions.assertThat(ExecutionCancellation.finish()).isFalse();
                active.get().handle(new Signal("INT"));
                Assertions.assertThat(ExecutionCancellation.isRequested()).isFalse();
            });
        }
    }

    @Test
    void shouldPreserveSigIgnForBackgroundedProcesses() {
        AtomicReference<SignalHandler> active = new AtomicReference<>(SignalHandler.SIG_IGN);
        try (var _ = new ExecutionInterruptGuard(
                (_, handler) -> active.getAndSet(handler), new ExecutionCancellation(), null, () -> { })) {
            Assertions.assertThat(active.get()).isSameAs(SignalHandler.SIG_IGN);
        }
        Assertions.assertThat(active.get()).isSameAs(SignalHandler.SIG_IGN);
    }

    @Test
    void shouldContinueWhenSignalRegistrationIsUnsupported() {
        ExecutionInterruptGuard.SignalRegistrar registrar = (_, _) -> {
            throw new IllegalArgumentException("Signal already used by VM");
        };
        try (var _ = new ExecutionInterruptGuard(registrar, new ExecutionCancellation(), null, () -> { })) {
            Assertions.assertThat(Thread.currentThread().isInterrupted()).isFalse();
        }
    }
}
