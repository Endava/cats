package com.endava.cats.report;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(20, 4, (src, dst) -> Files.move(src, dst));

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

        ReportDirectoryCleaner cleaner = new ReportDirectoryCleaner(10, 2, (src, dst) -> Files.move(src, dst));
        cleaner.clean(reportDir, ReportCleanupProgressObserver.NOOP);
        cleaner.awaitPendingCleanup(ReportCleanupProgressObserver.NOOP);

        Assertions.assertThat(staleStaging).doesNotExist();
        Assertions.assertThat(recentStaging).exists();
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
