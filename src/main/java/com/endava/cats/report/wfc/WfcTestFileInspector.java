package com.endava.cats.report.wfc;

import com.endava.cats.model.CatsTestCase;
import com.endava.cats.util.JsonUtils;

import java.io.BufferedReader;
import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * Inspects saved {@code TestN.json} files for {@link WfcReportBuilder} without double-reading or
 * allocating line-split arrays: counts newline bytes via a small reusable buffer, and deserializes
 * {@link CatsTestCase} in a single streaming pass only for tests whose passive checks inspect headers or payloads.
 */
final class WfcTestFileInspector {
    private static final int BUFFER_SIZE = 8192;
    private static final int PARALLEL_THRESHOLD = 16;
    private static final TestFileMetadata MISSING_METADATA = new TestFileMetadata(1, null);

    private WfcTestFileInspector() {
    }

    static List<TestFileMetadata> inspectAll(List<InspectionRequest> requests, Path reportingPath) {
        if (reportingPath == null) {
            return Collections.nCopies(requests.size(), MISSING_METADATA);
        }
        Stream<InspectionRequest> stream = requests.size() >= PARALLEL_THRESHOLD
                ? requests.parallelStream()
                : requests.stream();
        return stream.map(request -> inspect(reportingPath, request))
                .toList();
    }

    private static TestFileMetadata inspect(Path reportingPath, InspectionRequest request) {
        return request.savedLines() > 0 && !request.loadFullTestCase()
                ? new TestFileMetadata(request.savedLines(), null)
                : inspect(reportingPath, request.relativeJsonFile(), request.loadFullTestCase());
    }

    static TestFileMetadata inspect(Path reportingPath, String relativeJsonFile, boolean loadFullTestCase) {
        if (reportingPath == null) {
            return MISSING_METADATA;
        }
        Path file = reportingPath.resolve(relativeJsonFile);
        if (!Files.isRegularFile(file)) {
            return MISSING_METADATA;
        }
        if (!loadFullTestCase) {
            return new TestFileMetadata(countLines(file), null);
        }
        return readSinglePass(file);
    }

    static int countLines(Path file) {
        int lines = 1;
        byte[] buffer = new byte[BUFFER_SIZE];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                lines += countNewlines(buffer, read);
            }
            return lines;
        } catch (IOException _) {
            return 1;
        }
    }

    private static TestFileMetadata readSinglePass(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8);
             LineCountingReader countingReader = new LineCountingReader(reader)) {
            CatsTestCase parsed = JsonUtils.GSON.fromJson(countingReader, CatsTestCase.class);
            countingReader.drainRemaining();
            return new TestFileMetadata(countingReader.lineCount(), parsed);
        } catch (RuntimeException _) {
            return new TestFileMetadata(countLines(file), null);
        } catch (IOException _) {
            return MISSING_METADATA;
        }
    }

    private static int countNewlines(byte[] buffer, int length) {
        int newlines = 0;
        for (int i = 0; i < length; i++) {
            if (buffer[i] == '\n') {
                newlines++;
            }
        }
        return newlines;
    }

    /**
     * @param relativeJsonFile the test file
     * @param loadFullTestCase whether the content of the test is needed
     * @param savedLines       the number of lines counted when the file was written, or 0 to count them by reading the file
     */
    record InspectionRequest(String relativeJsonFile, boolean loadFullTestCase, int savedLines) {
    }

    record TestFileMetadata(int lineCount, CatsTestCase parsedTestCase) {
    }

    private static final class LineCountingReader extends FilterReader {
        private int lines = 1;

        LineCountingReader(Reader in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int ch = super.read();
            if (ch == '\n') {
                lines++;
            }
            return ch;
        }

        @Override
        public int read(char[] cbuf, int off, int len) throws IOException {
            int count = super.read(cbuf, off, len);
            if (count > 0) {
                for (int i = off; i < off + count; i++) {
                    if (cbuf[i] == '\n') {
                        lines++;
                    }
                }
            }
            return count;
        }

        void drainRemaining() throws IOException {
            char[] buffer = new char[BUFFER_SIZE];
            while (read(buffer, 0, buffer.length) != -1) {
                // Counting any trailing newlines after the JSON object
            }
        }

        int lineCount() {
            return lines;
        }
    }
}
