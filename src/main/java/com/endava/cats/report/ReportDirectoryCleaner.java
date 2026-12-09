package com.endava.cats.report;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

/**
 * Cleans previous CATS report files quickly and safely across local disks, Windows locks, and Docker bind mounts.
 * <p>
 * Strategy:
 * <ul>
 *     <li>Small directories ({@code <= 256} entries): deleted synchronously in-place in under a few milliseconds.</li>
 *     <li>Large directories: atomically moved aside to a sibling staging folder so fuzzing starts immediately while
 *     a bounded worker pool removes old files in the background (restoring any non-{@code assets} subdirectories).</li>
 *     <li>Fallback: if atomic move is unavailable (e.g. Docker bind mount {@code EBUSY}/{@code EXDEV}, read-only parent,
 *     symlinked report path, or Windows open handle), seamlessly falls back to parallel in-place deletion with live
 *     progress callbacks.</li>
 * </ul>
 */
final class ReportDirectoryCleaner {
    static final int DEFAULT_SMALL_DIRECTORY_THRESHOLD = 256;
    static final String STAGING_PREFIX = ".cats-cleanup-";
    private static final String ASSETS_DIR_NAME = "assets";
    private static final int BATCH_SIZE = 256;
    private static final int DEFAULT_WORKER_COUNT = Math.clamp(Runtime.getRuntime().availableProcessors(), 2, 8);
    private static final long PROGRESS_NOTIFY_MASK = 63L;
    private static final long AWAIT_POLL_MILLIS = 80L;
    private static final long STALE_STAGING_MIN_AGE_MILLIS = TimeUnit.MINUTES.toMillis(10);
    private static final AtomicLong STAGING_SEQUENCE = new AtomicLong();
    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();

    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ReportDirectoryCleaner.class);
    private final int smallDirectoryThreshold;
    private final int workerCount;
    private final DirectoryMover directoryMover;
    private final AtomicReference<PendingCleanup> pendingCleanup = new AtomicReference<>();

    @FunctionalInterface
    interface DirectoryMover {
        void move(Path source, Path target) throws IOException;
    }

    private record PendingCleanup(Path reportingPath, AtomicLong removedFiles, CompletableFuture<Void> completion) {
    }

    private record CleanupContext(Path restoreSubdirsTarget, AtomicLong removedFiles, LongConsumer onProgress,
                                  boolean failOnError, AtomicReference<IOException> firstFailure) {
        static CleanupContext forInPlace(AtomicLong removedFiles, LongConsumer onProgress) {
            return new CleanupContext(null, removedFiles, onProgress, true, new AtomicReference<>());
        }

        static CleanupContext forStaging(Path restoreSubdirsTarget, AtomicLong removedFiles) {
            return new CleanupContext(restoreSubdirsTarget, removedFiles, _ -> {
            }, false, new AtomicReference<>());
        }
    }

    ReportDirectoryCleaner() {
        this(DEFAULT_SMALL_DIRECTORY_THRESHOLD, DEFAULT_WORKER_COUNT, ReportDirectoryCleaner::atomicMove);
    }

    ReportDirectoryCleaner(int smallDirectoryThreshold, int workerCount, DirectoryMover directoryMover) {
        this.smallDirectoryThreshold = Math.max(0, smallDirectoryThreshold);
        this.workerCount = Math.clamp(workerCount, 1, 16);
        this.directoryMover = directoryMover;
    }

    void clean(Path reportingPath, ReportCleanupProgressObserver observer) throws IOException {
        Path normalized = reportingPath.toAbsolutePath().normalize();
        if (!Files.exists(normalized) || !Files.isDirectory(normalized)) {
            return;
        }
        List<Path> initialEntries = peekEntries(normalized, smallDirectoryThreshold + 1);
        if (initialEntries.size() <= smallDirectoryThreshold) {
            deleteSmallBatchInPlace(initialEntries);
            return;
        }
        if (tryAtomicRenameAndCleanAsync(reportingPath, normalized)) {
            return;
        }
        cleanInPlaceParallel(reportingPath, normalized, safeObserver(observer));
    }

    void awaitPendingCleanup(ReportCleanupProgressObserver observer) {
        PendingCleanup pending = pendingCleanup.getAndSet(null);
        if (pending == null || pending.completion().isDone() || Thread.currentThread().isInterrupted()) {
            return;
        }
        ReportCleanupProgressObserver safe = safeObserver(observer);
        safe.onCleanupStarted(pending.reportingPath());
        try {
            waitForCompletion(pending, safe);
        } finally {
            safe.onCleanupFinished(pending.reportingPath(), pending.removedFiles().get());
        }
    }

    boolean hasPendingCleanup() {
        PendingCleanup pending = pendingCleanup.get();
        return pending != null && !pending.completion().isDone();
    }

    private void waitForCompletion(PendingCleanup pending, ReportCleanupProgressObserver observer) {
        while (!pending.completion().isDone()) {
            try {
                pending.completion().get(AWAIT_POLL_MILLIS, TimeUnit.MILLISECONDS);
                return;
            } catch (TimeoutException _) {
                observer.onCleanupProgress(pending.reportingPath(), pending.removedFiles().get());
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException e) {
                logger.debug("Background report directory cleanup completed with error: {}", e.getMessage());
                return;
            }
        }
    }

    private List<Path> peekEntries(Path directory, int limit) throws IOException {
        List<Path> entries = new ArrayList<>(Math.min(limit, 512));
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path entry : stream) {
                entries.add(entry);
                if (entries.size() >= limit) {
                    break;
                }
            }
        }
        return entries;
    }

    private void deleteSmallBatchInPlace(List<Path> entries) throws IOException {
        for (Path entry : entries) {
            if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(entry);
            }
        }
    }

    private boolean tryAtomicRenameAndCleanAsync(Path displayPath, Path normalized) {
        if (!canAttemptAtomicRename(normalized)) {
            return false;
        }
        Path stagingDir = buildStagingPath(normalized);
        if (!moveToStaging(normalized, stagingDir)) {
            return false;
        }
        if (!recreateReportDirectory(normalized, stagingDir)) {
            return false;
        }
        scheduleAsyncCleanup(displayPath, normalized, stagingDir);
        return true;
    }

    private boolean canAttemptAtomicRename(Path normalized) {
        Path parent = normalized.getParent();
        if (parent == null || Files.isSymbolicLink(normalized)) {
            return false;
        }
        return !normalized.equals(Path.of("").toAbsolutePath().normalize());
    }

    private Path buildStagingPath(Path normalized) {
        String folderName = normalized.getFileName().toString();
        String uniqueSuffix = System.nanoTime() + "-" + STAGING_SEQUENCE.incrementAndGet();
        return normalized.getParent().resolve(STAGING_PREFIX + folderName + "-" + uniqueSuffix);
    }

    private boolean moveToStaging(Path source, Path stagingDir) {
        try {
            directoryMover.move(source, stagingDir);
            return true;
        } catch (IOException e) {
            logger.debug("Atomic rename of {} unavailable ({}); falling back to parallel in-place cleanup",
                    source, e.getMessage());
            return false;
        }
    }

    private boolean recreateReportDirectory(Path normalized, Path stagingDir) {
        try {
            Files.createDirectories(normalized);
            return true;
        } catch (IOException e) {
            logger.debug("Failed to recreate {} after atomic move ({}); restoring directory", normalized, e.getMessage());
            rollbackStagingMove(stagingDir, normalized);
            return false;
        }
    }

    private void rollbackStagingMove(Path stagingDir, Path original) {
        try {
            directoryMover.move(stagingDir, original);
        } catch (IOException rollbackError) {
            logger.debug("Unable to restore staging directory {} back to {}: {}", stagingDir, original, rollbackError.getMessage());
        }
    }

    private void scheduleAsyncCleanup(Path displayPath, Path normalized, Path stagingDir) {
        AtomicLong removedFiles = new AtomicLong();
        CompletableFuture<Void> task = CompletableFuture.runAsync(
                () -> runBackgroundStagingCleanup(normalized, stagingDir, removedFiles),
                ReportDirectoryCleaner::startDaemonThread);
        pendingCleanup.getAndUpdate(previous -> mergePending(previous, new PendingCleanup(displayPath, removedFiles, task)));
    }

    private static PendingCleanup mergePending(PendingCleanup previous, PendingCleanup current) {
        if (previous == null || previous.completion().isDone()) {
            return current;
        }
        CompletableFuture<Void> combined = CompletableFuture.allOf(previous.completion(), current.completion());
        return new PendingCleanup(current.reportingPath(), current.removedFiles(), combined);
    }

    private void runBackgroundStagingCleanup(Path restoreTarget, Path stagingDir, AtomicLong removedFiles) {
        try {
            deleteDirectoryContentsParallel(stagingDir, CleanupContext.forStaging(restoreTarget, removedFiles));
            Files.deleteIfExists(stagingDir);
            sweepStaleStagingDirectories(restoreTarget, stagingDir);
        } catch (IOException e) {
            logger.debug("Background cleanup of {} finished with warning: {}", stagingDir, e.getMessage());
        }
    }

    private void sweepStaleStagingDirectories(Path restoreTarget, Path currentStagingDir) {
        Path parent = restoreTarget.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            return;
        }
        String prefix = STAGING_PREFIX + restoreTarget.getFileName().toString() + "-";
        long cutoffMillis = System.currentTimeMillis() - STALE_STAGING_MIN_AGE_MILLIS;
        try (DirectoryStream<Path> siblings = Files.newDirectoryStream(parent, prefix + "*")) {
            for (Path candidate : siblings) {
                if (!candidate.equals(currentStagingDir) && isStaleStagingDirectory(candidate, cutoffMillis)) {
                    deleteDirectoryContentsParallel(candidate, CleanupContext.forStaging(restoreTarget, new AtomicLong()));
                    Files.deleteIfExists(candidate);
                }
            }
        } catch (IOException e) {
            logger.debug("Skipping stale cleanup sweep in {}: {}", parent, e.getMessage());
        }
    }

    private static boolean isStaleStagingDirectory(Path candidate, long cutoffMillis) {
        try {
            if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            FileTime modified = Files.getLastModifiedTime(candidate, LinkOption.NOFOLLOW_LINKS);
            return modified.toMillis() < cutoffMillis;
        } catch (IOException _) {
            return false;
        }
    }

    private void cleanInPlaceParallel(Path displayPath, Path normalized, ReportCleanupProgressObserver observer) throws IOException {
        AtomicLong removedFiles = new AtomicLong();
        observer.onCleanupStarted(displayPath);
        try {
            CleanupContext context = CleanupContext.forInPlace(removedFiles,
                    count -> observer.onCleanupProgress(displayPath, count));
            deleteDirectoryContentsParallel(normalized, context);
        } finally {
            observer.onCleanupFinished(displayPath, removedFiles.get());
        }
    }

    private void deleteDirectoryContentsParallel(Path directory, CleanupContext context) throws IOException {
        List<Path> batch = new ArrayList<>(BATCH_SIZE);
        Semaphore inFlight = new Semaphore(workerCount * 2);

        try (ExecutorService pool = Executors.newFixedThreadPool(workerCount, daemonThreadFactory());
             DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path entry : stream) {
                batch.add(entry);
                if (batch.size() >= BATCH_SIZE) {
                    submitBatch(pool, inFlight, List.copyOf(batch), context);
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) {
                submitBatch(pool, inFlight, List.copyOf(batch), context);
            }
        }
        if (context.failOnError() && context.firstFailure().get() != null) {
            throw context.firstFailure().get();
        }
    }

    private void submitBatch(ExecutorService pool, Semaphore inFlight, List<Path> batch, CleanupContext context) {
        if (!acquirePermit(inFlight)) {
            return;
        }
        pool.execute(() -> {
            try {
                processBatch(batch, context);
            } finally {
                inFlight.release();
            }
        });
    }

    private static boolean acquirePermit(Semaphore inFlight) {
        try {
            inFlight.acquire();
            return true;
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void processBatch(List<Path> batch, CleanupContext context) {
        for (Path entry : batch) {
            if (context.failOnError() && context.firstFailure().get() != null) {
                return;
            }
            processEntry(entry, context);
        }
    }

    private void processEntry(Path entry, CleanupContext context) {
        try {
            if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                handleSubdirectory(entry, context.restoreSubdirsTarget(), context.removedFiles());
            } else if (Files.deleteIfExists(entry)) {
                long count = context.removedFiles().incrementAndGet();
                if ((count & PROGRESS_NOTIFY_MASK) == 0L) {
                    context.onProgress().accept(count);
                }
            }
        } catch (IOException e) {
            if (context.failOnError()) {
                context.firstFailure().compareAndSet(null, e);
            } else {
                logger.debug("Skipping entry {} during background cleanup: {}", entry, e.getMessage());
            }
        }
    }

    private void handleSubdirectory(Path subDir, Path restoreSubdirsTarget, AtomicLong removedFiles) throws IOException {
        if (restoreSubdirsTarget == null) {
            return;
        }
        if (ASSETS_DIR_NAME.equals(subDir.getFileName().toString())) {
            deleteRecursively(subDir, removedFiles);
            return;
        }
        Path destination = restoreSubdirsTarget.resolve(subDir.getFileName());
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(subDir, destination);
        }
    }

    private void deleteRecursively(Path directory, AtomicLong removedFiles) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    deleteRecursively(child, removedFiles);
                } else if (Files.deleteIfExists(child)) {
                    removedFiles.incrementAndGet();
                }
            }
        }
        Files.deleteIfExists(directory);
    }

    private static void atomicMove(Path source, Path target) throws IOException {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
    }

    private static ReportCleanupProgressObserver safeObserver(ReportCleanupProgressObserver observer) {
        return observer != null ? observer : ReportCleanupProgressObserver.NOOP;
    }

    private static void startDaemonThread(Runnable runnable) {
        daemonThreadFactory().newThread(runnable).start();
    }

    private static ThreadFactory daemonThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable, "cats-report-cleaner-" + THREAD_SEQUENCE.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
