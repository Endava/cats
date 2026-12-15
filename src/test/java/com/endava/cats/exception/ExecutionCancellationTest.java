package com.endava.cats.exception;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

@QuarkusTest
class ExecutionCancellationTest {
    @Test
    void shouldAbortAnOperationRegisteredAfterCancellationWithoutHoldingTheMonitor() {
        ExecutionCancellation cancellation = new ExecutionCancellation();
        AtomicBoolean aborted = new AtomicBoolean();
        cancellation.run(() -> {
            Assertions.assertThat(cancellation.request()).isTrue();
            Assertions.assertThat(Thread.interrupted()).isTrue();
            Assertions.assertThatThrownBy(() -> ExecutionCancellation.onCancel(() -> {
                Assertions.assertThat(Thread.holdsLock(cancellation)).isFalse();
                aborted.set(true);
            })).isInstanceOf(CatsExecutionCancelledException.class);
            Assertions.assertThat(aborted).isTrue();
        });
    }
}
