package com.endava.cats.report;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.Instance;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@QuarkusTest
class TestCaseExporterHarTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldStreamMaskedHar12FromDiskTestJsonFilesAndSkipOfflineLinters() throws Exception {
        ReportingArguments reportingArguments = new ReportingArguments();
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        CatsGlobalContext globalContext = new CatsGlobalContext();

        TestCaseExporterHar harExporter = new TestCaseExporterHar(
                reportingArguments, globalContext, processingArguments, stopArguments);
        harExporter.appVersion = "15.1.0";

        ReportingArguments spyReportingArgs = Mockito.spy(reportingArguments);
        Mockito.when(spyReportingArgs.getReportFormat()).thenReturn(List.of(ReportingArguments.ReportFormat.HAR));

        @SuppressWarnings("unchecked")
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        Mockito.when(exporters.stream()).thenAnswer(_ -> Stream.of(harExporter));

        TestReportsGenerator generator = new TestReportsGenerator(exporters, spyReportingArgs);
        generator.initPath(tempDir.toString());
        generator.writeHelperFiles();

        CatsTestCase tc1 = new CatsTestCase();
        tc1.setTestId("Test 1");
        tc1.setFuzzer("HappyPath");
        tc1.setResult("success");
        tc1.setResultReason("All good");
        tc1.setContractPath("/pets");
        tc1.setPath("/pets");
        tc1.setRequest(CatsRequest.builder()
                .httpMethod("POST")
                .url("http://localhost:8080/pets?token=live-query-secret")
                .headers(List.of(
                        new KeyValuePair<>("Authorization", "Bearer live-header-secret"),
                        new KeyValuePair<>("Content-Type", "application/json")))
                .payload("{\"name\":\"Rex\"}")
                .sendBody(true)
                .build());
        tc1.setResponse(CatsResponse.builder()
                .responseCode(201)
                .responseTimeInMs(19)
                .headers(List.of(new KeyValuePair<>("Content-Type", "application/json")))
                .body("{\"id\":1}")
                .jsonBody(JsonParser.parseString("{\"id\":1}"))
                .build());

        CatsTestCase linter = new CatsTestCase();
        linter.setTestId("Test 2");
        linter.setFuzzer("PathCaseLinter");
        linter.setResult("error");
        linter.setResultReason("Path not kebab");
        linter.setContractPath("/Pets");
        linter.setPath("/Pets");
        linter.setRequest(CatsRequest.empty());
        linter.setResponse(CatsResponse.empty());

        generator.writeTestCase(tc1);
        generator.writeTestCase(linter);

        List<CatsTestCaseSummary> summaries = List.of(
                CatsTestCaseSummary.fromCatsTestCase(tc1),
                CatsTestCaseSummary.fromCatsTestCase(linter));
        ExecutionSummary execSummary = new ExecutionSummary(
                1, 2, 1, 0, 0, 1, 0, 0, Map.of(201, 1), Map.of("/Pets", 1L),
                false, "fail on error", RunOutcome.completed());

        generator.writeSummary(summaries, execSummary, List.of());

        Path harPath = tempDir.resolve(TestCaseExporterHar.HAR_REPORT_FILE);
        Assertions.assertThat(harPath).exists();
        String harJson = Files.readString(harPath, StandardCharsets.UTF_8);
        Assertions.assertThat(harJson).doesNotContain("live-header-secret", "live-query-secret");

        JsonObject root = JsonParser.parseString(harJson).getAsJsonObject();
        JsonObject log = root.getAsJsonObject("log");
        Assertions.assertThat(log.get("version").getAsString()).isEqualTo("1.2");
        Assertions.assertThat(log.getAsJsonObject("creator").get("name").getAsString()).isEqualTo("CATS");
        JsonArray entries = log.getAsJsonArray("entries");
        Assertions.assertThat(entries).hasSize(1);
        JsonObject entry = entries.get(0).getAsJsonObject();
        Assertions.assertThat(entry.getAsJsonObject("request").get("method").getAsString()).isEqualTo("POST");
        Assertions.assertThat(entry.getAsJsonObject("response").get("status").getAsInt()).isEqualTo(201);
        Assertions.assertThat(entry.getAsJsonObject("response").getAsJsonObject("content").get("text").getAsString())
                .isEqualTo("{\"id\":1}");
        Assertions.assertThat(harExporter.getSpecificHelperFiles()).isEmpty();
        Assertions.assertThat(harExporter.getSummaryReportTitle()).isEqualTo(TestCaseExporterHar.HAR_REPORT_FILE);
    }
}
