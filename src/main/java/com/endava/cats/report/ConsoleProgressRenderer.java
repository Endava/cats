package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleUtils;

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
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Renders compact, single-line console progress for summary verbosity:
 * one live carriage-return row featuring a fixed 8-cell Braille progress bar with a crackling
 * mutation-particle frontier and live elapsed wave duration animated on an independent 80ms cadence,
 * one completed row per finished wave retaining its crystallized fault fingerprint, and an optional
 * final per-path breakdown when {@code -v} is enabled.
 * Never uses ANSI cursor-up jumps, avoiding terminal scrollback corruption on large APIs.
 */
final class ConsoleProgressRenderer {
    private static final char DONE_MARK = '✔';
    private static final String TRACK_DOT = "·";
    private static final int BAR_AND_MIN_TRACK_PADDING = WaveProgressBar.CELLS + 4;
    private static final int PREFERRED_MIN_TRACK_WIDTH = 3;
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

    private record LiveFrameState(String path, int pathIndex, int denominator,
                                  String fuzzerPart, String wavePrefix, String compactWave,
                                  String statsText, long startedAtNanos) {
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
    }

    private void updateLiveState(LiveFrameState state, boolean forceRedraw) {
        long errors = executionStatisticsListener.getErrors();
        long warns = executionStatisticsListener.getWarns();
        long success = executionStatisticsListener.getSuccess();
        long now = nanoClock.getAsLong();

        synchronized (renderLock) {
            progressBar.recordOutcome(errors, warns, success);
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
        String label = buildCompletedScopeLabel();
        long waveErrors = currentScopeErrors();
        long waveWarns = currentScopeWarns();
        long waveSuccess = currentScopeSuccess();
        String stats = ExecutionStatisticsListener.formatResultCounts(waveErrors, waveWarns, waveSuccess);
        synchronized (renderLock) {
            cancelTickerTaskLocked();
            latestLiveState = null;
            if (reportingArguments.isColor()) {
                String finalized = progressBar.renderFinalized(waveErrors, waveWarns, waveSuccess)
                        + " " + label + ConsoleUtils.SEPARATOR + stats;
                if (liveRowOpen) {
                    ConsoleUtils.renderSameRow(finalized, DONE_MARK);
                } else {
                    ConsoleUtils.renderNewRow(finalized, DONE_MARK);
                }
            } else {
                ConsoleUtils.renderNewRow(label + ConsoleUtils.SEPARATOR + stats, DONE_MARK);
            }
            liveRowOpen = false;
            waveHasActivity = false;
            anyRowRendered = true;
        }
    }

    private void renderLiveStateLocked(LiveFrameState state, long nowNanos) {
        String liveRow = formatLiveRow(state, nowNanos);
        if (liveRowOpen) {
            ConsoleUtils.renderRawRow("\r", liveRow);
        } else {
            ConsoleUtils.renderRawRow(System.lineSeparator(), liveRow);
            liveRowOpen = true;
        }
        anyRowRendered = true;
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
        String fuzzerPart = isNonBlankVisible(fuzzerAnsi) ? fuzzerAnsi.strip() : "";
        String wavePrefix = activeWave == null
                ? ""
                : AnsiUtils.boldBlue("Wave %d/%d · %s".formatted(activeWave.index(), activeWave.total(), activeWave.name()));
        String compactWave = activeWave == null
                ? ""
                : AnsiUtils.boldBlue("W%d/%d".formatted(activeWave.index(), activeWave.total()));
        long startedAt = activeWave == null ? scopeStartNanos : activeWave.startedAtNanos();
        return new LiveFrameState(path, pathIndex, denominator, fuzzerPart, wavePrefix, compactWave,
                currentScopeStats(), startedAt);
    }

    private String formatLiveRow(LiveFrameState state, long nowNanos) {
        String bar = progressBar.renderLive();
        String counter = AnsiUtils.blue("(%d/%d)".formatted(state.pathIndex(), state.denominator()));
        String rightText = buildRightText(state, nowNanos);
        int hardBudget = ConsoleUtils.getTerminalWidth()
                - ConsoleUtils.visibleLength(rightText) - BAR_AND_MIN_TRACK_PADDING;
        int minCompactLeft = joinVisibleWidth(state.compactWave(), counter);
        if (hardBudget < minCompactLeft) {
            rightText = state.statsText();
            hardBudget = ConsoleUtils.getTerminalWidth()
                    - ConsoleUtils.visibleLength(rightText) - BAR_AND_MIN_TRACK_PADDING;
        }
        String leftText = fitLiveLeftText(state, counter, hardBudget);
        String leftWithBar = bar + " " + leftText;
        int trackWidth = Math.max(ConsoleUtils.getTerminalWidth()
                - ConsoleUtils.visibleLength(leftWithBar)
                - ConsoleUtils.visibleLength(rightText) - 2, 1);
        return leftWithBar + " " + AnsiUtils.dim(TRACK_DOT.repeat(trackWidth)) + " " + rightText;
    }

    private static String buildRightText(LiveFrameState state, long nowNanos) {
        String elapsed = formatDuration(nowNanos - state.startedAtNanos());
        return AnsiUtils.dim(elapsed + " ·") + " " + state.statsText();
    }

    private static String fitLiveLeftText(LiveFrameState state, String counter, int budget) {
        String wavePrefix = state.wavePrefix();
        String fuzzerPart = state.fuzzerPart();
        int fullFixed = joinVisibleWidth(wavePrefix, counter, fuzzerPart);
        int preferredBudget = budget - (PREFERRED_MIN_TRACK_WIDTH - 1);
        int preferredPathBudget = preferredBudget - fullFixed - (fullFixed > 0 ? 1 : 0);
        if (preferredPathBudget >= ELLIPSIS_MIN_WIDTH) {
            return joinNonEmpty(wavePrefix, counter, truncatePath(state.path(), preferredPathBudget), fuzzerPart);
        }
        int pathBudget = budget - fullFixed - (fullFixed > 0 ? 1 : 0);
        if (pathBudget > 0) {
            return joinNonEmpty(wavePrefix, counter, truncatePath(state.path(), pathBudget), fuzzerPart);
        }
        if (fullFixed <= budget) {
            return joinNonEmpty(wavePrefix, counter, fuzzerPart);
        }
        if (joinVisibleWidth(wavePrefix, counter) <= budget) {
            return joinNonEmpty(wavePrefix, counter);
        }
        String compactWave = state.compactWave();
        if (joinVisibleWidth(compactWave, counter) <= budget) {
            return joinNonEmpty(compactWave, counter);
        }
        return !compactWave.isEmpty() && ConsoleUtils.visibleLength(compactWave) <= budget ? compactWave : counter;
    }

    private static String joinNonEmpty(String... parts) {
        return Stream.of(parts)
                .filter(part -> !part.isEmpty())
                .collect(Collectors.joining(" "));
    }

    private String buildCompletedScopeLabel() {
        int count = activeWave == null ? observedPathIndices.size() : currentWavePaths.size();
        String unit = count == 1 ? "path" : "paths";
        long startedAt = activeWave == null ? scopeStartNanos : activeWave.startedAtNanos();
        String duration = formatDuration(nanoClock.getAsLong() - startedAt);
        if (activeWave == null) {
            return AnsiUtils.boldBlue("Fuzzing (%d %s, %s)".formatted(count, unit, duration));
        }
        return AnsiUtils.boldBlue("Wave %d/%d · %s (%d %s, %s)"
                .formatted(activeWave.index(), activeWave.total(), activeWave.name(), count, unit, duration));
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

    private String currentScopeStats() {
        return ExecutionStatisticsListener.formatResultCounts(
                currentScopeErrors(), currentScopeWarns(), currentScopeSuccess());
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

    private static int joinVisibleWidth(String... parts) {
        int width = 0;
        int nonEmpty = 0;
        for (String part : parts) {
            if (!part.isEmpty()) {
                width += ConsoleUtils.visibleLength(part);
                nonEmpty++;
            }
        }
        return nonEmpty > 1 ? width + nonEmpty - 1 : width;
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

    private static boolean isNonBlankVisible(String text) {
        return text != null && ConsoleUtils.visibleLength(text.strip()) > 0;
    }
}
