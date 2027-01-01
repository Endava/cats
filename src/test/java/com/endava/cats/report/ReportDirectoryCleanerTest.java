package com.endava.cats.report;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@QuarkusTest
class ReportDirectoryCleanerTest {

    @Test
    void shouldCleanSmallDirectoryInPlaceWithoutCreatingStagingFolder(@TempDir Path tempDir) throws Exception {
        Path reportDir = Files.createDirectory(tempDir.resolve("cats-report"));
        populateFiles(reportDir, 10);
        Path preservedSubdir = Files.createDirectory(reportDir.resolve("1700000000000"));
        Files.writeString(preservedSubdir.resolve("index.html"), "old timestamped report");

        AtomicBoolean moveCalled = new AtomicBoolean(false);
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(256, 4, (src, dst) -> {
            moveCalled.set(true);
            Files.move(src, dst);
        });

        cleaner.clean(reportDir, ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(moveCalled).isFalse();
        Assertions.assertThat(listTopLevelNames(reportDir)).containsExactly("1700000000000");
        Assertions.assertThat(preservedSubdir.resolve("index.html")).exists();
        Assertions.assertThat(listStagingDirs(tempDir)).isEmpty();
    }

    @Test
    void shouldAtomicallyRenameLargeDirectoryAndCleanAsynchronouslyWhilePreservingNonAssetsSubdirs(@TempDir Path tempDir) throws Exception {
        Path reportDir = Files.createDirectory(tempDir.resolve("cats-report"));
        populateFiles(reportDir, 300);
        Path assetsDir = Files.createDirectory(reportDir.resolve("assets"));
        Files.writeString(assetsDir.resolve("logo.svg"), "<svg/>");
        Path timestampedDir = Files.createDirectory(reportDir.resolve("1700000000000"));
        Files.writeString(timestampedDir.resolve("summary.json"), "{}");

        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(20, 4, Files::move);

        cleaner.clean(reportDir, ReportCleanupProgressObserver.NOOP);

        // New files can be written immediately right after clean() returns
        Path freshFile = reportDir.resolve("Test1.json");
        Files.writeString(freshFile, "{\"id\":\"Test 1\"}");

        cleaner.awaitPendingCleanup(ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(freshFile).exists();
        Assertions.assertThat(reportDir.resolve("1700000000000").resolve("summary.json")).exists();
        Assertions.assertThat(reportDir.resolve("assets")).doesNotExist();
        Assertions.assertThat(listTopLevelNames(reportDir)).containsExactlyInAnyOrder("Test1.json", "1700000000000");
        Assertions.assertThat(listStagingDirs(tempDir)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"EBUSY", "EXDEV", "EACCES"})
    void shouldFallbackToParallelInPlaceCleanupWhenAtomicMoveFailsLikeDockerBindMount(String errorKind, @TempDir Path tempDir) throws Exception {
        Path reportDir = Files.createDirectory(tempDir.resolve("cats-report"));
        populateFiles(reportDir, 220);
        Path preservedSubdir = Files.createDirectory(reportDir.resolve("custom-subdir"));
        Files.writeString(preservedSubdir.resolve("keep.txt"), "keep");

        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(20, 4, (src, dst) -> {
            throw switch (errorKind) {
                case "EBUSY" -> new FileSystemException(src.toString(), dst.toString(), "Device or resource busy");
                case "EXDEV" -> new AtomicMoveNotSupportedException(src.toString(), dst.toString(), "Cross-device link");
                default -> new AccessDeniedException(src.toString(), dst.toString(), "Read-only parent");
            };
        });

        AtomicInteger startedCount = new AtomicInteger();
        AtomicInteger progressCalls = new AtomicInteger();
        AtomicLong finishedRemoved = new AtomicLong(-1);
        ReportCleanupProgressObserver observer = new ReportCleanupProgressObserver() {
            @Override
            public void onCleanupStarted(Path reportingPath) {
                startedCount.incrementAndGet();
            }

            @Override
            public void onCleanupProgress(Path reportingPath, long removedFiles) {
                progressCalls.incrementAndGet();
            }

            @Override
            public void onCleanupFinished(Path reportingPath, long removedFiles) {
                finishedRemoved.set(removedFiles);
            }
        };

        cleaner.clean(reportDir, observer);

        Assertions.assertThat(startedCount).hasValue(1);
        Assertions.assertThat(progressCalls.get()).isGreaterThan(0);
        Assertions.assertThat(finishedRemoved).hasValue(220L);
        Assertions.assertThat(listTopLevelNames(reportDir)).containsExactly("custom-subdir");
        Assertions.assertThat(preservedSubdir.resolve("keep.txt")).exists();
        Assertions.assertThat(listStagingDirs(tempDir)).isEmpty();
    }

    @Test
    void shouldFallbackToInPlaceCleanupWhenReportPathIsSymlink(@TempDir Path tempDir) throws Exception {
        Path realTarget = Files.createDirectory(tempDir.resolve("mounted-target"));
        populateFiles(realTarget, 50);
        Path preservedSubdir = Files.createDirectory(realTarget.resolve("history"));
        Path symlink = tempDir.resolve("cats-report");
        try {
            Files.createSymbolicLink(symlink, realTarget);
        } catch (UnsupportedOperationException | IOException e) {
            Assumptions.assumeTrue(false, "Symbolic links not supported in this environment: " + e.getMessage());
        }

        AtomicBoolean moveCalled = new AtomicBoolean(false);
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(10, 4, (src, dst) -> {
            moveCalled.set(true);
            Files.move(src, dst);
        });

        cleaner.clean(symlink, ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(moveCalled).isFalse();
        Assertions.assertThat(Files.isSymbolicLink(symlink)).isTrue();
        Assertions.assertThat(listTopLevelNames(realTarget)).containsExactly("history");
        Assertions.assertThat(preservedSubdir).exists();
    }

    @Test
    void shouldSweepStaleStagingDirectoriesButKeepRecentOnes(@TempDir Path tempDir) throws Exception {
        Path reportDir = Files.createDirectory(tempDir.resolve("cats-report"));
        populateFiles(reportDir, 40);

        Path staleStaging = Files.createDirectory(tempDir.resolve(ReportDirectoryCleaner.STAGING_PREFIX + "cats-report-old"));
        Files.writeString(staleStaging.resolve("Test1.json"), "{}");
        Files.setLastModifiedTime(staleStaging, FileTime.from(Instant.now().minus(30, ChronoUnit.MINUTES)));

        Path recentStaging = Files.createDirectory(tempDir.resolve(ReportDirectoryCleaner.STAGING_PREFIX + "cats-report-fresh"));
        Files.writeString(recentStaging.resolve("Test2.json"), "{}");

        Path matchingFile = Files.writeString(
                tempDir.resolve(ReportDirectoryCleaner.STAGING_PREFIX + "cats-report-unrelated"), "keep");
        Files.setLastModifiedTime(matchingFile, FileTime.from(Instant.now().minus(30, ChronoUnit.MINUTES)));

        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(10, 2, Files::move);
        cleaner.clean(reportDir, ReportCleanupProgressObserver.NOOP);
        cleaner.awaitPendingCleanup(ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(staleStaging).doesNotExist();
        Assertions.assertThat(recentStaging).exists();
        Assertions.assertThat(matchingFile).hasContent("keep");
    }

    @Test
    void shouldIgnoreAnAbsentReportDirectoryAndPreserveARegularFile(@TempDir Path tempDir) throws IOException {
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner();
        Path regularFile = Files.writeString(tempDir.resolve("reserved"), "preserve");
        Path missing = tempDir.resolve("missing");

        cleaner.clean(missing, null);
        cleaner.clean(regularFile, null);
        cleaner.awaitPendingCleanup(null);

        Assertions.assertThat(missing).doesNotExist();
        Assertions.assertThat(regularFile).hasContent("preserve");
        Assertions.assertThat(cleaner.hasPendingCleanup()).isFalse();
    }

    @Test
    void shouldRestoreTheReportDirectoryIfRecreationAfterRenameFails(@TempDir Path tempDir) throws IOException {
        Path report = Files.createDirectory(tempDir.resolve("report"));
        Path history = Files.createDirectory(report.resolve("history"));
        Files.writeString(history.resolve("saved.json"), "{}");
        populateFiles(report, 65);

        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(1, 1, (from, to) -> {
            if (from.equals(report)) {
                Files.move(from, to);
                Files.writeString(from, "temporarily prevents the directory from being recreated");
            } else {
                Files.delete(to);
                Files.move(from, to);
            }
        });

        cleaner.clean(report, null);

        Assertions.assertThat(listTopLevelNames(report)).containsExactly("history");
        Assertions.assertThat(history.resolve("saved.json")).hasContent("{}");
        Assertions.assertThat(cleaner.hasPendingCleanup()).isFalse();
        Assertions.assertThat(listStagingDirs(tempDir)).isEmpty();
    }

    @Test
    void shouldCleanNestedAssetsAndPreserveHistoryAfterStaging(@TempDir Path tempDir)
            throws IOException {
        Path report = Files.createDirectory(tempDir.resolve("report"));
        Path asset = Files.createDirectories(report.resolve("assets/icons"));
        Files.writeString(asset.resolve("icon.svg"), "<svg/>");
        Path history = Files.createDirectory(report.resolve("history"));
        Files.writeString(history.resolve("saved.json"), "{}");
        populateFiles(report, ReportDirectoryCleaner.DEFAULT_SMALL_DIRECTORY_THRESHOLD + 1);
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner();

        cleaner.clean(report, ReportCleanupProgressObserver.NOOP);
        cleaner.awaitPendingCleanup(ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(history.resolve("saved.json")).hasContent("{}");
        Assertions.assertThat(asset).doesNotExist();
        Assertions.assertThat(listStagingDirs(tempDir)).isEmpty();
    }

    @Test
    void shouldPreserveNewHistoryAndLeaveStagedHistoryIfRestorationWouldOverwriteIt(@TempDir Path tempDir)
            throws IOException {
        Path report = Files.createDirectory(tempDir.resolve("report"));
        Path history = Files.createDirectory(report.resolve("history"));
        Files.writeString(history.resolve("saved.json"), "old");
        populateFiles(report, 2);
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(1, 1, (from, to) -> {
            Files.move(from, to);
            Files.createDirectories(history);
            Files.writeString(history.resolve("saved.json"), "new");
        });

        cleaner.clean(report, ReportCleanupProgressObserver.NOOP);
        cleaner.awaitPendingCleanup(ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(history.resolve("saved.json")).hasContent("new");
        Assertions.assertThat(listStagingDirs(tempDir)).singleElement().satisfies(staging -> {
            Assertions.assertThat(staging.resolve("history/saved.json")).hasContent("old");
            Assertions.assertThat(staging.resolve("Test1.json")).doesNotExist();
        });
    }

    @Test
    void shouldLeaveFilesInPlaceWhenTheCallerIsAlreadyInterrupted(@TempDir Path tempDir) throws Exception {
        Path report = Files.createDirectory(tempDir.resolve("report"));
        populateFiles(report, 3);
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(1, 1, (from, to) -> {
            throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), "mount");
        });
        FutureTask<Boolean> cleanup = new FutureTask<>(() -> {
            Thread.currentThread().interrupt();
            cleaner.clean(report, ReportCleanupProgressObserver.NOOP);
            return Thread.currentThread().isInterrupted();
        });

        Thread.ofVirtual().start(cleanup);

        Assertions.assertThat(cleanup.get(5, TimeUnit.SECONDS)).isTrue();
        Assertions.assertThat(listTopLevelNames(report)).containsExactlyInAnyOrder("Test0.json", "Test1.json", "Test2.json");
    }

    @Test
    void shouldKeepArchivedReportsRecoverableWhenRollbackCannotRestoreTheOriginalPath(@TempDir Path tempDir)
            throws IOException {
        Path report = Files.createDirectory(tempDir.resolve("report"));
        populateFiles(report, 2);
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(1, 1, (from, to) -> {
            if (from.equals(report)) {
                Files.move(from, to);
                Files.writeString(from, "blocking file");
            } else {
                throw new AccessDeniedException(to.toString());
            }
        });

        Assertions.assertThatIOException().isThrownBy(() -> cleaner.clean(report, null));

        Assertions.assertThat(report).hasContent("blocking file");
        List<Path> staging = listStagingDirs(tempDir);
        Assertions.assertThat(staging).hasSize(1);
        Assertions.assertThat(listTopLevelNames(staging.getFirst())).containsExactlyInAnyOrder("Test0.json", "Test1.json");
    }

    @Test
    void shouldHandlePendingWaitProgressInterruptionFailureAndMerging(@TempDir Path tempDir) throws Exception {
        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(1, 2, Files::move);
        Path report = Files.createDirectory(tempDir.resolve("report-merge"));
        populateFiles(report, 10);

        CompletableFuture<Void> slowFirst = new CompletableFuture<>();
        CompletableFuture<Void> slowSecond = new CompletableFuture<>();
        var progressCalls = new AtomicInteger();
        var startedCount = new AtomicInteger();
        var finishedCount = new AtomicInteger();
        ReportCleanupProgressObserver observer = new ReportCleanupProgressObserver() {
            @Override
            public void onCleanupStarted(Path reportingPath) {
                startedCount.incrementAndGet();
            }

            @Override
            public void onCleanupProgress(Path reportingPath, long removedFiles) {
                if (progressCalls.incrementAndGet() >= 1) {
                    slowFirst.complete(null);
                    slowSecond.complete(null);
                }
            }

            @Override
            public void onCleanupFinished(Path reportingPath, long removedFiles) {
                finishedCount.incrementAndGet();
            }
        };

        var ctor = Class.forName("com.endava.cats.report.ReportDirectoryCleaner$PendingCleanup").getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        Object firstPending = ctor.newInstance(report, new AtomicLong(1), slowFirst);
        Object secondPending = ctor.newInstance(report, new AtomicLong(2), slowSecond);
        Object merged = ReflectionTestUtils.invokeMethod(
                ReportDirectoryCleaner.class, "mergePending", firstPending, secondPending);
        ((AtomicReference<Object>) ReflectionTestUtils.getField(cleaner, "pendingCleanup"))
                .set(merged);

        Assertions.assertThat(cleaner.hasPendingCleanup()).isTrue();
        cleaner.awaitPendingCleanup(observer);
        Assertions.assertThat(startedCount.get()).isEqualTo(1);
        Assertions.assertThat(progressCalls.get()).isGreaterThanOrEqualTo(1);
        Assertions.assertThat(finishedCount.get()).isEqualTo(1);

        CompletableFuture<Void> failed = CompletableFuture.failedFuture(new IOException("boom"));
        Object failedPending = ctor.newInstance(report, new AtomicLong(0), failed);
        ((AtomicReference<Object>) ReflectionTestUtils.getField(cleaner, "pendingCleanup"))
                .set(failedPending);
        Assertions.assertThatCode(() -> cleaner.awaitPendingCleanup(ReportCleanupProgressObserver.NOOP)).doesNotThrowAnyException();

        CompletableFuture<Void> blocked = new CompletableFuture<>();
        Object blockedPending = ctor.newInstance(report, new AtomicLong(0), blocked);
        Thread waiter = Thread.ofVirtual().start(() -> ReflectionTestUtils.invokeMethod(
                cleaner, "waitForCompletion", blockedPending, ReportCleanupProgressObserver.NOOP));
        waiter.interrupt();
        waiter.join(2000);
        Assertions.assertThat(waiter.isAlive()).isFalse();
    }

    private static void populateFiles(Path directory, int count) throws IOException {
        for (int i = 0; i < count; i++) {
            Files.writeString(directory.resolve("Test" + i + ".json"), "{}");
        }
    }

    private static List<String> listTopLevelNames(Path directory) throws IOException {
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path entry : stream) {
                names.add(entry.getFileName().toString());
            }
        }
        return names;
    }

    private static List<Path> listStagingDirs(Path parent) throws IOException {
        List<Path> staging = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent, ReportDirectoryCleaner.STAGING_PREFIX + "*")) {
            for (Path entry : stream) {
                staging.add(entry);
            }
        }
        return staging;
    }
}
