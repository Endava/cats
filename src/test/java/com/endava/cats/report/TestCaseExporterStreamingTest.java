package com.endava.cats.report;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsReportException;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.openapi.handler.index.SpecPositionIndex;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@QuarkusTest
class TestCaseExporterStreamingTest {
    private static final String NON_LATIN = "猫 é 😺 lone \uD83D";
    private static final String NON_LATIN_ON_DISK = "猫 é 😺 lone ?";

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({"HTML_JS,index.html", "HTML_ONLY,index.html", "HTML_JS,cats-summary-report.json", "JUNIT,junit.xml",
            "SARIF,cats-report.sarif", "WFC_REPORT,report.json", "HAR,cats-report.har"})
    void shouldWriteNonLatinTextAndNoTemporaryFile(ReportingArguments.ReportFormat format, String file) throws Exception {
        writeReport(exporter(format));

        String content = Files.readString(directory.resolve(file));
        assertThat(content).isNotBlank();
        if (format != ReportingArguments.ReportFormat.WFC_REPORT) {
            assertThat(content).contains(NON_LATIN_ON_DISK.substring(0, 3));
        }
        if (!file.endsWith(".html") && !file.endsWith(".xml")) {
            assertThat(JsonParser.parseString(content).isJsonObject()).isTrue();
        }
        assertThat(temporaryFiles()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"HTML_JS,index.html", "HTML_ONLY,index.html", "HTML_JS,cats-summary-report.json", "HTML_JS,problems.js", "JUNIT,junit.xml",
            "SARIF,cats-report.sarif", "WFC_REPORT,report.json", "HAR,cats-report.har"})
    void shouldReportFailuresAndLeaveNoTemporaryFile(ReportingArguments.ReportFormat format, String file) throws Exception {
        TestCaseExporter exporter = exporter(format);
        Files.createDirectories(directory.resolve(file).resolve("blocked"));

        assertThatThrownBy(() -> writeReport(exporter)).isInstanceOf(CatsReportException.class)
                .hasCauseInstanceOf(DirectoryNotEmptyException.class);

        assertThat(temporaryFiles()).isEmpty();
    }

    private List<Path> temporaryFiles() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.toString().endsWith(".tmp")).toList();
        }
    }

    private static void writeReport(TestCaseExporter exporter) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 1");
        testCase.setFuzzer("RemoveFields");
        testCase.setScenario(NON_LATIN);
        testCase.setContractPath("/pets");
        testCase.setPath("/pets");
        testCase.setResult("error");
        testCase.setResultReason(NON_LATIN);
        testCase.setResultDetails(NON_LATIN);
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/pets").payload("{\"name\":\"" + NON_LATIN + "\"}")
                .headers(List.of()).sendBody(true).build());
        testCase.setResponse(CatsResponse.builder().responseCode(500).headers(List.of()).body("{\"message\":\"" + NON_LATIN + "\"}").build());
        exporter.writeTestCase(testCase);
        ExecutionSummary summary = new ExecutionStatisticsListener().snapshot(false, "fail on errors");
        ProblemReportFixtures.writeSummary(exporter, List.of(CatsTestCaseSummary.fromCatsTestCase(testCase)), summary);
    }

    private TestCaseExporter exporter(ReportingArguments.ReportFormat format) throws Exception {
        ReportingArguments reporting = new ReportingArguments();
        CatsGlobalContext context = new CatsGlobalContext();
        ProcessingArguments processing = new ProcessingArguments();
        StopArguments stop = new StopArguments();
        TestCaseExporter exporter = switch (format) {
            case HTML_JS -> new TestCaseExporterHtmlJs(reporting, context, processing, stop);
            case HTML_ONLY -> new TestCaseExporterHtmlOnly(reporting, context, processing, stop);
            case JUNIT -> new TestCaseExporterJunit(reporting, context, processing, stop);
            case WFC_REPORT -> new TestCaseExporterWfcReport(reporting, context, processing, stop);
            case HAR -> new TestCaseExporterHar(reporting, context, processing, stop);
            case SARIF -> {
                TestCaseExporterSarif sarif = new TestCaseExporterSarif(reporting, context, processing, stop);
                sarif.specPositionIndex = new SpecPositionIndex();
                yield sarif;
            }
        };
        exporter.appVersion = "test";
        exporter.initPath(directory.toString());
        return exporter;
    }
}
