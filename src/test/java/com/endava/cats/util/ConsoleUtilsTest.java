package com.endava.cats.util;

import com.endava.cats.fuzzer.http.HappyPathFuzzer;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;


@QuarkusTest
class ConsoleUtilsTest {
    private int originalWidth;

    @BeforeEach
    void rememberWidth() {
        originalWidth = ConsoleUtils.getTerminalWidth();
    }

    @AfterEach
    void restoreWidth() {
        CommandLine.Model.UsageMessageSpec usage = Mockito.mock(CommandLine.Model.UsageMessageSpec.class);
        Mockito.when(usage.width()).thenReturn(originalWidth);
        ConsoleUtils.initTerminalWidth(spec(usage));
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

    @Test
    void shouldNormalizeAndMatchFuzzerNames() {
        Assertions.assertThat(ConsoleUtils.sanitizeFuzzerName("HappyPathFuzzer_Subclass")).isEqualTo("HappyPathFuzzer");
        Assertions.assertThat(ConsoleUtils.removeFuzzerSuffix("HappyPathFuzzer")).isEqualTo("HappyPath");
        Assertions.assertThat(ConsoleUtils.simpleFuzzerName(null)).isEmpty();
        Assertions.assertThat(ConsoleUtils.simpleFuzzerName(HappyPathFuzzer.class)).isEqualTo("HappyPath");

        Assertions.assertThat(ConsoleUtils.matchesFuzzer(null, HappyPathFuzzer.class)).isFalse();
        Assertions.assertThat(ConsoleUtils.matchesFuzzer("  ", HappyPathFuzzer.class)).isFalse();
        Assertions.assertThat(ConsoleUtils.matchesFuzzer("HappyPath", null)).isFalse();
        Assertions.assertThat(ConsoleUtils.matchesFuzzer(" happyPathFuzzer_Subclass ", HappyPathFuzzer.class)).isTrue();
        Assertions.assertThat(ConsoleUtils.matchesFuzzer("Other", HappyPathFuzzer.class)).isFalse();

        Assertions.assertThat(ConsoleUtils.matchesAnyFuzzer("", List.of(HappyPathFuzzer.class))).isFalse();
        Assertions.assertThat(ConsoleUtils.matchesAnyFuzzer("HappyPath", null)).isFalse();
        Assertions.assertThat(ConsoleUtils.matchesAnyFuzzer("HappyPath", List.of())).isFalse();
        Assertions.assertThat(ConsoleUtils.matchesAnyFuzzer("HappyPath", List.of(HappyPathFuzzer.class))).isTrue();
        Assertions.assertThat(ConsoleUtils.matchesAnyFuzzer("Other", List.of(HappyPathFuzzer.class))).isFalse();
    }

    @Test
    void shouldStripAnsiAndFormatTextAndNumbers() {
        Assertions.assertThat(ConsoleUtils.stripAnsi(null)).isEmpty();
        Assertions.assertThat(ConsoleUtils.stripAnsi("")).isEmpty();
        Assertions.assertThat(ConsoleUtils.stripAnsi("\u001B[31mhello\u001B[0m")).isEqualTo("hello");
        Assertions.assertThat(ConsoleUtils.stripAnsi("\u001B]8;;https://example.com\u0007link\u001B]8;;\u0007")).isEqualTo("link");
        Assertions.assertThat(ConsoleUtils.visibleLength("\u001B[1mabc\u001B[0m")).isEqualTo(3);

        Assertions.assertThat(ConsoleUtils.centerWithAnsiColor("CATS", 10, Ansi.Color.GREEN)).contains("CATS").contains("*");
        Assertions.assertThat(ConsoleUtils.dotSeparator()).contains("·");
        Assertions.assertThat(ConsoleUtils.hairline(0)).contains("─");
        Assertions.assertThat(ConsoleUtils.hairline(4)).contains("────");
        Assertions.assertThat(ConsoleUtils.formatNumber(1234567)).isEqualTo("1,234,567");
        Assertions.assertThat(ConsoleUtils.pluralize(1, "path")).isEqualTo("1 path");
        Assertions.assertThat(ConsoleUtils.pluralize(2, "path")).isEqualTo("2 paths");
        Assertions.assertThat(ConsoleUtils.getTerminalType()).isNotBlank();
        Assertions.assertThat(ConsoleUtils.getShell()).isNotBlank();
    }

    @Test
    void shouldFormatDurationsScoreColorsAndScoreBars() {
        Assertions.assertThat(ConsoleUtils.formatDurationMillis(-10)).isEqualTo("0ms");
        Assertions.assertThat(ConsoleUtils.formatDurationMillis(240)).isEqualTo("240ms");
        Assertions.assertThat(ConsoleUtils.formatDurationMillis(13_600)).isEqualTo("13.6s");
        Assertions.assertThat(ConsoleUtils.formatDurationMillis(1_134_000)).isEqualTo("18m54s");
        Assertions.assertThat(ConsoleUtils.formatDurationMillis(4_200_000)).isEqualTo("1h10m");

        Assertions.assertThat(ConsoleUtils.scoreColor(10, 0)).isEqualTo(Ansi.Color.RED);
        Assertions.assertThat(ConsoleUtils.scoreColor(50, 100)).isEqualTo(Ansi.Color.RED);
        Assertions.assertThat(ConsoleUtils.scoreColor(60, 100)).isEqualTo(Ansi.Color.YELLOW);
        Assertions.assertThat(ConsoleUtils.scoreColor(80, 100)).isEqualTo(Ansi.Color.GREEN);

        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleUtils.scoreBar(5, 0, 5))).isEqualTo("─────");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleUtils.scoreBar(0, 100, 5))).isEqualTo("─────");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleUtils.scoreBar(100, 100, 5))).isEqualTo("━━━━━");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleUtils.scoreBar(60, 100, 5))).isEqualTo("━━━──");
        Assertions.assertThat(ConsoleUtils.stripAnsi(ConsoleUtils.scoreBar(40, 100, 0))).isEqualTo("─");
    }

    @Test
    void shouldRenderRowsHeadersAndLinesToStderr() {
        CommandLine.Model.UsageMessageSpec usage = Mockito.mock(CommandLine.Model.UsageMessageSpec.class);
        Mockito.when(usage.width()).thenReturn(80);
        ConsoleUtils.initTerminalWidth(spec(usage));

        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (PrintStream captureErr = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setErr(captureErr);
            ConsoleUtils.renderSameRow("GET /pets  200", '✔');
            ConsoleUtils.renderNewRow("POST /pets  201", '✔');
            ConsoleUtils.renderRawRow("\r", "raw-row");
            ConsoleUtils.renderHeader("SUMMARY");
            ConsoleUtils.renderSameRowAndMoveToNextLine("done");
            ConsoleUtils.renderLine("plain-line");
            ConsoleUtils.emptyLine();
        } finally {
            System.setErr(originalErr);
        }

        String output = ConsoleUtils.stripAnsi(captured.toString(StandardCharsets.UTF_8));
        Assertions.assertThat(ConsoleUtils.getConsoleColumns(10)).isEqualTo(70);
        Assertions.assertThat(output)
                .contains("GET /pets")
                .contains("POST /pets")
                .contains("raw-row")
                .contains("SUMMARY")
                .contains("done")
                .contains("plain-line");
    }
}
