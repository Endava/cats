package com.endava.cats.report;

import com.endava.cats.util.ConsoleUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
class WaveProgressBarTest {

    @Test
    void shouldAlwaysRenderEightHairlineCellsWithGlidingCrestAcrossPingPongCycle() {
        WaveProgressBar bar = new WaveProgressBar();

        Assertions.assertThat(ConsoleUtils.stripAnsi(bar.renderLive())).isEqualTo("━━──────");
        bar.advanceFrame();
        Assertions.assertThat(ConsoleUtils.stripAnsi(bar.renderLive())).isEqualTo("─━━─────");
        for (int i = 0; i < 5; i++) {
            bar.advanceFrame();
        }
        Assertions.assertThat(ConsoleUtils.stripAnsi(bar.renderLive())).isEqualTo("──────━━");
        bar.advanceFrame();
        Assertions.assertThat(ConsoleUtils.stripAnsi(bar.renderLive())).isEqualTo("─────━━─");

        for (int i = 0; i < 20; i++) {
            String frame = bar.renderLive();
            Assertions.assertThat(ConsoleUtils.visibleLength(frame)).isEqualTo(8);
            Assertions.assertThat(frame).contains("\u001B[1;36m").contains("\u001B[2m");
            bar.advanceFrame();
        }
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
    void shouldRenderProportionalHeavyHairlineOnFinalizedWaveAndMutedLightHairlineWhenZeroTests() {
        WaveProgressBar bar = new WaveProgressBar();

        String empty = bar.renderFinalized(0, 0, 0);
        Assertions.assertThat(ConsoleUtils.stripAnsi(empty)).isEqualTo("─".repeat(8));
        Assertions.assertThat(empty).contains("\u001B[2m");

        String mixed = bar.renderFinalized(2, 1, 5);
        Assertions.assertThat(ConsoleUtils.visibleLength(mixed)).isEqualTo(8);
        Assertions.assertThat(ConsoleUtils.stripAnsi(mixed)).isEqualTo("━".repeat(8));
        Assertions.assertThat(mixed)
                .contains("\u001B[1;31m")
                .contains("\u001B[1;33m")
                .contains("\u001B[32m");
    }

    @Test
    void shouldResetWaveBackToOrigin() {
        WaveProgressBar bar = new WaveProgressBar();
        bar.advanceFrame();
        bar.advanceFrame();
        Assertions.assertThat(ConsoleUtils.stripAnsi(bar.renderLive())).isEqualTo("──━━────");

        bar.resetWave();
        Assertions.assertThat(ConsoleUtils.stripAnsi(bar.renderLive())).isEqualTo("━━──────");
    }
}
