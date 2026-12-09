package com.endava.cats.report;

import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

@QuarkusTest
class WaveProgressBarTest {
    private static final Pattern ANSI_ESCAPE = Pattern.compile("\u001B\\[[;\\d]*[A-Za-z]");

    @Test
    void shouldAlwaysRenderEightFullHeightBrailleCellsAcrossLivePingPongCycle() {
        WaveProgressBar bar = new WaveProgressBar();

        for (int i = 0; i < 20; i++) {
            String frame = bar.renderLive();
            Assertions.assertThat(ConsoleUtils.visibleLength(frame)).isEqualTo(8);
            Assertions.assertThat(stripAnsi(frame)).isEqualTo("⣿".repeat(8));
            bar.advanceFrame();
        }
    }

    @Test
    void shouldTintLiveWaveByOutcomeAndReturnToCyanWhenIdle() {
        WaveProgressBar bar = new WaveProgressBar();
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;36m").contains("\u001B[90m");

        bar.recordOutcome(0, 0, 5);
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;32m");

        bar.recordOutcome(1, 0, 5);
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;31m");

        bar.advanceFrame();
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;31m");

        // Next idle frame with no new outcomes shifts cleanly to cyan
        bar.advanceFrame();
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;36m");
    }

    @Test
    void shouldAllocateFinalizedCellsProportionallyWithMinimumOneForNonZeroCategories() {
        Assertions.assertThat(WaveProgressBar.allocateProportionalCells(0, 0, 656, 656))
                .containsExactly(0, 0, 8);
        Assertions.assertThat(WaveProgressBar.allocateProportionalCells(1, 0, 999, 1000))
                .containsExactly(1, 0, 7);
        Assertions.assertThat(WaveProgressBar.allocateProportionalCells(103, 0, 656, 759))
                .containsExactly(1, 0, 7);
        Assertions.assertThat(WaveProgressBar.allocateProportionalCells(410, 85, 980, 1475))
                .containsExactly(2, 1, 5);
        Assertions.assertThat(WaveProgressBar.allocateProportionalCells(500, 0, 0, 500))
                .containsExactly(8, 0, 0);
    }

    @Test
    void shouldRenderProportionalColorsOnFinalizedWaveAndDimGrayWhenZeroTests() {
        WaveProgressBar bar = new WaveProgressBar();

        String empty = bar.renderFinalized(0, 0, 0);
        Assertions.assertThat(stripAnsi(empty)).isEqualTo("⣿".repeat(8));
        Assertions.assertThat(empty).contains("\u001B[90m");

        String mixed = bar.renderFinalized(2, 1, 5);
        Assertions.assertThat(ConsoleUtils.visibleLength(mixed)).isEqualTo(8);
        Assertions.assertThat(mixed)
                .contains("\u001B[1;31m")
                .contains("\u001B[1;33m")
                .contains("\u001B[1;32m");
    }

    @Test
    void shouldResetWaveWhileKeepingSessionCountBaselines() {
        WaveProgressBar bar = new WaveProgressBar();
        bar.recordOutcome(2, 0, 5);
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;31m");

        bar.resetWave();
        bar.recordOutcome(2, 0, 8);
        Assertions.assertThat(bar.renderLive()).contains("\u001B[1;32m").doesNotContain("\u001B[1;31m");
    }

    private static String stripAnsi(String text) {
        return ANSI_ESCAPE.matcher(text).replaceAll("");
    }
}
