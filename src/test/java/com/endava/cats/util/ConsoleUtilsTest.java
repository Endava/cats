package com.endava.cats.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;


@QuarkusTest
class ConsoleUtilsTest {
    private int originalWidth;

    @BeforeEach
    void rememberWidth() {
        originalWidth = ConsoleUtils.getTerminalWidth();
    }

    @AfterEach
    void restoreWidth() {
        ReflectionTestUtils.setField(ConsoleUtils.class, "pendingWidthSource", null);
        ReflectionTestUtils.setField(ConsoleUtils.class, "terminalWidth", originalWidth);
    }

    @Test
    void shouldDetectTheRegisteredWidthLazilyAndOnlyOnce() {
        CommandLine.Model.UsageMessageSpec usage = Mockito.mock(CommandLine.Model.UsageMessageSpec.class);
        Mockito.when(usage.width()).thenReturn(132);

        ConsoleUtils.registerTerminalWidthSource(spec(usage));

        Mockito.verify(usage, Mockito.never()).width();
        Assertions.assertThat(ConsoleUtils.getTerminalWidth()).isEqualTo(132);
        Assertions.assertThat(ConsoleUtils.getTerminalWidth()).isEqualTo(132);
        Mockito.verify(usage, Mockito.times(1)).width();
    }

    @Test
    void shouldLetEagerInitializationDiscardAPendingLazyDetection() {
        CommandLine.Model.UsageMessageSpec lazy = Mockito.mock(CommandLine.Model.UsageMessageSpec.class);
        CommandLine.Model.UsageMessageSpec eager = Mockito.mock(CommandLine.Model.UsageMessageSpec.class);
        Mockito.when(eager.width()).thenReturn(100);
        ConsoleUtils.registerTerminalWidthSource(spec(lazy));

        ConsoleUtils.initTerminalWidth(spec(eager));

        Assertions.assertThat(ConsoleUtils.getTerminalWidth()).isEqualTo(100);
        Mockito.verify(lazy, Mockito.never()).width();
    }

    @Test
    void shouldFallBackToDefaultWidthWhenDetectionFails() {
        CommandLine.Model.UsageMessageSpec failing = Mockito.mock(CommandLine.Model.UsageMessageSpec.class);
        Mockito.when(failing.width()).thenThrow(new IllegalStateException("no terminal"));

        ConsoleUtils.registerTerminalWidthSource(spec(failing));

        Assertions.assertThat(ConsoleUtils.getTerminalWidth()).isEqualTo(80);
    }

    private static CommandLine.Model.CommandSpec spec(CommandLine.Model.UsageMessageSpec usage) {
        CommandLine.Model.CommandSpec spec = Mockito.mock(CommandLine.Model.CommandSpec.class);
        Mockito.when(spec.usageMessage()).thenReturn(usage);
        return spec;
    }
}
