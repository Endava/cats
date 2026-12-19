package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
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
    static final String GLOBAL_PATH_KEY = "N/A";
    private static final String DEFAULT_SINGLE_PASS_LABEL = "Fuzzing";
    private static final char DONE_MARK = '✔';
    private static final char CANCELLED_MARK = '⚠';
    private static final char ERROR_MARK = '✖';
    private static final char WARNING_MARK = '⚠';
    private static final String COLUMN_GAP = "  ";
    private static final int SINGLE_PASS_WIDTH = 12;
    private static final int ERROR_COL_WIDTH = 8;
    private static final int WARN_COL_WIDTH = 7;
    private static final int SUCCESS_COL_WIDTH = 8;
    private static final int RIGHT_MARGIN = 1;
    private static final int MAX_TAIL_WIDTH = 36;
    private static final int ELLIPSIS_MIN_WIDTH = 4;
    private static final long NANOS_PER_MILLI = 1_000_000L;
    static final long ANIMATION_INTERVAL_MS = 80L;
    static final long CLEANUP_DISPLAY_DELAY_NANOS = 250_000_000L;
    static final long CLEANUP_NON_COLOR_DELAY_NANOS = 1_500_000_000L;
    private static final String CLEANUP_LABEL = "Cleanup";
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

    private String singlePassLabel = DEFAULT_SINGLE_PASS_LABEL;
    private WaveSnapshot activeWave;
    private LiveFrameState latestLiveState;
    private CleanupState activeCleanup;
    private ScheduledExecutorService tickerExecutor;
    private ScheduledFuture<?> tickerTask;
    private long scopeStartNanos;
    private long lastAnimationNanos;
    private long lastDataRenderNanos;
    private boolean hasRenderedFrame;
    private boolean liveRowOpen;
    private boolean waveHasActivity;
    private boolean anyRowRendered;

    private record ScopeCounts(long errors, long warns, long success) {
        long total() {
            return errors + warns + success;
        }
    }

    private record WaveSnapshot(int index, int total, String name,
                                long startErrors, long startWarns, long startSuccess,
                                long startedAtNanos) {
    }

    private record LiveFrameState(String path, int pathIndex, int denominator, String fuzzerPlain,
                                  WaveSnapshot wave, long errors, long warns, long success,
                                  long startedAtNanos) {
    }

    private record CleanupState(String folderLabel, long removedFiles, long startedAtNanos,
                                boolean visible, boolean nonColorNoticePrinted) {
        CleanupState withProgress(long removed, boolean nowVisible, boolean noticePrinted) {
            return new CleanupState(folderLabel, removed, startedAtNanos, nowVisible, noticePrinted);
        }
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
            singlePassLabel = DEFAULT_SINGLE_PASS_LABEL;
            activeWave = null;
            latestLiveState = null;
            activeCleanup = null;
            scopeStartNanos = 0L;
            lastAnimationNanos = 0L;
            lastDataRenderNanos = 0L;
            hasRenderedFrame = false;
            liveRowOpen = false;
            waveHasActivity = false;
            anyRowRendered = false;
        }
    }

    void setSinglePassLabel(String label) {
        synchronized (renderLock) {
            this.singlePassLabel = label == null || label.isBlank() ? DEFAULT_SINGLE_PASS_LABEL : label.strip();
        }
    }

    void stopTicker() {
        synchronized (renderLock) {
            shutdownTickerLocked();
        }
    }

    void onCleanupStarted(String folderLabel) {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        long now = nanoClock.getAsLong();
        synchronized (renderLock) {
            progressBar.resetWave();
            activeCleanup = new CleanupState(normalizeFolderLabel(folderLabel), 0L, now, false, false);
            lastAnimationNanos = now;
            lastDataRenderNanos = 0L;
            ensureTickerRunningLocked();
        }
    }

    void onCleanupProgress(long removedFiles) {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        long now = nanoClock.getAsLong();
        synchronized (renderLock) {
            if (activeCleanup == null) {
                return;
            }
            updateCleanupProgressLocked(removedFiles, now);
        }
    }

    void onCleanupFinished(long removedFiles) {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        long now = nanoClock.getAsLong();
        synchronized (renderLock) {
            CleanupState finished = activeCleanup;
            activeCleanup = null;
            shutdownTickerLocked();
            if (finished == null) {
                return;
            }
            renderCleanupCompletionLocked(finished, removedFiles, now);
        }
    }

    void onWaveStarted(int waveIndex, int totalWaves, String waveName) {
        if (!reportingArguments.isSummaryInConsole()) {
            return;
        }
        boolean includePreseed = waveIndex == 1 && activeWave == null && waveHasActivity;
        if (!includePreseed && waveHasActivity) {
            finalizeActiveScope(false, false);
        }
        long baseErrors = includePreseed ? 0 : nonGlobalErrors();
        long baseWarns = includePreseed ? 0 : nonGlobalWarns();
        long baseSuccess = includePreseed ? 0 : nonGlobalSuccess();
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
        finishSession(false);
    }

    void finishSession(boolean cancelled) {
        if (!reportingArguments.isSummaryInConsole()) {
            stopTicker();
            return;
        }
        boolean hasGlobal = executionStatisticsListener.getExecutionsPerPath(GLOBAL_PATH_KEY) > 0;
        boolean globalRendered = false;
        if (waveHasActivity) {
            if (activeWave == null && hasGlobal && currentScopeTotal() == 0L) {
                renderGlobalRow(true);
                globalRendered = true;
            } else {
                finalizeActiveScope(true, cancelled);
            }
        }
        if (hasGlobal && !globalRendered) {
            renderGlobalRow(false);
        }
        stopTicker();
        boolean perPathRendered = false;
        if (reportingArguments.isPrintPerPathSummary() && !observedPathIndices.isEmpty()) {
            renderPerPathSummary();
            perPathRendered = true;
        }
        if (anyRowRendered && !perPathRendered) {
            ConsoleUtils.emptyLine();
        }
    }

    void renderStandaloneGlobalRow() {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        if (executionStatisticsListener.getExecutionsPerPath(GLOBAL_PATH_KEY) <= 0) {
            return;
        }
        ScopeCounts counts = new ScopeCounts(
                executionStatisticsListener.getErrorsPerPath(GLOBAL_PATH_KEY),
                executionStatisticsListener.getWarnsPerPath(GLOBAL_PATH_KEY),
                executionStatisticsListener.getSuccessPerPath(GLOBAL_PATH_KEY));
        ConsoleUtils.renderLine(formatGlobalRow(counts));
        ConsoleUtils.emptyLine();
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
            long now = nanoClock.getAsLong();
            if (activeCleanup != null) {
                renderCleanupBeatLocked(now);
                return;
            }
            if (!liveRowOpen || latestLiveState == null) {
                return;
            }
            progressBar.advanceFrame();
            lastAnimationNanos = now;
            renderLiveStateLocked(latestLiveState, now);
        }
    }

    private void ensureTickerRunningLocked() {
        if (!backgroundTickerEnabled || !reportingArguments.isColor() || (!liveRowOpen && activeCleanup == null)) {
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

    private void finalizeActiveScope(boolean sessionEnding, boolean cancelled) {
        ScopeCounts counts = new ScopeCounts(currentScopeErrors(), currentScopeWarns(), currentScopeSuccess());
        long startedAt = activeWave == null ? scopeStartNanos : activeWave.startedAtNanos();
        String elapsed = formatDuration(nanoClock.getAsLong() - startedAt);
        int pathCount = activeWave == null ? observedPathIndices.size() : currentWavePaths.size();

        synchronized (renderLock) {
            cancelTickerTaskLocked();
            latestLiveState = null;
            if (counts.total() == 0L) {
                if (reportingArguments.isColor() && liveRowOpen) {
                    ConsoleUtils.renderRawRow("\r", "");
                }
                if (sessionEnding) {
                    liveRowOpen = false;
                }
                waveHasActivity = false;
                return;
            }
            String row = formatCompletedRow(pathCount, elapsed, counts, cancelled);
            String prefix = reportingArguments.isColor() && liveRowOpen ? "\r" : firstRowPrefix();
            ConsoleUtils.renderRawRow(prefix, row);
            liveRowOpen = false;
            waveHasActivity = false;
            anyRowRendered = true;
        }
    }

    private void renderGlobalRow(boolean replaceOpenLiveRow) {
        ScopeCounts counts = new ScopeCounts(
                executionStatisticsListener.getErrorsPerPath(GLOBAL_PATH_KEY),
                executionStatisticsListener.getWarnsPerPath(GLOBAL_PATH_KEY),
                executionStatisticsListener.getSuccessPerPath(GLOBAL_PATH_KEY));
        synchronized (renderLock) {
            cancelTickerTaskLocked();
            latestLiveState = null;
            String row = formatGlobalRow(counts);
            String prefix = replaceOpenLiveRow && reportingArguments.isColor() && liveRowOpen ? "\r" : firstRowPrefix();
            ConsoleUtils.renderRawRow(prefix, row);
            liveRowOpen = false;
            waveHasActivity = false;
            anyRowRendered = true;
        }
    }

    private void updateCleanupProgressLocked(long removedFiles, long nowNanos) {
        long elapsed = nowNanos - activeCleanup.startedAtNanos();
        if (!reportingArguments.isColor()) {
            boolean noticePrinted = activeCleanup.nonColorNoticePrinted();
            if (!noticePrinted && elapsed >= CLEANUP_NON_COLOR_DELAY_NANOS) {
                ConsoleUtils.renderLine("Cleaning %s...".formatted(activeCleanup.folderLabel()));
                noticePrinted = true;
            }
            activeCleanup = activeCleanup.withProgress(removedFiles, false, noticePrinted);
            return;
        }
        if (elapsed < CLEANUP_DISPLAY_DELAY_NANOS) {
            activeCleanup = activeCleanup.withProgress(removedFiles, activeCleanup.visible(), false);
            return;
        }
        boolean shouldAdvanceInPlace = !backgroundTickerEnabled && activeCleanup.visible()
                && nowNanos - lastAnimationNanos >= ANIMATION_INTERVAL_NANOS;
        if (shouldAdvanceInPlace) {
            progressBar.advanceFrame();
            lastAnimationNanos = nowNanos;
        }
        boolean newlyVisible = !activeCleanup.visible();
        activeCleanup = activeCleanup.withProgress(removedFiles, true, false);
        if (newlyVisible || shouldAdvanceInPlace || nowNanos - lastDataRenderNanos >= DATA_REDRAW_THROTTLE_NANOS) {
            renderLiveCleanupLocked(activeCleanup, newlyVisible, nowNanos);
            lastDataRenderNanos = nowNanos;
        }
    }

    private void renderCleanupBeatLocked(long nowNanos) {
        if (nowNanos - activeCleanup.startedAtNanos() < CLEANUP_DISPLAY_DELAY_NANOS) {
            return;
        }
        boolean newlyVisible = !activeCleanup.visible();
        if (!newlyVisible) {
            progressBar.advanceFrame();
        }
        lastAnimationNanos = nowNanos;
        activeCleanup = activeCleanup.withProgress(activeCleanup.removedFiles(), true, false);
        renderLiveCleanupLocked(activeCleanup, newlyVisible, nowNanos);
    }

    private void renderLiveCleanupLocked(CleanupState state, boolean newlyVisible, long nowNanos) {
        String prefix = newlyVisible ? firstRowPrefix() : "\r";
        ConsoleUtils.renderRawRow(prefix, formatLiveCleanupRow(state, nowNanos));
        liveRowOpen = true;
        anyRowRendered = true;
    }

    private void renderCleanupCompletionLocked(CleanupState state, long removedFiles, long nowNanos) {
        if (state.visible()) {
            ConsoleUtils.renderRawRow("\r", formatCompletedCleanupRow(state, removedFiles, nowNanos));
            ConsoleUtils.emptyLine();
            liveRowOpen = false;
            anyRowRendered = true;
            return;
        }
        if (!reportingArguments.isColor() && state.nonColorNoticePrinted()) {
            ConsoleUtils.renderLine(formatCompletedCleanupRow(state, removedFiles, nowNanos));
            anyRowRendered = true;
        }
    }

    private String formatLiveCleanupRow(CleanupState state, long nowNanos) {
        String countCol = formatCountColumn(state.removedFiles(), state.removedFiles() == 1L ? "file" : "files");
        String elapsedCol = "%6s".formatted(formatDuration(nowNanos - state.startedAtNanos()));
        String fixed = progressBar.renderLive()
                + COLUMN_GAP + AnsiUtils.bold(padRight(CLEANUP_LABEL, SINGLE_PASS_WIDTH))
                + COLUMN_GAP + countCol
                + COLUMN_GAP + elapsedCol;
        int tailBudget = Math.min(Math.max(ConsoleUtils.getTerminalWidth() - RIGHT_MARGIN, 1)
                - ConsoleUtils.visibleLength(fixed) - COLUMN_GAP.length(), MAX_TAIL_WIDTH);
        String tail = tailBudget > 0 ? AnsiUtils.dim(truncatePath(state.folderLabel(), tailBudget)) : "";
        return tail.isEmpty() ? fixed : fixed + COLUMN_GAP + tail;
    }

    private String formatCompletedCleanupRow(CleanupState state, long removedFiles, long nowNanos) {
        String countCol = formatCountColumn(removedFiles, removedFiles == 1L ? "file" : "files");
        String elapsedCol = "%6s".formatted(formatDuration(nowNanos - state.startedAtNanos()));
        String core = AnsiUtils.bold(padRight(CLEANUP_LABEL, SINGLE_PASS_WIDTH))
                + COLUMN_GAP + countCol
                + COLUMN_GAP + elapsedCol
                + COLUMN_GAP + AnsiUtils.dim(truncatePath(state.folderLabel(), MAX_TAIL_WIDTH))
                + COLUMN_GAP + AnsiUtils.green(DONE_MARK);
        return reportingArguments.isColor()
                ? progressBar.renderFinalized(0L, 0L, 1L) + COLUMN_GAP + core
                : core;
    }

    private static String normalizeFolderLabel(String folderLabel) {
        return folderLabel == null || folderLabel.isBlank() ? "cats-report" : folderLabel.strip();
    }

    private void renderLiveStateLocked(LiveFrameState state, long nowNanos) {
        String liveRow = formatLiveRow(state, nowNanos);
        String prefix = liveRowOpen ? "\r" : firstRowPrefix();
        ConsoleUtils.renderRawRow(prefix, liveRow);
        liveRowOpen = true;
    }

    private String firstRowPrefix() {
        return System.lineSeparator();
    }

    private void renderPerPathSummary() {
        if (anyRowRendered) {
            ConsoleUtils.emptyLine();
            ConsoleUtils.emptyLine();
        }
        int maxPathWidth = observedPathIndices.keySet().stream().mapToInt(String::length).max().orElse(0);
        int columnWidth = Math.clamp(maxPathWidth, 12, Math.max(ConsoleUtils.getTerminalWidth() - 28, 12));
        observedPathIndices.keySet().forEach(path -> ConsoleUtils.renderLine(
                "  %s  %s  %s".formatted(
                        ConsoleStyleUtils.padVisible(ConsoleStyleUtils.pathTemplate(truncatePath(path, columnWidth)), columnWidth),
                        formatTabularCounters(executionStatisticsListener.getErrorsPerPath(path),
                                executionStatisticsListener.getWarnsPerPath(path), executionStatisticsListener.getSuccessPerPath(path)),
                        AnsiUtils.dim(DONE_MARK))));
    }

    private LiveFrameState buildLiveFrameState(String path, int pathIndex, String fuzzerAnsi, int totalConfiguredPaths) {
        int denominator = Math.max(totalConfiguredPaths, observedPathIndices.size());
        String fuzzerPlain = ConsoleUtils.stripAnsi(fuzzerAnsi).strip();
        long startedAt = activeWave == null ? scopeStartNanos : activeWave.startedAtNanos();
        return new LiveFrameState(path, pathIndex, denominator, fuzzerPlain, activeWave,
                currentScopeErrors(), currentScopeWarns(), currentScopeSuccess(), startedAt);
    }

    private String formatCompletedRow(int pathCount, String elapsed, ScopeCounts counts, boolean cancelled) {
        String unit = pathCount == 1 ? "path" : "paths";
        String countCol = formatCountColumn(pathCount, unit);
        String elapsedCol = "%6s".formatted(elapsed);
        return formatFinalRow(formatWaveColumn(activeWave), countCol, elapsedCol, counts,
                formatStatusMark(counts, cancelled));
    }

    private String formatGlobalRow(ScopeCounts counts) {
        long total = counts.total();
        String unit = total == 1 ? "test" : "tests";
        String countCol = formatCountColumn(total, unit);
        String elapsedCol = AnsiUtils.dim("%6s".formatted("—"));
        return formatFinalRow(AnsiUtils.bold(padRight("Global", SINGLE_PASS_WIDTH)),
                countCol, elapsedCol, counts, formatStatusMark(counts, false));
    }

    private static String formatCountColumn(long count, String unit) {
        return "%4s %-5s".formatted(formatCompactCount(count, 4), unit);
    }

    private static String formatStatusMark(ScopeCounts counts, boolean cancelled) {
        if (cancelled) {
            return AnsiUtils.yellow(CANCELLED_MARK);
        }
        return counts.errors() == 0 && counts.warns() == 0 ? AnsiUtils.green(DONE_MARK) : AnsiUtils.dim(DONE_MARK);
    }

    private String formatFinalRow(String labelCol, String countCol, String elapsedCol,
                                  ScopeCounts counts, String statusMark) {
        String countersCol = formatTabularCounters(counts.errors(), counts.warns(), counts.success());

        String core = labelCol
                + COLUMN_GAP + countCol
                + COLUMN_GAP + elapsedCol
                + COLUMN_GAP + countersCol
                + COLUMN_GAP + statusMark;
        if (!reportingArguments.isColor()) {
            return core;
        }
        return progressBar.renderFinalized(counts.errors(), counts.warns(), counts.success()) + COLUMN_GAP + core;
    }

    private String formatLiveRow(LiveFrameState state, long nowNanos) {
        String bar = progressBar.renderLive();
        String progressCol = "%4s/%-5s".formatted(
                formatCompactCount(state.pathIndex(), 4),
                formatCompactCount(state.denominator(), 5));
        String elapsedCol = "%6s".formatted(formatDuration(nowNanos - state.startedAtNanos()));
        String countersCol = formatTabularCounters(state.errors(), state.warns(), state.success());

        String fixedColumns = bar
                + COLUMN_GAP + formatWaveColumn(state.wave())
                + COLUMN_GAP + progressCol
                + COLUMN_GAP + elapsedCol
                + COLUMN_GAP + countersCol;

        int maxLineWidth = Math.max(ConsoleUtils.getTerminalWidth() - RIGHT_MARGIN, 1);
        int fixedWidth = ConsoleUtils.visibleLength(fixedColumns);
        if (fixedWidth > maxLineWidth) {
            return formatCompactNarrowLiveRow(bar, state, maxLineWidth);
        }
        int tailBudget = Math.min(maxLineWidth - fixedWidth - COLUMN_GAP.length(), MAX_TAIL_WIDTH);
        String tail = formatLiveTail(state.path(), state.fuzzerPlain(), tailBudget);
        return tail.isEmpty() ? fixedColumns : fixedColumns + COLUMN_GAP + tail;
    }

    private String formatCompactNarrowLiveRow(String bar, LiveFrameState state, int maxLineWidth) {
        String compactLabel = singlePassLabel.length() > 4 ? singlePassLabel.substring(0, 4) : singlePassLabel;
        String wave = state.wave() == null
                ? AnsiUtils.bold(compactLabel)
                : AnsiUtils.dim("%d/%d".formatted(state.wave().index(), state.wave().total()));
        String counter = AnsiUtils.dim("(%d/%d)".formatted(state.pathIndex(), state.denominator()));
        String stats = ExecutionStatisticsListener.formatResultCounts(state.errors(), state.warns(), state.success());
        String full = bar + " " + wave + " " + counter + " " + stats;
        if (ConsoleUtils.visibleLength(full) <= maxLineWidth) {
            return full;
        }
        String withoutWave = bar + " " + counter + " " + stats;
        if (ConsoleUtils.visibleLength(withoutWave) <= maxLineWidth) {
            return withoutWave;
        }
        String compact = wave + " " + counter + " " + stats;
        return ConsoleUtils.visibleLength(compact) <= maxLineWidth ? compact : counter + " " + stats;
    }

    private static String formatLiveTail(String path, String fuzzerPlain, int availableWidth) {
        if (availableWidth <= 0) {
            return "";
        }
        if (fuzzerPlain.isEmpty()) {
            return ConsoleStyleUtils.pathTemplate(truncatePath(path, availableWidth));
        }
        int fuzzerAllowance = fuzzerPlain.length() + COLUMN_GAP.length();
        int pathBudget = availableWidth - fuzzerAllowance;
        if (pathBudget > 0 && pathBudget >= Math.min(path.length(), ELLIPSIS_MIN_WIDTH)) {
            return ConsoleStyleUtils.pathTemplate(truncatePath(path, pathBudget)) + COLUMN_GAP + AnsiUtils.dim(fuzzerPlain);
        }
        return ConsoleStyleUtils.pathTemplate(truncatePath(path, availableWidth));
    }

    private String formatWaveColumn(WaveSnapshot wave) {
        if (wave == null) {
            return AnsiUtils.bold(padRight(truncateToWidth(singlePassLabel, SINGLE_PASS_WIDTH), SINGLE_PASS_WIDTH));
        }
        String indexTag = "%d/%d".formatted(wave.index(), wave.total());
        int nameBudget = Math.max(SINGLE_PASS_WIDTH - indexTag.length() - 1, 4);
        return AnsiUtils.dim(indexTag)
                + " " + AnsiUtils.bold(padRight(truncateToWidth(wave.name(), nameBudget), nameBudget));
    }

    private static String truncateToWidth(String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxWidth ? text : text.substring(0, maxWidth);
    }

    private static String formatTabularCounters(long errors, long warns, long success) {
        return formatStatCell(ERROR_MARK, errors, Ansi.Color.RED, ERROR_COL_WIDTH, true)
                + " " + formatStatCell(WARNING_MARK, warns, Ansi.Color.YELLOW, WARN_COL_WIDTH, true)
                + " " + formatStatCell(DONE_MARK, success, Ansi.Color.GREEN, SUCCESS_COL_WIDTH, false);
    }

    private static String formatStatCell(char prefix, long value, Ansi.Color color, int colWidth, boolean bold) {
        String formattedValue = formatCompactCount(value, colWidth - 2);
        String padded = padRight(prefix + " " + formattedValue, colWidth);
        if (value == 0L) {
            return AnsiUtils.dim(padded);
        }
        return bold ? AnsiUtils.boldColor(padded, color) : AnsiUtils.color(padded, color);
    }

    private static String formatCompactCount(long value, int maxDigits) {
        String raw = Long.toString(Math.max(0L, value));
        if (raw.length() <= maxDigits) {
            return raw;
        }
        if (value >= 1_000_000L) {
            double millions = value / 1_000_000.0;
            return millions >= 100.0
                    ? "%dM".formatted(Math.round(millions))
                    : String.format(Locale.ROOT, "%.1fM", millions);
        }
        return "%dk".formatted(Math.round(value / 1_000.0));
    }

    private static String padRight(String text, int width) {
        return text.length() >= width ? text : text + " ".repeat(width - text.length());
    }

    static String formatDuration(long elapsedNanos) {
        return ConsoleUtils.formatDurationMillis(Math.max(0L, elapsedNanos / NANOS_PER_MILLI));
    }

    private long currentScopeTotal() {
        return currentScopeErrors() + currentScopeWarns() + currentScopeSuccess();
    }

    private long currentScopeErrors() {
        long pathErrors = nonGlobalErrors();
        return activeWave == null ? pathErrors : Math.max(0L, pathErrors - activeWave.startErrors());
    }

    private long currentScopeWarns() {
        long pathWarns = nonGlobalWarns();
        return activeWave == null ? pathWarns : Math.max(0L, pathWarns - activeWave.startWarns());
    }

    private long currentScopeSuccess() {
        long pathSuccess = nonGlobalSuccess();
        return activeWave == null ? pathSuccess : Math.max(0L, pathSuccess - activeWave.startSuccess());
    }

    private long nonGlobalErrors() {
        return Math.max(0L, executionStatisticsListener.getErrors()
                - executionStatisticsListener.getErrorsPerPath(GLOBAL_PATH_KEY));
    }

    private long nonGlobalWarns() {
        return Math.max(0L, executionStatisticsListener.getWarns()
                - executionStatisticsListener.getWarnsPerPath(GLOBAL_PATH_KEY));
    }

    private long nonGlobalSuccess() {
        return Math.max(0L, executionStatisticsListener.getSuccess()
                - executionStatisticsListener.getSuccessPerPath(GLOBAL_PATH_KEY));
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
