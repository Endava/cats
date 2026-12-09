package com.endava.cats.report;

import com.endava.cats.util.AnsiUtils;
import org.fusesource.jansi.Ansi;

/**
 * Renders a fixed 8-cell uniform full-height Braille ({@code ⣿}) indicator pinned at columns 1–8:
 * while a wave is running, a smooth 3-cell glowing wave tinted by live outcomes glides across a
 * muted-gray {@code ⣿⣿⣿⣿} track; when the wave finishes, the 8 cells lock into a proportional
 * {@code E / W / S} (red / yellow / green) color breakdown.
 */
final class WaveProgressBar {
    static final int CELLS = 8;
    private static final String FULL_CELL = "⣿";

    private int tick;
    private long lastErrors;
    private long lastWarns;
    private long lastSuccess;
    private Ansi.Color activeColor = Ansi.Color.CYAN;
    private Ansi.Color pendingActiveColor;

    void resetSession() {
        resetWave();
        lastErrors = 0L;
        lastWarns = 0L;
        lastSuccess = 0L;
    }

    void resetWave() {
        tick = 0;
        activeColor = Ansi.Color.CYAN;
        pendingActiveColor = null;
    }

    void recordOutcome(long errors, long warns, long success) {
        Ansi.Color observed = observeOutcomeColor(errors, warns, success);
        if (observed != null && (pendingActiveColor == null || colorPriority(observed) >= colorPriority(pendingActiveColor))) {
            pendingActiveColor = observed;
            activeColor = observed;
        }
        lastErrors = errors;
        lastWarns = warns;
        lastSuccess = success;
    }

    void advanceFrame() {
        tick++;
        activeColor = pendingActiveColor != null ? pendingActiveColor : Ansi.Color.CYAN;
        pendingActiveColor = null;
    }

    String renderLive() {
        int span = CELLS - 1;
        int phase = Math.floorMod(tick, 2 * span);
        int head = phase <= span ? phase : 2 * span - phase;

        StringBuilder out = new StringBuilder(CELLS * 12);
        int dimStart = -1;
        for (int cell = 0; cell < CELLS; cell++) {
            int dist = Math.abs(cell - head);
            if (dist <= 1) {
                dimStart = flushDimRun(out, dimStart, cell);
                out.append(dist == 0
                        ? AnsiUtils.boldColor(FULL_CELL, activeColor)
                        : AnsiUtils.color(FULL_CELL, activeColor));
            } else if (dimStart < 0) {
                dimStart = cell;
            }
        }
        flushDimRun(out, dimStart, CELLS);
        return out.toString();
    }

    String renderFinalized(long waveErrors, long waveWarns, long waveSuccess) {
        long errors = Math.max(0L, waveErrors);
        long warns = Math.max(0L, waveWarns);
        long success = Math.max(0L, waveSuccess);
        long total = errors + warns + success;
        if (total == 0L) {
            return AnsiUtils.dim(FULL_CELL.repeat(CELLS));
        }
        int[] shares = allocateProportionalCells(errors, warns, success, total);
        StringBuilder out = new StringBuilder(CELLS * 12);
        appendColoredRun(out, shares[0], Ansi.Color.RED);
        appendColoredRun(out, shares[1], Ansi.Color.YELLOW);
        appendColoredRun(out, shares[2], Ansi.Color.GREEN);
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

    private Ansi.Color observeOutcomeColor(long errors, long warns, long success) {
        if (errors > lastErrors) {
            return Ansi.Color.RED;
        }
        if (warns > lastWarns) {
            return Ansi.Color.YELLOW;
        }
        return success > lastSuccess ? Ansi.Color.GREEN : null;
    }

    private static void appendColoredRun(StringBuilder out, int count, Ansi.Color color) {
        if (count > 0) {
            out.append(AnsiUtils.boldColor(FULL_CELL.repeat(count), color));
        }
    }

    private static int flushDimRun(StringBuilder out, int dimStart, int endIndex) {
        if (dimStart >= 0 && endIndex > dimStart) {
            out.append(AnsiUtils.dim(FULL_CELL.repeat(endIndex - dimStart)));
        }
        return -1;
    }

    private static int colorPriority(Ansi.Color color) {
        if (color == Ansi.Color.RED) {
            return 3;
        }
        if (color == Ansi.Color.YELLOW) {
            return 2;
        }
        return color == Ansi.Color.GREEN ? 1 : 0;
    }
}
