package com.endava.cats.report;

import org.apache.commons.lang3.exception.ExceptionUtils;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Streams a report file to disk, so that its size is not limited by the available memory.
 */
final class ReportFileWriter {
    private static final String TEMPORARY_SUFFIX = ".tmp";

    private ReportFileWriter() {
        // Utility class, no instantiation allowed
    }

    /**
     * Writes UTF-8 content to a temporary file next to the target and moves it to the final name once complete.
     * A failure leaves the target untouched and removes the temporary file.
     *
     * @param target  the report file
     * @param content writes the content of the report
     * @throws IOException if the report cannot be written, including when a serializer wrapped the original error
     */
    static void write(Path target, ReportContent content) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName() + TEMPORARY_SUFFIX);
        try {
            writeContent(temporary, content);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (RuntimeException e) {
            IOException cause = ExceptionUtils.throwableOfType(e, IOException.class);
            if (cause != null) {
                throw cause;
            }
            throw e;
        } finally {
            deleteTemporaryFile(temporary);
        }
    }

    private static void deleteTemporaryFile(Path temporary) {
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException _) {
            // best effort, so that a failed removal does not hide the original error
        }
    }

    private static void writeContent(Path file, ReportContent content) throws IOException {
        // Files.newBufferedWriter rejects unpaired surrogates, which fuzzed values can contain
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(file), StandardCharsets.UTF_8))) {
            content.writeTo(writer);
        }
    }

    /** Writes the content of a report file. */
    @FunctionalInterface
    interface ReportContent {
        void writeTo(Writer writer) throws IOException;
    }
}
