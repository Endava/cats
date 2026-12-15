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
import java.util.concurrent.atomic.AtomicBoolean;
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

        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(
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
        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(registrar, new ExecutionCancellation(),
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

        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(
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
        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(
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
        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(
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
        try (ExecutionInterruptGuard _ = new ExecutionInterruptGuard(registrar, new ExecutionCancellation(), null, () -> { })) {
            Assertions.assertThat(Thread.currentThread().isInterrupted()).isFalse();
        }
    }
}
