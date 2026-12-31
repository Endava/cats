package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleUtils;
import com.google.common.base.Splitter;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.fusesource.jansi.Ansi;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@QuarkusTest
class ConsoleProgressRendererTest {

    @Test
    void shouldRenderTabularHairlineLiveAndCompletedWaveRowsWithoutPerPathRowsByDefault() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(1, 4, "Seed");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", AnsiUtils.boldColor("IRF", Ansi.Color.MAGENTA), 2);
            stats.increaseErrors("/b");
            clockNanos[0] += 1_200_000_000L;
            renderer.onProgress("/b", AnsiUtils.boldColor("HP", Ansi.Color.MAGENTA), 2);

            renderer.onWaveStarted(2, 4, "Coverage");
            stats.increaseSuccess("/a");
            stats.increaseWarns("/a");
            renderer.onProgress("/a", AnsiUtils.boldColor("DCTH", Ansi.Color.MAGENTA), 2);

            renderer.onWaveStarted(3, 4, "Crash");
            renderer.onWaveStarted(4, 4, "Full");
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        // Zero-count dimming: W 0 uses SGR faint (\033[2m), not bold yellow
        Assertions.assertThat(output)
                .doesNotContain("\033[1A", "\033[2A")
                .contains("\u001B[2m⚠ 0    \u001B[m");
        Assertions.assertThat(plain)
                .contains("━━──────")
                .contains("━━━━━━━━")
                .contains("1.2s")
                .contains("IRF")
                .doesNotContain("[1;35m")
                .contains("1/4 Seed")
                .contains("2 paths")
                .contains("2/4 Coverage")
                .contains("1 path")
                .doesNotContain("3/4 Crash")
                .doesNotContain("4/4 Full");
        long doneLines = plain.lines().filter(line -> line.endsWith("✔")).count();
        Assertions.assertThat(doneLines).isEqualTo(2);
        Assertions.assertThat(output).endsWith(System.lineSeparator());
    }

    @Test
    void shouldMarkInterruptedActiveWaveWithWarningInsteadOfCheckmark() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(1, 4, "Seed");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", "HP", 2);

            renderer.onWaveStarted(2, 4, "Crash");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", "CIISF", 2);
            renderer.finishSession(true);
        });

        List<String> lines = ConsoleUtils.stripAnsi(output).lines()
                .map(line -> line.contains("\r") ? line.substring(line.lastIndexOf('\r') + 1) : line)
                .filter(line -> !line.isBlank())
                .toList();
        Assertions.assertThat(lines)
                .anyMatch(line -> line.contains("1/4 Seed") && line.endsWith("✔"))
                .anyMatch(line -> line.contains("2/4 Crash") && line.endsWith("⚠"))
                .noneMatch(line -> line.contains("2/4 Crash") && line.endsWith("✔"));
    }

    @Test
    void shouldPrintFinalPerPathSummaryWhenVerboseFlagEnabled() {
        ReportingArguments args = parseArgs("-v");
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(1, 2, "Seed");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", "HP", 2);
            stats.increaseSuccess("/b");
            renderer.onProgress("/b", "HP", 2);

            renderer.onWaveStarted(2, 2, "Full");
            stats.increaseErrors("/a");
            stats.increaseErrors("/a");
            renderer.onProgress("/a", "DCTH", 2);
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("1/2 Seed")
                .contains("2/2 Full")
                .contains("/a ")
                .containsPattern("✖ 2\\s+⚠ 0\\s+✔ 1\\s+✔")
                .contains("/b ")
                .containsPattern("✖ 0\\s+⚠ 0\\s+✔ 1\\s+✔");
    }

    @Test
    void shouldRollPreseedActivityIntoWaveOneWithoutOrphanRow() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            stats.increaseSuccess("/collection");
            renderer.onProgress("/collection", "HP", 2);

            renderer.onWaveStarted(1, 4, "Seed");
            stats.increaseSuccess("/items");
            renderer.onProgress("/items", "HP", 2);
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        long completedWaves = Arrays.stream(plain.split("\n"))
                .filter(line -> line.contains("✔"))
                .count();
        Assertions.assertThat(completedWaves).isEqualTo(1);
        Assertions.assertThat(plain)
                .contains("1/4 Seed")
                .contains("2 paths")
                .contains("✔ 2");
    }

    @Test
    void shouldRenderCompactSinglePassSummaryWithoutWaves() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            stats.increaseSuccess("/only");
            renderer.onProgress("/only", "HP", 1);
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("Fuzzing")
                .contains("1 path")
                .contains("✔ 1")
                .contains("✔");
    }

    @Test
    void shouldFormatWaveElapsedDurationsAcrossMillisecondsSecondsAndMinutes() {
        Assertions.assertThat(ConsoleProgressRenderer.formatDuration(420_000_000L)).isEqualTo("420ms");
        Assertions.assertThat(ConsoleProgressRenderer.formatDuration(2_450_000_000L)).isEqualTo("2.5s");
        Assertions.assertThat(ConsoleProgressRenderer.formatDuration(59_950_000_000L)).isEqualTo("1m00s");
        Assertions.assertThat(ConsoleProgressRenderer.formatDuration(84_000_000_000L)).isEqualTo("1m24s");
        Assertions.assertThat(ConsoleProgressRenderer.formatDuration(-5_000_000L)).isEqualTo("0ms");

        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {-10_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            stats.increaseSuccess("/preseed");
            renderer.onProgress("/preseed", "HP", 2);
            clockNanos[0] += 1_000_000_000L;
            renderer.onWaveStarted(1, 2, "Seed");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", "HP", 2);
            clockNanos[0] += 1_400_000_000L;
            renderer.finishSession();
        });

        Assertions.assertThat(ConsoleUtils.stripAnsi(output))
                .contains("1/2 Seed")
                .contains("2 paths")
                .contains("2.4s");
    }

    @Test
    void shouldAdvanceHairlineCrestOnSteadyTimeCadenceIndependentOfBurstSpeed() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(2, 4, "Coverage");
            for (int i = 0; i < 20; i++) {
                stats.increaseSuccess("/a");
                clockNanos[0] += 1_000_000L;
                renderer.onProgress("/a", "RF", 2);
            }
            clockNanos[0] += 80_000_000L;
            stats.increaseErrors("/a");
            renderer.onTestTick("/a", "RF", 2);
            clockNanos[0] += 80_000_000L;
            renderer.onTestTick("N/A", "RF", 2);
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("━━──────")
                .contains("─━━─────")
                .doesNotContain("──━━────")
                .doesNotContain("N/A");
    }

    @Test
    void shouldAnimateIndependentlyViaBackgroundTickerDuringSlowOperationsAndStopCleanly() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        Thread testThread = Thread.currentThread();
        CountDownLatch backgroundTick = new CountDownLatch(1);
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> {
            if (Thread.currentThread() != testThread) {
                backgroundTick.countDown();
            }
            return System.nanoTime();
        }, true);

        String output = captureStderr(() -> {
            try {
                renderer.onWaveStarted(1, 2, "Seed");
                stats.increaseErrors("/slow");
                renderer.onProgress("/slow", AnsiUtils.boldColor("HP", Ansi.Color.MAGENTA), 1);
                Assertions.assertThat(backgroundTick.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for the progress ticker", e);
            } finally {
                renderer.finishSession();
            }
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("━━──────")
                .contains("─━━─────")
                .contains("HP")
                .doesNotContain("[1;35m")
                .contains("1/2 Seed")
                .contains("✔");
    }

    @Test
    void shouldAvoidCarriageReturnAndAnsiInNoColorMode() {
        ReportingArguments args = parseArgs("--no-color", "-v");
        boolean previousAnsi = Ansi.isEnabled();
        Ansi.setEnabled(false);
        try {
            ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
            ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

            String output = captureStderr(() -> {
                renderer.onWaveStarted(1, 2, "Seed");
                stats.increaseSuccess("/a");
                renderer.onProgress("/a", "HP", 2);
                renderer.onWaveStarted(2, 2, "Full");
                stats.increaseErrors("/a");
                renderer.onProgress("/a", "DCTH", 2);
                renderer.finishSession();
            });

            Assertions.assertThat(output)
                    .doesNotContain("\r")
                    .doesNotContain("\u001B[")
                    .contains("1/2 Seed")
                    .contains("2/2 Full")
                    .contains("/a ")
                    .containsPattern("✖ 1\\s+⚠ 0\\s+✔ 1\\s+✔");
        } finally {
            Ansi.setEnabled(previousAnsi);
        }
    }

    @Test
    void shouldFinalizeSinglePassBeforeStartingInferredWave() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            stats.increaseSuccess("/pets");
            stats.increaseErrors("/pets");
            renderer.onProgress("/pets", "HP", 1);

            renderer.onWaveStarted(5, 5, "Inferred");
            stats.increaseWarns("/pets/internal");
            renderer.onProgress("/pets/internal", "UPDF", 1);
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("Fuzzing")
                .contains("5/5 Inferred");
    }

    @Test
    void shouldIgnoreNullPathUpdates() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(1, 4, "Seed");
            renderer.onProgress(null, "HP", 1);
            renderer.onTestTick(null, "HP", 1);
            renderer.finishSession();
        });

        Assertions.assertThat(output).isEmpty();
    }

    @Test
    void shouldDegradeGracefullyOnNarrowTerminalWithoutWrapping() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);
        int originalWidth = ConsoleUtils.getTerminalWidth();
        ReflectionTestUtils.setField(ConsoleUtils.class, "terminalWidth", 45);
        try {
            String output = captureStderr(() -> {
                renderer.onWaveStarted(2, 4, "Coverage");
                for (int i = 0; i < 120; i++) {
                    stats.increaseErrors("/sys/leader");
                }
                for (int i = 0; i < 1400; i++) {
                    stats.increaseSuccess("/sys/leader");
                }
                renderer.onProgress("/sys/leader", "DCTH", 321);
            });

            String lastFrame = output.substring(output.lastIndexOf('\n') + 1);
            Assertions.assertThat(ConsoleUtils.visibleLength(lastFrame)).isLessThanOrEqualTo(45);
            Assertions.assertThat(ConsoleUtils.stripAnsi(lastFrame)).contains("2/4").contains("(1/321)");
        } finally {
            ReflectionTestUtils.setField(ConsoleUtils.class, "terminalWidth", originalWidth);
        }
    }

    @Test
    void shouldTruncateLongPathsInRightTailWithinTerminalWidth() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);
        String longPath = "/api/v2/organizations/{orgId}/workspaces/{workspaceId}/environments/{envId}/deployments/{deploymentId}/artifacts";

        String output = captureStderr(() -> {
            renderer.onWaveStarted(2, 4, "Coverage");
            stats.increaseSuccess(longPath);
            renderer.onProgress(longPath, "DCTH", 321);
        });

        String lastFrame = output.substring(output.lastIndexOf('\n') + 1);
        Assertions.assertThat(ConsoleUtils.visibleLength(lastFrame))
                .isLessThanOrEqualTo(ConsoleUtils.getTerminalWidth() - 1);
        Assertions.assertThat(ConsoleUtils.stripAnsi(lastFrame)).contains("...").contains("━━──────");
    }

    @Test
    void shouldKeepColumnsVerticallyAlignedAcrossLargeFiveAndSixDigitCountsAndHourDurations() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(1, 4, "Seed");
            for (int i = 0; i < 358; i++) {
                stats.increaseErrors("/a");
            }
            clockNanos[0] += 18_000_000_000L;
            renderer.onProgress("/a", "HP", 223);

            renderer.onWaveStarted(3, 4, "Crash");
            for (int i = 0; i < 25_870; i++) {
                stats.increaseErrors("/a");
            }
            for (int i = 0; i < 625; i++) {
                stats.increaseWarns("/a");
            }
            clockNanos[0] += 220_000_000_000L;
            renderer.onProgress("/a", "BOF", 223);

            renderer.onWaveStarted(4, 4, "Full");
            for (int i = 0; i < 1_250_000; i++) {
                stats.increaseSuccess("/a");
            }
            clockNanos[0] += 4_200_000_000_000L;
            renderer.onProgress("/a", "BOF", 223);
            renderer.finishSession();
        });

        java.util.List<String> doneLines = ConsoleUtils.stripAnsi(output).lines()
                .filter(line -> line.endsWith("✔"))
                .toList();
        Assertions.assertThat(doneLines).hasSize(3);
        int wCol = doneLines.get(0).indexOf("⚠ ");
        int sCol = doneLines.get(0).indexOf("✔ ");
        int checkCol = doneLines.get(0).indexOf("✔");
        Assertions.assertThat(doneLines).allSatisfy(line -> {
            Assertions.assertThat(line.indexOf("⚠ ")).isEqualTo(wCol);
            Assertions.assertThat(line.indexOf("✔ ")).isEqualTo(sCol);
            Assertions.assertThat(line.indexOf("✔")).isEqualTo(checkCol);
        });
        Assertions.assertThat(doneLines.get(1)).contains("✖ 25870").contains("⚠ 625");
        Assertions.assertThat(doneLines.get(2)).contains("1h10m").contains("✔ 1.3M");
    }

    @Test
    void shouldNeverWriteIntoFinalTerminalColumnsOnLiveRowToPreventSoftWrapCorruption() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);
        int originalWidth = ConsoleUtils.getTerminalWidth();
        ReflectionTestUtils.setField(ConsoleUtils.class, "terminalWidth", 93);
        try {
            String output = captureStderr(() -> {
                renderer.onWaveStarted(4, 4, "Full");
                for (int i = 0; i < 21_726; i++) {
                    stats.increaseErrors("/sys/internal/inspect/router/config");
                }
                renderer.onProgress("/sys/internal/inspect/router/config", "BOF", 223);
                renderer.finishSession();
            });

            for (String frame : Splitter.on('\r').split(output)) {
                String clean = frame.replace("\n", "");
                if (!clean.isEmpty()) {
                    Assertions.assertThat(ConsoleUtils.visibleLength(clean)).isLessThanOrEqualTo(92);
                }
            }
            Assertions.assertThat(ConsoleUtils.stripAnsi(output)).contains("\r━━━━━━━━");
        } finally {
            ReflectionTestUtils.setField(ConsoleUtils.class, "terminalWidth", originalWidth);
        }
    }

    @Test
    void shouldKeepColumnsAlignedWithLongWaveNamesAndFourDigitGlobalCounts() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(() -> {
            renderer.onWaveStarted(1, 5, "Seed");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", "HP", 2);
            renderer.onWaveStarted(5, 5, "Undocumented Paths");
            stats.increaseErrors("/inferred");
            renderer.onProgress("/inferred", "BA", 2);
            for (int i = 0; i < 1500; i++) {
                stats.increaseSuccess("N/A");
            }
            renderer.finishSession();
        });

        java.util.List<String> doneLines = ConsoleUtils.stripAnsi(output).lines()
                .filter(line -> line.endsWith("✔"))
                .toList();
        Assertions.assertThat(doneLines).hasSize(3);
        int eCol = doneLines.get(0).indexOf("✖ ");
        int checkCol = doneLines.get(0).indexOf("✔");
        Assertions.assertThat(doneLines).allSatisfy(line -> {
            Assertions.assertThat(line.indexOf("✖ ")).isEqualTo(eCol);
            Assertions.assertThat(line.indexOf("✔")).isEqualTo(checkCol);
        });
        Assertions.assertThat(doneLines.get(2)).contains("1500 tests");
    }

    @Test
    void shouldKeepFastCleanupSilentBelowDisplayDelayThreshold() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            renderer.onCleanupStarted("cats-report");
            clockNanos[0] += 100_000_000L;
            renderer.onCleanupProgress(120L);
            clockNanos[0] += 50_000_000L;
            renderer.onCleanupFinished(180L);
        });

        Assertions.assertThat(output).isEmpty();
    }

    @Test
    void shouldHandleResetSinglePassLabelPreseedMergeAndCleanupGuards() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clock = {1_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clock[0]);

        renderer.setSinglePassLabel("  ");
        renderer.setSinglePassLabel("  Lint  ");
        renderer.onCleanupProgress(5);
        renderer.onCleanupFinished(5);
        renderer.onCleanupStarted("cats-report");
        clock[0] += 500_000_000L;
        renderer.onCleanupProgress(42);
        clock[0] += 500_000_000L;
        renderer.onCleanupFinished(100);
        renderer.stopTicker();
        renderer.reset();

        String output = captureStderr(() -> {
            stats.increaseSuccess("/preseed");
            renderer.onProgress("/preseed", "HP", 1);
            renderer.onWaveStarted(1, 4, "Seed");
            stats.increaseSuccess("/a");
            renderer.onProgress("/a", "HP", 2);
            renderer.finishSession();
        });
        Assertions.assertThat(ConsoleUtils.stripAnsi(output)).contains("1/4 Seed").contains("✔");
    }

    @Test
    void shouldRenderHairlineLiveAndSettledCleanupRowWhenSlow() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            renderer.onCleanupStarted("cats-report");
            clockNanos[0] += ConsoleProgressRenderer.CLEANUP_DISPLAY_DELAY_NANOS + 50_000_000L;
            renderer.onCleanupProgress(14_200L);
            clockNanos[0] += 2_000_000_000L;
            renderer.onCleanupFinished(50_000L);
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("━━──────")
                .contains("Cleanup")
                .contains("14k files")
                .contains("━━━━━━━━")
                .contains("50k files")
                .contains("2.3s")
                .contains("cats-report")
                .contains("✔");
        Assertions.assertThat(output).endsWith(System.lineSeparator());
    }

    @Test
    void shouldRenderPlainCleanupLinesWithoutCarriageReturnsWhenNoColorEnabled() {
        ReportingArguments args = parseArgs("--no-color");
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);
        boolean previousAnsi = Ansi.isEnabled();
        Ansi.setEnabled(false);
        try {
            String output = captureStderr(() -> {
                renderer.onCleanupStarted("cats-report");
                clockNanos[0] += ConsoleProgressRenderer.CLEANUP_NON_COLOR_DELAY_NANOS + 100_000_000L;
                renderer.onCleanupProgress(8_000L);
                clockNanos[0] += 1_000_000_000L;
                renderer.onCleanupFinished(25_000L);
            });

            Assertions.assertThat(output)
                    .doesNotContain("\r")
                    .doesNotContain("\u001B[")
                    .contains("Cleaning cats-report...")
                    .contains("Cleanup")
                    .contains("25k files")
                    .contains("✔");
        } finally {
            Ansi.setEnabled(previousAnsi);
        }
    }

    @Test
    void shouldSuppressOutputWhenNotInSummaryConsoleMode() {
        ReportingArguments args = parseArgs("--quiet");
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);

        String output = captureStderr(() -> {
            renderer.onCleanupStarted("cats-report");
            clockNanos[0] += 5_000_000_000L;
            renderer.onCleanupProgress(50_000L);
            renderer.onCleanupFinished(50_000L);
            renderer.onWaveStarted(1, 4, "Seed");
            renderer.onProgress("/a", "HP", 1);
            renderer.finishSession();
        });

        Assertions.assertThat(output).isEmpty();
    }

    @Test
    void shouldRenderLintingAndGlobalRowsWithoutDoubleCountingPathAgnosticLinters() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, () -> clockNanos[0]);
        renderer.setSinglePassLabel("Linting");

        String output = captureStderr(() -> {
            stats.increaseSuccess("/pets");
            stats.increaseErrors("/pets");
            stats.increaseErrors("N/A");
            stats.increaseWarns("N/A");
            stats.increaseSuccess("N/A");
            clockNanos[0] += 300_000_000L;
            renderer.onProgress("/pets", "PPL", 1);
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .doesNotContain("....")
                .contains("Linting")
                .contains("Global")
                .contains("3 tests")
                .contains("—");
        java.util.List<String> doneLines = plain.lines().filter(line -> line.endsWith("✔")).toList();
        Assertions.assertThat(doneLines).hasSize(2);
        Assertions.assertThat(doneLines.get(0)).contains("Linting").contains("✖ 1").contains("⚠ 0").contains("✔ 1");
        Assertions.assertThat(doneLines.get(1)).contains("Global").contains("✖ 1").contains("⚠ 1").contains("✔ 1");
    }

    @Test
    void shouldSuppressEmptyZeroTestWaveRowsInBothColorAndNonColorModes() {
        ReportingArguments colorArgs = parseArgs();
        ExecutionStatisticsListener colorStats = new ExecutionStatisticsListener();
        long[] clockNanos = {1_000_000_000L};
        ConsoleProgressRenderer colorRenderer = new ConsoleProgressRenderer(colorArgs, colorStats, () -> clockNanos[0]);

        String colorOutput = captureStderr(() -> {
            colorRenderer.onWaveStarted(1, 2, "Crash");
            colorRenderer.onProgress("/payments", "RR", 1);
            clockNanos[0] += 6_000_000L;
            colorRenderer.onWaveStarted(2, 2, "Full");
            colorStats.increaseErrors("/payments");
            colorRenderer.onProgress("/payments", "LNORAH", 1);
            colorRenderer.finishSession();
        });
        String colorPlain = ConsoleUtils.stripAnsi(colorOutput);
        Assertions.assertThat(colorPlain.lines().filter(l -> l.endsWith("✔")).toList())
                .hasSize(1)
                .allSatisfy(line -> Assertions.assertThat(line).contains("2/2 Full").contains("✖ 1"));
        Assertions.assertThat(colorPlain).doesNotContain("1/2 Crash        1 path");

        ReportingArguments plainArgs = parseArgs("--no-color");
        ExecutionStatisticsListener plainStats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer plainRenderer = new ConsoleProgressRenderer(plainArgs, plainStats, () -> clockNanos[0]);
        String plainOutput = captureStderr(() -> {
            plainRenderer.onWaveStarted(1, 2, "Crash");
            plainRenderer.onProgress("/payments", "RR", 1);
            plainRenderer.onWaveStarted(2, 2, "Full");
            plainStats.increaseSuccess("/payments");
            plainRenderer.onProgress("/payments", "LNORAH", 1);
            plainRenderer.finishSession();
        });
        Assertions.assertThat(ConsoleUtils.stripAnsi(plainOutput))
                .doesNotContain("1/2 Crash")
                .contains("2/2 Full")
                .contains("✔ 1");
    }

    @Test
    void shouldSkipEmptyLintingRowWhenOnlyGlobalLintersExecuted() {
        ReportingArguments args = parseArgs();
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);
        renderer.setSinglePassLabel("Linting");

        String output = captureStderr(() -> {
            stats.increaseSuccess("N/A");
            stats.increaseWarns("N/A");
            renderer.onProgress("/pets", "TLEL", 1);
            renderer.finishSession();
        });

        String plain = ConsoleUtils.stripAnsi(output);
        java.util.List<String> doneLines = plain.lines().filter(line -> line.endsWith("✔")).toList();
        Assertions.assertThat(doneLines).singleElement().asString()
                .contains("Global")
                .contains("2 tests")
                .contains("✖ 0")
                .contains("⚠ 1")
                .contains("✔ 1");
    }

    @Test
    void shouldRenderStandaloneGlobalHairlineRowInDetailedMode() {
        ReportingArguments args = parseArgs("-vv");
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        stats.increaseErrors("N/A");
        stats.increaseSuccess("N/A");
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, stats, System::nanoTime);

        String output = captureStderr(renderer::renderStandaloneGlobalRow);

        String plain = ConsoleUtils.stripAnsi(output);
        Assertions.assertThat(plain)
                .contains("━━━━━━━━")
                .contains("Global")
                .contains("2 tests")
                .contains("✖ 1")
                .contains("✔ 1")
                .contains("✔")
                .doesNotContain("....");
    }

    @Test
    void shouldCoverTickerBeatsNarrowLiveRowsAndFormattingEdgeCases() {
        ReportingArguments quietArgs = parseArgs("--quiet");
        ExecutionStatisticsListener emptyStats = new ExecutionStatisticsListener();
        ConsoleProgressRenderer quietRenderer = new ConsoleProgressRenderer(quietArgs, emptyStats, System::nanoTime);
        Assertions.assertThat(captureStderr(quietRenderer::renderStandaloneGlobalRow)).isEmpty();

        ReportingArguments args = parseArgs();
        long[] clock = {1_000_000_000L};
        ConsoleProgressRenderer renderer = new ConsoleProgressRenderer(args, emptyStats, () -> clock[0]);
        Assertions.assertThat(captureStderr(renderer::renderStandaloneGlobalRow)).isEmpty();

        String beatOutput = captureStderr(() -> {
            ReflectionTestUtils.invokeMethod(renderer, "onTickerBeat");
            renderer.onCleanupStarted("cats-report");
            ReflectionTestUtils.invokeMethod(renderer, "onTickerBeat");
            clock[0] += ConsoleProgressRenderer.CLEANUP_DISPLAY_DELAY_NANOS + 50_000_000L;
            ReflectionTestUtils.invokeMethod(renderer, "onTickerBeat");
            clock[0] += 150_000_000L;
            ReflectionTestUtils.invokeMethod(renderer, "onTickerBeat");
            clock[0] += 150_000_000L;
            renderer.onCleanupProgress(5_000L);
            renderer.onCleanupFinished(5_000L);
        });
        Assertions.assertThat(ConsoleUtils.stripAnsi(beatOutput)).contains("Cleanup").contains("5000 files");

        Object liveState = ReflectionTestUtils.invokeMethod(renderer, "formatLiveTail", "/a/b/c", "", 0);
        Assertions.assertThat(liveState).isEqualTo("");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(renderer, "formatLiveTail", "/a/b/c", "", 10))
                .contains("/a/b/c");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(renderer, "truncateToWidth", null, 5))
                .isEmpty();
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(renderer, "formatCompactCount", 150_000_000L, 4))
                .isEqualTo("150M");
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(renderer, "truncatePath", "/abcdef", 0))
                .isEmpty();
        Assertions.assertThat((String) ReflectionTestUtils.invokeMethod(renderer, "truncatePath", "/abcdef", 3))
                .isEqualTo("/ab");

        Class<?> liveFrameClass = Arrays.stream(ConsoleProgressRenderer.class.getDeclaredClasses())
                .filter(c -> c.getSimpleName().equals("LiveFrameState"))
                .findFirst().orElseThrow();
        try {
            var ctor = liveFrameClass.getDeclaredConstructors()[0];
            ctor.setAccessible(true);
            Object noWaveState = ctor.newInstance("/items", 1, 10, "HP", null, 1L, 2L, 3L, 1_000_000L);
            String narrow = ReflectionTestUtils.invokeMethod(renderer, "formatCompactNarrowLiveRow", "━━", noWaveState, 22);
            String ultraNarrow = ReflectionTestUtils.invokeMethod(renderer, "formatCompactNarrowLiveRow", "━━━━━━━━", noWaveState, 12);
            String midNarrow = ReflectionTestUtils.invokeMethod(renderer, "formatCompactNarrowLiveRow", "━━━━", noWaveState, 18);
            Assertions.assertThat(ConsoleUtils.stripAnsi(narrow)).contains("(1/10)");
            Assertions.assertThat(ConsoleUtils.stripAnsi(ultraNarrow)).contains("(1/10)");
            Assertions.assertThat(ConsoleUtils.stripAnsi(midNarrow)).contains("(1/10)");
        } catch (ReflectiveOperationException e) {
            Assertions.fail(e.getMessage());
        }
    }

    private static ReportingArguments parseArgs(String... cliArgs) {
        ReportingArguments arguments = new ReportingArguments();
        new CommandLine(arguments).parseArgs(cliArgs);
        return arguments;
    }

    private static String captureStderr(Runnable action) {
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            action.run();
        } finally {
            System.setErr(originalErr);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }
}
