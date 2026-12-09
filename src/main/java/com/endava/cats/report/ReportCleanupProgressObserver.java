package com.endava.cats.report;

import java.nio.file.Path;

/**
 * Receives lifecycle and progress callbacks while a report output directory is being cleaned.
 */
public interface ReportCleanupProgressObserver {
    /**
     * No-op observer used when progress reporting is not attached.
     */
    ReportCleanupProgressObserver NOOP = new ReportCleanupProgressObserver() {
    };

    /**
     * Called when foreground or awaited report directory cleanup begins.
     *
     * @param reportingPath the report directory being cleaned
     */
    default void onCleanupStarted(Path reportingPath) {
    }

    /**
     * Called periodically as old report files are removed.
     *
     * @param reportingPath the report directory being cleaned
     * @param removedFiles  cumulative count of files removed so far
     */
    default void onCleanupProgress(Path reportingPath, long removedFiles) {
    }

    /**
     * Called once cleanup completes (or stops).
     *
     * @param reportingPath the report directory that was cleaned
     * @param removedFiles  total number of files removed
     */
    default void onCleanupFinished(Path reportingPath, long removedFiles) {
    }
}
