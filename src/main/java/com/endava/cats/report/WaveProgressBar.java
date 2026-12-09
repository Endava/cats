package com.endava.cats.report;

import com.endava.cats.util.AnsiUtils;
import org.fusesource.jansi.Ansi;

/**
 * Renders a restrained 8-cell hairline bar pinned at columns 1–8:
 * while a wave is running, a calm 2-cell heavy cyan crest ({@code ━━}) glides smoothly across
 * a muted light hairline ({@code ─}); when the wave finishes, the 8 heavy hairline cells ({@code ━})
 * settle into a proportional {@code E / W / S} (red / amber / green) breakdown.
 */
final class WaveProgressBar {
    static final int CELLS = 8;
    private static final String LIGHT_HAIRLINE = "─";
    private static final String HEAVY_HAIRLINE = "━";
    private static final int CREST_WIDTH = 2;

    private int tick;

    void resetSession() {
        resetWave();
    }

    void resetWave() {
        tick = 0;
    }

    void advanceFrame() {
        tick++;
    }

    String renderLive() {
        int maxStart = CELLS - CREST_WIDTH;
        int phase = Math.floorMod(tick, 2 * maxStart);
        int start = phase <= maxStart ? phase : 2 * maxStart - phase;
        int end = start + CREST_WIDTH;

        StringBuilder out = new StringBuilder(CELLS * 8);
        if (start > 0) {
            out.append(AnsiUtils.dim(LIGHT_HAIRLINE.repeat(start)));
        }
        out.append(AnsiUtils.boldColor(HEAVY_HAIRLINE.repeat(CREST_WIDTH), Ansi.Color.CYAN));
        if (end < CELLS) {
            out.append(AnsiUtils.dim(LIGHT_HAIRLINE.repeat(CELLS - end)));
        }
        return out.toString();
    }

    String renderFinalized(long waveErrors, long waveWarns, long waveSuccess) {
        long errors = Math.max(0L, waveErrors);
        long warns = Math.max(0L, waveWarns);
        long success = Math.max(0L, waveSuccess);
        long total = errors + warns + success;
        if (total == 0L) {
            return AnsiUtils.dim(LIGHT_HAIRLINE.repeat(CELLS));
        }
        int[] shares = allocateProportionalCells(errors, warns, success, total);
        StringBuilder out = new StringBuilder(CELLS * 8);
        appendRun(out, shares[0], Ansi.Color.RED, true);
        appendRun(out, shares[1], Ansi.Color.YELLOW, true);
        appendRun(out, shares[2], Ansi.Color.GREEN, false);
        return out.toString();
    }

    static int[] allocateProportionalCells(long errors, long warns, long success, long total) {
        long[] counts = {errors, warns, success};
        int[] cells = new int[3];
        double[] remainders = new double[3];
        int assigned = 0;

        for (int i = 0; i < 3; i++) {
            double exact = (double) counts[i] * CELLS / total;
            cells[i] = (int) Math.floor(exact);
            remainders[i] = exact - cells[i];
            assigned += cells[i];
        }
        while (assigned < CELLS) {
            int best = indexOfLargestRemainder(remainders);
            cells[best]++;
            remainders[best] = -1.0;
            assigned++;
        }
        ensureNonZeroRepresented(counts, cells);
        return cells;
    }

    private static void ensureNonZeroRepresented(long[] counts, int[] cells) {
        for (int i = 0; i < 3; i++) {
            if (counts[i] > 0 && cells[i] == 0) {
                int donor = indexOfLargestCount(cells);
                if (cells[donor] > 1) {
                    cells[donor]--;
                    cells[i] = 1;
                }
            }
        }
    }

    private static int indexOfLargestRemainder(double[] remainders) {
        int best = 0;
        for (int i = 1; i < remainders.length; i++) {
            if (remainders[i] > remainders[best]) {
                best = i;
            }
        }
        return best;
    }

    private static int indexOfLargestCount(int[] cells) {
        int best = 0;
        for (int i = 1; i < cells.length; i++) {
            if (cells[i] > cells[best]) {
                best = i;
            }
        }
        return best;
    }

    private static void appendRun(StringBuilder out, int count, Ansi.Color color, boolean bold) {
        if (count <= 0) {
            return;
        }
        String segment = HEAVY_HAIRLINE.repeat(count);
        out.append(bold ? AnsiUtils.boldColor(segment, color) : AnsiUtils.color(segment, color));
    }
}
