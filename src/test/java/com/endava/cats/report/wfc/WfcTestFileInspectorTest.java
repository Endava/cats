package com.endava.cats.report.wfc;

import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.webfuzzing.commons.faults.DefinedFaultCategory;
import com.webfuzzing.commons.report.FaultCategoryId;
import com.webfuzzing.commons.report.Report;
import com.webfuzzing.commons.report.TestCase;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class WfcTestFileInspectorTest {

    @Test
    void shouldUseOneLineWithNoEvidenceWhenTheReportOrTestFileIsMissing(@TempDir Path dir) {
        var missing = new WfcTestFileInspector.TestFileMetadata(1, null);
        var request = new WfcTestFileInspector.InspectionRequest("Test1.json", true, 0);

        assertThat(WfcTestFileInspector.inspectAll(List.of(request), null)).containsExactly(missing);
        assertThat(WfcTestFileInspector.inspectAll(List.of(request), dir)).containsExactly(missing);
        assertThat(WfcTestFileInspector.inspect(null, request.relativeJsonFile(), true)).isEqualTo(missing);
        assertThat(WfcTestFileInspector.countLines(dir.resolve(request.relativeJsonFile()))).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "single line without newline",
            "line1\nline2",
            "line1\nline2\n",
            "line1\r\nline2\r\n",
            "\n",
            "unicodé ☃ 日本語\nsecond line\n"
    })
    void shouldMatchRegexLineCountExactly(String content, @TempDir Path dir) throws IOException {
        Path file = dir.resolve("Test1.json");
        Files.writeString(file, content, StandardCharsets.UTF_8);

        int expected = Math.max(1, content.split("\r?\n", -1).length);
        assertThat(WfcTestFileInspector.countLines(file)).isEqualTo(expected);
    }

    @Test
    void shouldCountLinesAcrossMultiBufferFileAndSinglePassDeserialization(@TempDir Path dir) throws IOException {
        String repeatedPayload = "x".repeat(10_000);
        CatsTestCase testCase = testCase("Test 1", "GET", "/items", 401, "", List.of(new KeyValuePair<>("X-Pad", repeatedPayload)));
        String json = JsonUtils.GSON.toJson(testCase) + "\n\n";
        Path file = dir.resolve("Test1.json");
        Files.writeString(file, json, StandardCharsets.UTF_8);

        int expectedLines = Math.max(1, json.split("\r?\n", -1).length);
        WfcTestFileInspector.TestFileMetadata singlePass = WfcTestFileInspector.inspect(dir, "Test1.json", true);
        WfcTestFileInspector.TestFileMetadata lineOnly = WfcTestFileInspector.inspect(dir, "Test1.json", false);

        assertThat(singlePass.lineCount()).isEqualTo(expectedLines);
        assertThat(singlePass.parsedTestCase()).isNotNull();
        assertThat(singlePass.parsedTestCase().getTestId()).isEqualTo("Test 1");
        assertThat(lineOnly.lineCount()).isEqualTo(expectedLines);
        assertThat(lineOnly.parsedTestCase()).isNull();
    }

    @Test
    void shouldKeepAccurateLineCountWhenMalformedJsonRequestedInSinglePass(@TempDir Path dir) throws IOException {
        String broken = "{\n  \"broken\": true,\n  not json\n}";
        Files.writeString(dir.resolve("Test1.json"), broken, StandardCharsets.UTF_8);

        WfcTestFileInspector.TestFileMetadata metadata = WfcTestFileInspector.inspect(dir, "Test1.json", true);

        assertThat(metadata.lineCount()).isEqualTo(4);
        assertThat(metadata.parsedTestCase()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "GET,  200, '{}', false, false",
            "POST, 201, '{}', false, false",
            "GET,  400, '{}', false, false",
            "GET,  403, '{}', false, false",
            "GET,  404, '{}', false, false",
            "GET,  500, '{}', false, false",
            "GET,  204, '{\"x\":1}', false, false",
            "GET,  204, '', false, true",
            "GET,  205, '', false, true",
            "GET,  401, '', false, true",
            "POST, 405, '', false, true",
            "POST, 413, '', false, true",
            "POST, 415, '', false, true",
            "GET,  426, '', false, true",
            "OPTIONS, 200, '', false, false",
            "OPTIONS, 200, '', true,  true"
    })
    void shouldIdentifyExactCasesRequiringFullTestCase(String method, int code, String body,
                                                       boolean knownAllowContract, boolean expected) {
        CatsTestCase tc = testCase("Test 1", method, "/items", code, body, List.of());
        CatsTestCaseSummary summary = CatsTestCaseSummary.fromCatsTestCase(tc);
        PathAllowContract allowContract = knownAllowContract
                ? new PathAllowContract(Set.of("GET"), Set.of("GET", "OPTIONS"), true)
                : PathAllowContract.UNKNOWN;

        assertThat(WfcFaultClassifier.needsFullTestCase(summary, allowContract)).isEqualTo(expected);
    }

    @Test
    void shouldPreserveExactOrderLineCountsAndPassiveProtocolFaultsInParallelBatch(@TempDir Path dir) throws IOException {
        OpenAPI openAPI = parseOpenApi("""
                openapi: 3.0.3
                info:
                  title: Parallel WFC API
                  version: 1.0.0
                paths:
                  /items:
                    get:
                      responses:
                        '200':
                          description: ok
                    options:
                      responses:
                        '200':
                          description: ok
                """);

        List<CatsTestCaseSummary> summaries = new ArrayList<>();
        // Test 1: 401 without WWW-Authenticate -> WFC 200 (HTTP_STATUS_NO_401_IF_NO_WWW_AUTHENTICATE)
        summaries.add(writeTest(dir, testCase("Test 1", "GET", "/items", 401, "",
                List.of(new KeyValuePair<>("Content-Type", "application/json")))));
        // Test 2: 204 with empty body but Content-Length: 12 -> WFC 102 (HTTP_STATUS_NO_204_IF_CONTENT)
        summaries.add(writeTest(dir, testCase("Test 2", "GET", "/items", 204, "",
                List.of(new KeyValuePair<>("Content-Length", "12")))));
        // Test 3: 405 without Allow -> WFC 105 (HTTP_STATUS_NO_405_IF_NO_ALLOW)
        summaries.add(writeTest(dir, testCase("Test 3", "POST", "/items", 405, "",
                List.of(new KeyValuePair<>("Content-Type", "application/json")))));
        // Test 4: 415 with empty request payload -> WFC 107 (HTTP_STATUS_NO_415_IF_NO_PAYLOAD)
        summaries.add(writeTest(dir, testCase("Test 4", "GET", "/items", 415, "",
                List.of(new KeyValuePair<>("Content-Type", "application/json")))));
        // Test 5: 200 OPTIONS with wrong Allow header -> WFC 201 (SCHEMA_INVALID_ALLOW)
        summaries.add(writeTest(dir, testCase("Test 5", "OPTIONS", "/items", 200, "",
                List.of(new KeyValuePair<>("Allow", "GET, DELETE")))));
        // Tests 6..24: 19 passing 200 GETs (>= PARALLEL_THRESHOLD=16)
        for (int i = 6; i <= 24; i++) {
            summaries.add(writeTest(dir, testCase("Test " + i, "GET", "/items", 200, "{\"ok\":true}", List.of())));
        }

        Report report = WfcReportBuilder.build(summaries, null, openAPI, List.of(), dir, "15.6.1", 2L);

        assertThat(report.getTotalTests()).isEqualTo(24);
        assertThat(report.getTestCases()).hasSize(24);
        assertThat(report.getTestCases()).extracting(TestCase::getId)
                .containsExactlyElementsOf(summaries.stream().sorted().map(CatsTestCaseSummary::getKey).toList());
        assertThat(report.getTestCases()).allSatisfy(tc -> {
            int expectedLines = Files.readString(dir.resolve(tc.getFilePath()), StandardCharsets.UTF_8).split("\r?\n", -1).length;
            assertThat(tc.getEndLine()).isEqualTo(expectedLines);
        });
        assertThat(report.getFaults().getFoundFaults())
                .flatMap(ff -> ff.getFaultCategories())
                .extracting(FaultCategoryId::getCode)
                .contains(
                        DefinedFaultCategory.HTTP_STATUS_NO_401_IF_NO_WWW_AUTHENTICATE.getCode(),
                        DefinedFaultCategory.HTTP_STATUS_NO_204_IF_CONTENT.getCode(),
                        DefinedFaultCategory.HTTP_STATUS_NO_405_IF_NO_ALLOW.getCode(),
                        DefinedFaultCategory.HTTP_STATUS_NO_415_IF_NO_PAYLOAD.getCode(),
                        DefinedFaultCategory.SCHEMA_INVALID_ALLOW.getCode());
    }

    private static CatsTestCaseSummary writeTest(Path dir, CatsTestCase testCase) throws IOException {
        String json = JsonUtils.GSON.toJson(testCase);
        Files.writeString(dir.resolve(testCase.getTestId().replace(" ", "") + ".json"), json, StandardCharsets.UTF_8);
        return CatsTestCaseSummary.fromCatsTestCase(testCase);
    }

    private static CatsTestCase testCase(String id, String method, String path, int code, String body,
                                         List<KeyValuePair<String, String>> responseHeaders) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId(id);
        tc.setFuzzer("HappyPath");
        tc.setPath(path);
        tc.setContractPath(path);
        tc.setResult(code >= 400 ? "error" : "success");
        tc.setRequest(CatsRequest.builder().httpMethod(method).url("http://localhost" + path).payload("{}").headers(List.of()).build());
        tc.setResponse(CatsResponse.builder().responseCode(code).body(body).headers(responseHeaders).build());
        return tc;
    }

    private static OpenAPI parseOpenApi(String yaml) {
        ParseOptions opts = new ParseOptions();
        opts.setResolve(true);
        return new OpenAPIV3Parser().readContents(yaml, null, opts).getOpenAPI();
    }

    @Test
    void shouldNotReadFilesWhoseLinesWereCountedWhenTheyWereSaved(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("Test1.json"), "{\n}");
        var known = new WfcTestFileInspector.InspectionRequest("Test1.json", false, 42);
        var unknown = new WfcTestFileInspector.InspectionRequest("Test1.json", false, 0);
        var contentNeeded = new WfcTestFileInspector.InspectionRequest("Test1.json", true, 42);

        var metadata = WfcTestFileInspector.inspectAll(List.of(known, unknown, contentNeeded), folder);

        assertThat(metadata).extracting(WfcTestFileInspector.TestFileMetadata::lineCount).containsExactly(42, 2, 2);
        assertThat(metadata.getLast().parsedTestCase()).isNotNull();
    }

    @Test
    void shouldCountSingleCharReadsAndHandleSinglePassReadIoException(@TempDir Path folder) throws Exception {
        Class<?> readerClass = Class.forName("com.endava.cats.report.wfc.WfcTestFileInspector$LineCountingReader");
        var ctor = readerClass.getDeclaredConstructor(Reader.class);
        ctor.setAccessible(true);
        try (Reader reader = (Reader) ctor.newInstance(new StringReader("a\nb\n"))) {
            while (reader.read() != -1) {
                // exercise single-char read()
            }
            var lineCountMethod = readerClass.getDeclaredMethod("lineCount");
            lineCountMethod.setAccessible(true);
            assertThat(lineCountMethod.invoke(reader)).isEqualTo(3);
        }

        Path subDir = Files.createDirectory(folder.resolve("dir-not-file"));
        var readSinglePass = WfcTestFileInspector.class.getDeclaredMethod("readSinglePass", Path.class);
        readSinglePass.setAccessible(true);
        var result = (WfcTestFileInspector.TestFileMetadata) readSinglePass.invoke(null, subDir);
        assertThat(result).isEqualTo(new WfcTestFileInspector.TestFileMetadata(1, null));
    }
}
