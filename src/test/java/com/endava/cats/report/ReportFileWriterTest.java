package com.endava.cats.report;

import com.github.mustachejava.MustacheException;
import com.google.gson.Gson;
import com.google.gson.JsonIOException;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@QuarkusTest
class ReportFileWriterTest {
    @TempDir
    Path directory;
    private Path target;

    @BeforeEach
    void setup() {
        target = directory.resolve("report.json");
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "naïve Ünï", "猫の報告書", "😺 emoji", "lone \uD83D high", "lone \uDE3A low", "ends with \uD83D", ""})
    void shouldWriteTheSameBytesAsAnInMemoryReport(String text) throws Exception {
        ReportFileWriter.write(target, writer -> writer.write(text));

        assertThat(Files.readAllBytes(target)).isEqualTo(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void shouldKeepSurrogatePairsSplitBetweenWrites() throws Exception {
        String text = "x".repeat(8191) + "😺".repeat(5000);

        ReportFileWriter.write(target, writer -> {
            for (char character : text.toCharArray()) {
                writer.write(character);
            }
        });

        assertThat(Files.readString(target)).isEqualTo(text);
    }

    @Test
    void shouldReplaceAnExistingReportAndLeaveNoTemporaryFile() throws Exception {
        Files.writeString(target, "a previous and much longer report");

        ReportFileWriter.write(target, writer -> writer.write("new"));

        assertThat(target).hasContent("new");
        assertThat(files()).containsExactly("report.json");
    }

    @Test
    void shouldUseTheSamePermissionsAsOtherReportFiles() throws Exception {
        Path reference = Files.writeString(directory.resolve("reference"), "x");

        ReportFileWriter.write(target, writer -> writer.write("x"));

        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            assertThat(Files.getPosixFilePermissions(target)).isEqualTo(Files.getPosixFilePermissions(reference));
        }
    }

    static Stream<Throwable> failures() {
        return Stream.of(new IOException("disk full"), new IllegalStateException("broken"), new OutOfMemoryError("heap"));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void shouldLeaveNothingBehindWhenWritingFailsHalfway(Throwable failure) throws Exception {
        assertThatThrownBy(() -> writeHalfAndFail(failure)).isSameAs(failure);

        assertThat(files()).isEmpty();
    }

    @Test
    void shouldKeepThePreviousReportWhenWritingFailsHalfway() throws Exception {
        Files.writeString(target, "previous");

        assertThatThrownBy(() -> writeHalfAndFail(new IOException("disk full"))).isInstanceOf(IOException.class);

        assertThat(target).hasContent("previous");
        assertThat(files()).containsExactly("report.json");
    }

    @Test
    void shouldReportTheOriginalFailureWhenTheTemporaryFileCannotBeRemoved() throws Exception {
        Path blocked = Files.createDirectories(directory.resolve("report.json.tmp").resolve("blocked"));

        assertThatThrownBy(() -> ReportFileWriter.write(target, writer -> writer.write("x")))
                .isInstanceOf(IOException.class).isNotInstanceOf(DirectoryNotEmptyException.class);

        assertThat(blocked).exists();
    }

    static Stream<RuntimeException> wrappedFailures() {
        IOException cause = new IOException("disk full");
        return Stream.of(new JsonIOException(cause), new MustacheException("render", cause),
                new MustacheException("outer", new MustacheException("inner", cause)), new UncheckedIOException(cause));
    }

    @ParameterizedTest
    @MethodSource("wrappedFailures")
    void shouldReportWriteErrorsWrappedByTheSerializersAsIoErrors(RuntimeException failure) throws Exception {
        assertThatThrownBy(() -> writeHalfAndFail(failure)).isInstanceOf(IOException.class).hasMessage("disk full");

        assertThat(files()).isEmpty();
    }

    @Test
    void shouldStreamGsonContent() throws Exception {
        List<String> values = List.of("é", "猫", "</script>");

        ReportFileWriter.write(target, writer -> new Gson().toJson(values, writer));

        assertThat(target).hasContent(new Gson().toJson(values));
    }

    private void writeHalfAndFail(Throwable failure) throws IOException {
        ReportFileWriter.write(target, writer -> {
            writer.write("half of the report".repeat(10_000));
            switch (failure) {
                case IOException exception -> throw exception;
                case RuntimeException exception -> throw exception;
                case Error error -> throw error;
                default -> throw new AssertionError(failure);
            }
        });
    }

    private List<String> files() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }
}
