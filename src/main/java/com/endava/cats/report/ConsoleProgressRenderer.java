package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleUtils;
import org.fusesource.jansi.Ansi;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Renders calm, tabular console progress for summary verbosity:
 * vertically aligned wave rows with an 8-cell hairline bar ({@code ───━━───} while running,
 * proportional {@code ━━━━━━━━} on completion), muted zero counts, right-aligned live elapsed
 * duration, and an optional final per-path breakdown when {@code -v} is enabled.
 * Never uses ANSI cursor-up jumps, avoiding terminal scrollback corruption on large APIs.
 */
final class ConsoleProgressRenderer {
    private static final char DONE_MARK = '✔';
    private static final String COLUMN_GAP = "  ";
    private static final int WAVE_NAME_WIDTH = 8;
    private static final int SINGLE_PASS_WIDTH = 12;
    private static final int ERROR_COL_WIDTH = 6;
    private static final int WARN_COL_WIDTH = 5;
    private static final int SUCCESS_COL_WIDTH = 6;
    private static final int ELLIPSIS_MIN_WIDTH = 4;
    private static final long NANOS_PER_MILLI = 1_000_000L;
    private static final long MILLIS_PER_SECOND = 1_000L;
    static final long ANIMATION_INTERVAL_MS = 80L;
    private static final long ANIMATION_INTERVAL_NANOS = ANIMATION_INTERVAL_MS * NANOS_PER_MILLI;
    private static final long DATA_REDRAW_THROTTLE_NANOS = 40_000_000L;

    private final ReportingArguments reportingArguments;
    private final ExecutionStatisticsListener executionStatisticsListener;
    private final LongSupplier nanoClock;
    private final boolean backgroundTickerEnabled;
    private final Object renderLock = new Object();
    private final WaveProgressBar progressBar = new WaveProgressBar();
    private final Map<String, Integer> observedPathIndices = new LinkedHashMap<>();
    private final Set<String> currentWavePaths = new LinkedHashSet<>();

    private WaveSnapshot activeWave;
    private LiveFrameState latestLiveState;
    private ScheduledExecutorService tickerExecutor;
    private ScheduledFuture<?> tickerTask;
    private long scopeStartNanos;
    private long lastAnimationNanos;
    private long lastDataRenderNanos;
    private boolean hasRenderedFrame;
    private boolean liveRowOpen;
    private boolean waveHasActivity;
    private boolean anyRowRendered;

    private record WaveSnapshot(int index, int total, String name,
                                long startErrors, long startWarns, long startSuccess,
                                long startedAtNanos) {
    }

    private record LiveFrameState(String path, int pathIndex, int denominator, String fuzzerPlain,
                                  WaveSnapshot wave, long errors, long warns, long success,
                                  long startedAtNanos) {
    }

    ConsoleProgressRenderer(ReportingArguments reportingArguments,
                            ExecutionStatisticsListener executionStatisticsListener) {
        this(reportingArguments, executionStatisticsListener, System::nanoTime, true);
    }

    ConsoleProgressRenderer(ReportingArguments reportingArguments,
                            ExecutionStatisticsListener executionStatisticsListener,
                            LongSupplier nanoClock) {
        this(reportingArguments, executionStatisticsListener, nanoClock, false);
    }

    ConsoleProgressRenderer(ReportingArguments reportingArguments,
                            ExecutionStatisticsListener executionStatisticsListener,
                            LongSupplier nanoClock,
                            boolean backgroundTickerEnabled) {
        this.reportingArguments = reportingArguments;
        this.executionStatisticsListener = executionStatisticsListener;
        this.nanoClock = nanoClock;
        this.backgroundTickerEnabled = backgroundTickerEnabled;
    }

    void reset() {
        synchronized (renderLock) {
            shutdownTickerLocked();
            progressBar.resetSession();
            observedPathIndices.clear();
            currentWavePaths.clear();
            activeWave = null;
            latestLiveState = null;
            scopeStartNanos = 0L;
            lastAnimationNanos = 0L;
            lastDataRenderNanos = 0L;
            hasRenderedFrame = false;
            liveRowOpen = false;
            waveHasActivity = false;
            anyRowRendered = false;
        }
    }

    void stopTicker() {
        synchronized (renderLock) {
            shutdownTickerLocked();
        }
    }

    void onWaveStarted(int waveIndex, int totalWaves, String waveName) {
        if (!reportingArguments.isSummaryInConsole()) {
            return;
        }
        boolean includePreseed = waveIndex == 1 && activeWave == null && waveHasActivity;
        if (!includePreseed && waveHasActivity) {
            finalizeActiveScope();
        }
        long baseErrors = includePreseed ? 0 : executionStatisticsListener.getErrors();
        long baseWarns = includePreseed ? 0 : executionStatisticsListener.getWarns();
        long baseSuccess = includePreseed ? 0 : executionStatisticsListener.getSuccess();
        long startedAt = includePreseed ? scopeStartNanos : nanoClock.getAsLong();
        activeWave = new WaveSnapshot(waveIndex, totalWaves, waveName, baseErrors, baseWarns, baseSuccess, startedAt);
        if (!includePreseed) {
            currentWavePaths.clear();
            waveHasActivity = false;
            synchronized (renderLock) {
                progressBar.resetWave();
            }
        }
    }

    void onProgress(String path, String fuzzerAnsi, int totalConfiguredPaths) {
        if (!reportingArguments.isSummaryInConsole() || path == null) {
            return;
        }
        if (activeWave == null && !waveHasActivity) {
            scopeStartNanos = nanoClock.getAsLong();
        }
        int pathIndex = observedPathIndices.computeIfAbsent(path, _ -> observedPathIndices.size() + 1);
        currentWavePaths.add(path);
        waveHasActivity = true;
        if (!reportingArguments.isColor()) {
            return;
        }
        updateLiveState(buildLiveFrameState(path, pathIndex, fuzzerAnsi, totalConfiguredPaths), true);
    }

    void onTestTick(String path, String fuzzerAnsi, int totalConfiguredPaths) {
        if (!reportingArguments.isSummaryInConsole() || !reportingArguments.isColor()
                || path == null || !observedPathIndices.containsKey(path)) {
            return;
        }
        updateLiveState(buildLiveFrameState(path, observedPathIndices.get(path), fuzzerAnsi, totalConfiguredPaths), false);
    }

    void finishSession() {
        if (!reportingArguments.isSummaryInConsole()) {
            stopTicker();
            return;
        }
        if (waveHasActivity) {
            finalizeActiveScope();
        }
        stopTicker();
        if (reportingArguments.isPrintPerPathSummary() && !observedPathIndices.isEmpty()) {
            renderPerPathSummary();
        }
        if (anyRowRendered) {
            ConsoleUtils.emptyLine();
        }
    }

    private void updateLiveState(LiveFrameState state, boolean forceRedraw) {
        long now = nanoClock.getAsLong();
        synchronized (renderLock) {
            latestLiveState = state;
            boolean shouldAdvanceInPlace = !backgroundTickerEnabled && hasRenderedFrame
                    && now - lastAnimationNanos >= ANIMATION_INTERVAL_NANOS;
            if (shouldAdvanceInPlace) {
                progressBar.advanceFrame();
                lastAnimationNanos = now;
            }
            boolean shouldRender = !liveRowOpen || forceRedraw || shouldAdvanceInPlace
                    || now - lastDataRenderNanos >= DATA_REDRAW_THROTTLE_NANOS;
            if (shouldRender) {
                renderLiveStateLocked(state, now);
                lastDataRenderNanos = now;
                if (!hasRenderedFrame) {
                    lastAnimationNanos = now;
                    hasRenderedFrame = true;
                }
            }
            ensureTickerRunningLocked();
        }
    }

    private void onTickerBeat() {
        synchronized (renderLock) {
            if (!liveRowOpen || latestLiveState == null) {
                return;
            }
            long now = nanoClock.getAsLong();
            progressBar.advanceFrame();
            lastAnimationNanos = now;
            renderLiveStateLocked(latestLiveState, now);
        }
    }

    private void ensureTickerRunningLocked() {
        if (!backgroundTickerEnabled || !reportingArguments.isColor() || !liveRowOpen) {
            return;
        }
        if (tickerExecutor == null || tickerExecutor.isShutdown()) {
            tickerExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "cats-progress-animator");
                thread.setDaemon(true);
                return thread;
            });
        }
        if (tickerTask == null || tickerTask.isCancelled() || tickerTask.isDone()) {
            tickerTask = tickerExecutor.scheduleAtFixedRate(
                    this::onTickerBeat, ANIMATION_INTERVAL_MS, ANIMATION_INTERVAL_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void cancelTickerTaskLocked() {
        if (tickerTask != null) {
            tickerTask.cancel(false);
            tickerTask = null;
        }
    }

    private void shutdownTickerLocked() {
        cancelTickerTaskLocked();
        if (tickerExecutor != null) {
            tickerExecutor.shutdownNow();
            tickerExecutor = null;
        }
    }

    private void finalizeActiveScope() {
        long waveErrors = currentScopeErrors();
        long waveWarns = currentScopeWarns();
        long waveSuccess = currentScopeSuccess();
        long startedAt = activeWave == null ? scopeStartNanos : activeWave.startedAtNanos();
        String elapsed = formatDuration(nanoClock.getAsLong() - startedAt);
        int pathCount = activeWave == null ? observedPathIndices.size() : currentWavePaths.size();

        synchronized (renderLock) {
            cancelTickerTaskLocked();
            latestLiveState = null;
            String row = formatCompletedRow(pathCount, elapsed, waveErrors, waveWarns, waveSuccess);
            String prefix = reportingArguments.isColor() && liveRowOpen ? "\r" : firstRowPrefix();
            ConsoleUtils.renderRawRow(prefix, row);
            liveRowOpen = false;
            waveHasActivity = false;
            anyRowRendered = true;
        }
    }

    private void renderLiveStateLocked(LiveFrameState state, long nowNanos) {
        String liveRow = formatLiveRow(state, nowNanos);
        String prefix = liveRowOpen ? "\r" : firstRowPrefix();
        ConsoleUtils.renderRawRow(prefix, liveRow);
        liveRowOpen = true;
        anyRowRendered = true;
    }

    private String firstRowPrefix() {
        return System.lineSeparator();
    }

    private void renderPerPathSummary() {
        if (anyRowRendered) {
            ConsoleUtils.emptyLine();
        }
        observedPathIndices.keySet().forEach(path -> ConsoleUtils.renderNewRow(
                path + ConsoleUtils.SEPARATOR + executionStatisticsListener.resultAsStringPerPath(path), DONE_MARK));
    }

    private LiveFrameState buildLiveFrameState(String path, int pathIndex, String fuzzerAnsi, int totalConfiguredPaths) {
        int denominator = Math.max(totalConfiguredPaths, observedPathIndices.size());
        String fuzzerPlain = ConsoleUtils.stripAnsi(fuzzerAnsi).strip();
        long startedAt = activeWave == null ? scopeStartNanos : activeWave.startedAtNanos();
        return new LiveFrameState(path, pathIndex, denominator, fuzzerPlain, activeWave,
                currentScopeErrors(), currentScopeWarns(), currentScopeSuccess(), startedAt);
    }

    private String formatCompletedRow(int pathCount, String elapsed, long errors, long warns, long success) {
        String unit = pathCount == 1 ? "path" : "paths";
        String countCol = "%3d %-5s".formatted(pathCount, unit);
        String elapsedCol = "%6s".formatted(elapsed);
        String countersCol = formatTabularCounters(errors, warns, success);
        String check = errors == 0 && warns == 0 ? AnsiUtils.green(DONE_MARK) : AnsiUtils.dim(DONE_MARK);

        String core = formatWaveColumn(activeWave)
                + COLUMN_GAP + countCol
                + COLUMN_GAP + elapsedCol
                + COLUMN_GAP + countersCol
                + COLUMN_GAP + check;
        if (!reportingArguments.isColor()) {
            return core;
        }
        return progressBar.renderFinalized(errors, warns, success) + COLUMN_GAP + core;
    }

    private String formatLiveRow(LiveFrameState state, long nowNanos) {
        String bar = progressBar.renderLive();
        String progressCol = "%3d/%-5d".formatted(state.pathIndex(), state.denominator());
        String elapsedCol = "%6s".formatted(formatDuration(nowNanos - state.startedAtNanos()));
        String countersCol = formatTabularCounters(state.errors(), state.warns(), state.success());

        String fixedColumns = bar
                + COLUMN_GAP + formatWaveColumn(state.wave())
                + COLUMN_GAP + progressCol
                + COLUMN_GAP + elapsedCol
                + COLUMN_GAP + countersCol;

        int terminalWidth = ConsoleUtils.getTerminalWidth();
        int fixedWidth = ConsoleUtils.visibleLength(fixedColumns);
        if (fixedWidth > terminalWidth) {
            return formatCompactNarrowLiveRow(bar, state, terminalWidth);
        }
        String tail = formatLiveTail(state.path(), state.fuzzerPlain(), terminalWidth - fixedWidth - COLUMN_GAP.length());
        return tail.isEmpty() ? fixedColumns : fixedColumns + COLUMN_GAP + tail;
    }

    private static String formatCompactNarrowLiveRow(String bar, LiveFrameState state, int terminalWidth) {
        String wave = state.wave() == null
                ? AnsiUtils.bold("Fuzz")
                : AnsiUtils.dim("%d/%d".formatted(state.wave().index(), state.wave().total()));
        String counter = AnsiUtils.dim("(%d/%d)".formatted(state.pathIndex(), state.denominator()));
        String stats = ExecutionStatisticsListener.formatResultCounts(state.errors(), state.warns(), state.success());
        String full = bar + " " + wave + " " + counter + " " + stats;
        if (ConsoleUtils.visibleLength(full) <= terminalWidth) {
            return full;
        }
        String withoutWave = bar + " " + counter + " " + stats;
        if (ConsoleUtils.visibleLength(withoutWave) <= terminalWidth) {
            return withoutWave;
        }
        return wave + " " + counter + " " + stats;
    }

    private static String formatLiveTail(String path, String fuzzerPlain, int availableWidth) {
        if (availableWidth <= 0) {
            return "";
        }
        if (fuzzerPlain.isEmpty()) {
            return truncatePath(path, availableWidth);
        }
        int fuzzerAllowance = fuzzerPlain.length() + COLUMN_GAP.length();
        int pathBudget = availableWidth - fuzzerAllowance;
        if (pathBudget >= ELLIPSIS_MIN_WIDTH) {
            return truncatePath(path, pathBudget) + COLUMN_GAP + AnsiUtils.dim(fuzzerPlain);
        }
        return truncatePath(path, availableWidth);
    }

    private static String formatWaveColumn(WaveSnapshot wave) {
        if (wave == null) {
            return AnsiUtils.bold(padRight("Fuzzing", SINGLE_PASS_WIDTH));
        }
        return AnsiUtils.dim("%d/%d".formatted(wave.index(), wave.total()))
                + " " + AnsiUtils.bold(padRight(wave.name(), WAVE_NAME_WIDTH));
    }

    private static String formatTabularCounters(long errors, long warns, long success) {
        return formatStatCell("E", errors, Ansi.Color.RED, ERROR_COL_WIDTH, true)
                + " " + formatStatCell("W", warns, Ansi.Color.YELLOW, WARN_COL_WIDTH, true)
                + " " + formatStatCell("S", success, Ansi.Color.GREEN, SUCCESS_COL_WIDTH, false);
    }

    private static String formatStatCell(String prefix, long value, Ansi.Color color, int minWidth, boolean bold) {
        String padded = padRight(prefix + " " + value, minWidth);
        if (value == 0L) {
            return AnsiUtils.dim(padded);
        }
        return bold ? AnsiUtils.boldColor(padded, color) : AnsiUtils.color(padded, color);
    }

    private static String padRight(String text, int width) {
        return text.length() >= width ? text : text + " ".repeat(width - text.length());
    }

    static String formatDuration(long elapsedNanos) {
        long millis = Math.max(0L, elapsedNanos / NANOS_PER_MILLI);
        if (millis < MILLIS_PER_SECOND) {
            return "%dms".formatted(millis);
        }
        long tenths = Math.round(millis / 100.0);
        if (tenths < 600) {
            return String.format(Locale.ROOT, "%.1fs", tenths / 10.0);
        }
        long totalSeconds = Math.round(millis / (double) MILLIS_PER_SECOND);
        return "%dm%02ds".formatted(totalSeconds / 60, totalSeconds % 60);
    }

    private long currentScopeErrors() {
        return activeWave == null
                ? executionStatisticsListener.getErrors()
                : Math.max(0L, executionStatisticsListener.getErrors() - activeWave.startErrors());
    }

    private long currentScopeWarns() {
        return activeWave == null
                ? executionStatisticsListener.getWarns()
                : Math.max(0L, executionStatisticsListener.getWarns() - activeWave.startWarns());
    }

    private long currentScopeSuccess() {
        return activeWave == null
                ? executionStatisticsListener.getSuccess()
                : Math.max(0L, executionStatisticsListener.getSuccess() - activeWave.startSuccess());
    }

    private static String truncatePath(String path, int maxWidth) {
        if (maxWidth <= 0) {
            return "";
        }
        if (path.length() <= maxWidth) {
            return path;
        }
        if (maxWidth < ELLIPSIS_MIN_WIDTH) {
            return path.substring(0, maxWidth);
        }
        return path.substring(0, maxWidth - 3) + "...";
    }
}
