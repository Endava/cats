package com.endava.cats.command.triage;

import com.endava.cats.model.CatsTestCase;
import com.endava.cats.util.JsonUtils;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Loads {@code TestN.json} evidence files using single-pass streaming JSON deserialization,
 * parallelizing across CPU cores when scanning large report directories.
 */
final class TestEvidenceLoader {
    private static final Pattern TEST_FILE = Pattern.compile("Test(\\d+)\\.json$");
    private static final Pattern TEST_ID_NUMBER = Pattern.compile("(?i)^Test\\s*(\\d+)$");
    private static final int PARALLEL_THRESHOLD = 16;

    private TestEvidenceLoader() {
    }

    static Map<Integer, Path> indexTestFiles(Path folder) throws IOException {
        Map<Integer, Path> indexed = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(folder)) {
            files.forEach(file -> matchTestNumber(file).ifPresent(number -> indexed.put(number, file)));
        }
        return indexed;
    }

    static List<TriageTestCase> loadAll(Path folder) throws IOException {
        return loadFiles(indexTestFiles(folder).values());
    }

    static List<TriageTestCase> loadFiles(Collection<Path> files) {
        Stream<Path> stream = files.size() >= PARALLEL_THRESHOLD ? files.parallelStream() : files.stream();
        return stream.map(TestEvidenceLoader::readNumbered)
                .flatMap(Optional::stream)
                .sorted(Comparator.comparingInt(TriageTestCase::number))
                .toList();
    }

    static Optional<TriageTestCase> readNumbered(Path file) {
        return matchTestNumber(file).flatMap(number -> readEvidence(file).map(tc -> new TriageTestCase(number, tc)));
    }

    static Optional<Integer> parseTestIdNumber(String testId) {
        if (testId == null) {
            return Optional.empty();
        }
        Matcher matcher = TEST_ID_NUMBER.matcher(testId.trim());
        return matcher.matches() ? Optional.of(Integer.parseInt(matcher.group(1))) : Optional.empty();
    }

    static boolean isNonEmptyRegularFile(Path file) {
        try {
            return file != null && Files.isRegularFile(file) && Files.size(file) > 0;
        } catch (IOException _) {
            return false;
        }
    }

    private static Optional<Integer> matchTestNumber(Path file) {
        Matcher matcher = TEST_FILE.matcher(file.getFileName().toString());
        return matcher.find() ? Optional.of(Integer.parseInt(matcher.group(1))) : Optional.empty();
    }

    private static Optional<CatsTestCase> readEvidence(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8);
             EvidenceJsonReader jsonReader = new EvidenceJsonReader(reader)) {
            CatsTestCase testCase = JsonUtils.GSON.fromJson(jsonReader, CatsTestCase.class);
            if (testCase == null || !jsonReader.hasRequiredEvidence() || jsonReader.peek() != JsonToken.END_DOCUMENT) {
                return Optional.empty();
            }
            return Optional.of(testCase);
        } catch (IOException | RuntimeException _) {
            return Optional.empty();
        }
    }

    /**
     * Streaming {@link JsonReader} that tracks whether top-level {@code request} and {@code response}
     * JSON objects (with {@code response.responseCode}) were present without allocating an intermediate
     * {@code JsonElement} DOM tree.
     */
    private static final class EvidenceJsonReader extends JsonReader {
        private int depth;
        private String topLevelKey;
        private boolean hasRequestObject;
        private boolean hasResponseObject;
        private boolean inResponseObject;
        private boolean hasResponseCode;

        EvidenceJsonReader(Reader in) {
            super(in);
        }

        @Override
        public void beginObject() throws IOException {
            super.beginObject();
            if (depth == 1) {
                if ("request".equals(topLevelKey)) {
                    hasRequestObject = true;
                } else if ("response".equals(topLevelKey)) {
                    hasResponseObject = true;
                    inResponseObject = true;
                }
                topLevelKey = null;
            }
            depth++;
        }

        @Override
        public void endObject() throws IOException {
            depth--;
            if (depth == 1) {
                inResponseObject = false;
            }
            super.endObject();
        }

        @Override
        public void beginArray() throws IOException {
            super.beginArray();
            if (depth == 1) {
                topLevelKey = null;
            }
            depth++;
        }

        @Override
        public void endArray() throws IOException {
            depth--;
            super.endArray();
        }

        @Override
        public String nextName() throws IOException {
            String name = super.nextName();
            if (depth == 1) {
                topLevelKey = name;
            } else if (depth == 2 && inResponseObject && "responseCode".equals(name)) {
                hasResponseCode = true;
            }
            return name;
        }

        boolean hasRequiredEvidence() {
            return hasRequestObject && hasResponseObject && hasResponseCode;
        }
    }
}
