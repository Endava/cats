package com.endava.cats.report;

import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.report.problem.ProblemCatalog;
import com.endava.cats.report.problem.ResponseSchemaNames;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.OpenAPI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class HtmlPageLimitTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void shouldAllowEveryPageWithoutALimit(int max) {
        HtmlPageLimit limit = new HtmlPageLimit();

        assertThat(IntStream.range(0, 50).allMatch(id -> limit.allows(testCase(id, "error", "Reason"), max))).isTrue();
    }

    @Test
    void shouldCountPagesPerOperationResultAndReason() {
        HtmlPageLimit limit = new HtmlPageLimit();
        CatsTestCase otherPath = testCase(4, "error", "Reason");
        otherPath.setContractPath("/other");
        CatsTestCase otherMethod = testCase(5, "error", "Reason");
        otherMethod.getRequest().setHttpMethod("PUT");

        assertThat(limit.allows(testCase(1, "error", "Reason"), 1)).isTrue();
        assertThat(limit.allows(testCase(2, "error", "Reason"), 1)).isFalse();
        assertThat(limit.allows(testCase(3, "error", "Other reason"), 1)).isTrue();
        assertThat(limit.allows(otherPath, 1)).isTrue();
        assertThat(limit.allows(otherMethod, 1)).isTrue();
        assertThat(limit.allows(testCase(6, "success", null), 1)).isTrue();
        assertThat(limit.allows(testCase(7, "success", null), 1)).isFalse();
    }

    @Test
    void shouldStartCountingAgainAfterReset() {
        HtmlPageLimit limit = new HtmlPageLimit();
        limit.allows(testCase(1, "error", "Reason"), 1);

        limit.reset();

        assertThat(limit.allows(testCase(2, "error", "Reason"), 1)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = ReportingArguments.ReportFormat.class, names = {"HTML_JS", "HTML_ONLY"})
    void shouldWriteEveryJsonAndLinkOmittedPagesToIt(ReportingArguments.ReportFormat format) throws Exception {
        TestCaseExporter exporter = exporter(format, 2);

        String index = writeReport(exporter, 5);

        assertThat(IntStream.rangeClosed(1, 5)).allMatch(id -> Files.exists(directory.resolve("Test" + id + ".json")));
        assertThat(IntStream.rangeClosed(1, 5).filter(id -> Files.exists(directory.resolve("Test" + id + ".html")))).containsExactly(1, 2);
        assertThat(index).contains("href=\"Test1.html\"", "href=\"Test2.html\"", "href=\"Test3.json\"")
                .doesNotContain("Test3.html", "Test4.html", "Test5.html")
                .contains("3 tests have no HTML page because of --maxHtmlPerProblem");
        assertThat(Files.readString(directory.resolve("cats-summary-report.json"))).doesNotContain("htmlOmitted");
    }

    @ParameterizedTest
    @EnumSource(value = ReportingArguments.ReportFormat.class, names = {"HTML_JS", "HTML_ONLY"})
    void shouldWriteEveryPageByDefault(ReportingArguments.ReportFormat format) throws Exception {
        String index = writeReport(exporter(format, 0), 30);

        assertThat(IntStream.rangeClosed(1, 30)).allMatch(id -> Files.exists(directory.resolve("Test" + id + ".html")));
        assertThat(index).contains("href=\"Test1.html\"").doesNotContain(".json\"", "have no HTML page");
    }

    @Test
    void shouldCountFromZeroForEveryReport() throws Exception {
        TestCaseExporter exporter = exporter(ReportingArguments.ReportFormat.HTML_JS, 1);
        exporter.writeTestCase(testCase(1, "error", "Reason"));
        exporter.initPath(directory.resolve("second").toString());

        exporter.writeTestCase(testCase(2, "error", "Reason"));

        assertThat(directory.resolve("second/Test2.html")).exists();
    }

    @Test
    void shouldLinkToTheJsonOfAnUnmodifiedRequestWithoutPage() throws Exception {
        TestCaseExporter exporter = exporter(ReportingArguments.ReportFormat.HTML_JS, 1);
        exporter.writeTestCase(testCase(1, "error", "Reason"));
        exporter.writeTestCase(testCase(2, "error", "Reason"));

        assertThat(baselineLink(exporter, 3, "Test 1")).isEqualTo("Test1.html");
        assertThat(baselineLink(exporter, 4, "Test 2")).isEqualTo("Test2.json");
    }

    private String baselineLink(TestCaseExporter exporter, int id, String baseline) throws Exception {
        CatsTestCase testCase = testCase(id, "error", "Reason " + id);
        testCase.setSameErrorAsBaselineTest(baseline);
        exporter.writeTestCase(testCase);
        String page = Files.readString(directory.resolve("Test" + id + ".html"));
        return page.replaceAll("(?s).*as the unmodified request \\(<a href=\"([^\"]+)\".*", "$1");
    }

    private String writeReport(TestCaseExporter exporter, int tests) throws Exception {
        List<CatsTestCase> testCases = IntStream.rangeClosed(1, tests).mapToObj(id -> testCase(id, "error", "Unexpected response code: 500")).toList();
        testCases.forEach(exporter::writeTestCase);
        List<CatsTestCaseSummary> summaries = testCases.stream().map(CatsTestCaseSummary::fromCatsTestCase).toList();
        ClusterCompute.assignErrorTemplates(summaries, new OpenAPI());
        List<Problem> problems = ProblemCatalog.build(summaries, new ResponseSchemaNames(new OpenAPI()));
        exporter.writeSummary(summaries, new ExecutionStatisticsListener().snapshot(false, "fail on errors"), problems);
        return Files.readString(directory.resolve("index.html"));
    }

    private static CatsTestCase testCase(int id, String result, String reason) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test " + id);
        testCase.setFuzzer("RemoveFields");
        testCase.setScenario("scenario");
        testCase.setContractPath("/pets");
        testCase.setResult(result);
        testCase.setResultReason(reason);
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/pets").payload("{}").headers(List.of()).build());
        testCase.setResponse(CatsResponse.builder().responseCode(500).body("{\"message\":\"boom\"}").build());
        return testCase;
    }

    private TestCaseExporter exporter(ReportingArguments.ReportFormat format, int maxHtmlPerProblem) throws Exception {
        ReportingArguments arguments = new ReportingArguments();
        ReflectionTestUtils.setField(arguments, "maxHtmlPerProblem", maxHtmlPerProblem);
        TestCaseExporter exporter = format == ReportingArguments.ReportFormat.HTML_JS
                ? new TestCaseExporterHtmlJs(arguments, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments())
                : new TestCaseExporterHtmlOnly(arguments, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        exporter.appVersion = "test";
        exporter.initPath(directory.toString());
        return exporter;
    }
}
