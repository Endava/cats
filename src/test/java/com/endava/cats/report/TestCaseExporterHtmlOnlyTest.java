package com.endava.cats.report;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseExecutionSummary;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.logging.PrettyLevel;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.model.RedirectHop;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.pool.VolatileFieldRegistry;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.KeyValuePair;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.test.util.ReflectionTestUtils;
import picocli.CommandLine;
import com.endava.cats.report.problem.ProblemCatalog;
import com.endava.cats.report.problem.ResponseSchemaNames;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonObject;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.slf4j.MDC;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@QuarkusTest
class TestCaseExporterHtmlOnlyTest {

    @TempDir
    Path reportDirectory;

    @Test
    void shouldGateTopFuzzersAndTimingNagByVerbosityAndPrintDistinctProblems() throws Exception {
        ReportingArguments defaultArgs = new ReportingArguments();
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(defaultArgs,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.initPath(reportDirectory.toString());
        PrettyLogger mockLogger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(exporter, "logger", mockLogger);

        Assertions.assertThat(exporter.getSpecificHelperFiles()).containsExactly("styles.css");
        Assertions.assertThat(exporter.reportFormat()).isEqualTo(ReportingArguments.ReportFormat.HTML_ONLY);
        CatsTestCaseSummary errorSummary = ProblemReportFixtures.summaries(ProblemReportFixtures.injectionRun()).getFirst();
        exporter.writeTopFuzzers(List.of(errorSummary));
        exporter.writePerformanceReport(List.of());
        Mockito.verify(mockLogger, Mockito.never()).noFormat(Mockito.contains("Top 5 fuzzers"));
        Mockito.verify(mockLogger, Mockito.never()).info(Mockito.contains("Skip printing time execution statistics"));
        Mockito.verify(mockLogger).debug(Mockito.contains("Skip printing time execution statistics"));

        ExecutionSummary execSummary = new ExecutionStatisticsListener().snapshot(false, "fail on errors");
        List<Problem> problems = List.of(
                ComparisonFixtures.problem("p1", ProblemKind.SERVER_ERROR, 2),
                ComparisonFixtures.problem("p2", ProblemKind.STATUS_CODE, 1));
        exporter.printExecutionDetails(execSummary, problems);
        Mockito.verify(mockLogger).noFormat(Mockito.argThat(msg ->
                msg.contains("Distinct problems:") && msg.contains("2") && msg.contains("1 server crash")));

        ReportingArguments verboseArgs = new ReportingArguments();
        new CommandLine(verboseArgs).parseArgs("-v");
        TestCaseExporterHtmlOnly verboseExporter = new TestCaseExporterHtmlOnly(verboseArgs,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        verboseExporter.initPath(reportDirectory.toString());
        PrettyLogger verboseLogger = Mockito.mock(PrettyLogger.class);
        ReflectionTestUtils.setField(verboseExporter, "logger", verboseLogger);
        verboseExporter.writeTopFuzzers(List.of(errorSummary));
        Mockito.verify(verboseLogger).noFormat(Mockito.contains("Top 5 fuzzers with most errors"));
    }

    @Test
    void shouldRejectNullSummaryListsBeforeWritingAReport() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(reportingArguments,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.initPath(reportDirectory.toString());
        ExecutionSummary executionSummary = new ExecutionStatisticsListener().snapshot(false, "fail on errors");

        Assertions.assertThatThrownBy(() -> ProblemReportFixtures.writeSummary(exporter, null, executionSummary))
                .isInstanceOf(NullPointerException.class);
        try (var files = Files.list(reportDirectory)) {
            Assertions.assertThat(files).isEmpty();
        }
    }

    @Test
    void shouldIgnoreNullSummariesWhenWritingProblemsJs() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        TestCaseExporterHtmlJs exporter = new TestCaseExporterHtmlJs(reportingArguments,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.initPath(reportDirectory.toString());
        CatsTestCaseSummary error = ProblemReportFixtures.summaries(ProblemReportFixtures.injectionRun()).getFirst();
        List<Problem> problems = ProblemCatalog.build(List.of(error), new ResponseSchemaNames(null));

        exporter.writeProblemsJs(ProblemPage.of(problems, List.of(error), true), CatsTestReport.builder().testCases(List.of(error)).problems(problems).build());
        String expected = Files.readString(reportDirectory.resolve(TestCaseExporter.PROBLEMS_JS));
        List<CatsTestCaseSummary> withNulls = Arrays.asList(null, error, null);
        exporter.writeProblemsJs(ProblemPage.of(problems, withNulls, true), CatsTestReport.builder().testCases(withNulls).problems(problems).build());

        Assertions.assertThat(Files.readString(reportDirectory.resolve(TestCaseExporter.PROBLEMS_JS))).isEqualTo(expected)
                .contains("\"Test1\":", "\"fields\":[", "\"body.name\"");
    }

    @Test
    void shouldStackReasonAndProblemInOneCellWithoutAnEmptyProblemLineForSuccess() throws Exception {
        TestCaseExporter exporter = new TestCaseExporterHtmlOnly(new ReportingArguments(),
                new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        exporter.appVersion = "test";
        exporter.initPath(reportDirectory.toString());
        List<CatsTestCase> run = ProblemReportFixtures.riskApiRun();
        run.get(1).setResultIgnoreDetails("Configured downgrade");
        ProblemReportFixtures.writeSummary(exporter, ProblemReportFixtures.summaries(run), new ExecutionStatisticsListener().snapshot(false, "fail on errors"));

        String html = Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML));
        String table = html.substring(html.indexOf("<table id=\"summaryTable\">"), html.indexOf("</table>", html.indexOf("<table id=\"summaryTable\">")));
        var rows = Pattern.compile("<tr data-id=\"([^\"]+)\"[^>]*>(.*?)</tr>").matcher(table).results().toList();

        Assertions.assertThat(Pattern.compile("<th\\b").matcher(table).results()).hasSize(5);
        Assertions.assertThat(rows).hasSize(run.size()).allSatisfy(row ->
                Assertions.assertThat(Pattern.compile("<td\\b").matcher(row.group(2)).results()).hasSize(5));
        Assertions.assertThat(rows.getFirst().group(2)).contains("<div class=\"result-reason\" title=\"All Good!\">All Good!</div></td>")
                .doesNotContain("result-problem", "problem-jump");
        Assertions.assertThat(rows.get(1).group(2)).contains("class=\"result-warn\"", "class=\"problem-jump result-problem\"", "onclick=\"event.stopPropagation()\"")
                .containsPattern("<td class=\"result-details-cell\">.*</div><a href=\"#problem-");
        Assertions.assertThat(table).contains("Reason / Problem").doesNotContain("Result Reason", "class=\"problem-cell\"");
    }

    @Test
    void shouldRenderProblemsStaticallyWithoutJavascriptPlaceholdersOrDanglingLinks() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(reportingArguments,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());
        List<CatsTestCase> run = ProblemReportFixtures.riskApiRun();
        run.forEach(exporter::writeTestCase);

        ProblemReportFixtures.writeSummary(exporter, ProblemReportFixtures.summaries(run), new ExecutionStatisticsListener().snapshot(false, "fail on errors"));

        String html = Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML));
        String testPage = Files.readString(reportDirectory.resolve("Test4.html"));
        List<String> ids = Pattern.compile("\\sid=\"([^\"]+)\"").matcher(html).results().map(match -> match.group(1)).toList();
        Assertions.assertThat(html).doesNotContain("script.js", "problems.js", "data-view=", "problem-banner", "problem-view-tests", "{{")
                .contains("href=\"#problems-view\"", "href=\"#problems-by-operation\"", "href=\"#tests-view\"", "id=\"problems-by-operation\"",
                        "How these tests were grouped", "href=\"Test4.html\"");
        Assertions.assertThat(Pattern.compile("href=\"#([^\"]+)\"").matcher(html).results().map(match -> match.group(1)).distinct()).allMatch(ids::contains);
        Assertions.assertThat(ids).doesNotHaveDuplicates();
        Assertions.assertThat(testPage).doesNotContain("problems.js", "problem-banner", "script.js")
                .contains("Same result as the unmodified request");
        Assertions.assertThat(reportDirectory.resolve(TestCaseExporter.PROBLEMS_JS)).doesNotExist();
        Assertions.assertThat(html.indexOf("id=\"tests-view\"")).isLessThan(html.indexOf("id=\"problems-view\""));
        Assertions.assertThat(html).contains("Unmodified request:", "href=\"Test2.html\"");
    }

    @Test
    void shouldIncludeRunDetailsAndExecutionDiagnosticsInHtmlAndJsonReports() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        CatsGlobalContext globalContext = new CatsGlobalContext();
        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();

        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());
        Mockito.when(processingArguments.isReuseSuccessfulResources()).thenReturn(true);
        Mockito.when(stopArguments.isAnyStopConditionProvided()).thenReturn(true);
        Mockito.when(stopArguments.getStopAfterMutations()).thenReturn(25L);

        statistics.increaseSuccess("/customers");
        statistics.increaseSkippedFromReporting("/customers");
        statistics.recordResponseCode(200);
        statistics.recordResponseCode(422);
        statistics.increaseRequestsAttempted();
        statistics.increaseRequestsAttempted();
        statistics.increaseAuthErrors();
        statistics.increaseIoErrors();
        statistics.markLimitReached("Execution stopped after reaching --stopAfterTests (25 tests)");
        CatsRandom.initRandom(12345L);
        MDC.put(CatsGlobalContext.HTTP_METHOD, "GET");
        MDC.put(CatsGlobalContext.CONTRACT_PATH, "/customers");
        globalContext.recordError("Could not resolve a request schema reference");
        MDC.clear();

        ExecutionSummary executionSummary = statistics.snapshot(true, "Default: fail on any error");
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(reportingArguments, globalContext,
                processingArguments, stopArguments);
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());
        ProblemReportFixtures.writeSummary(exporter, List.of(summary()), executionSummary);

        String html = Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML));
        String json = Files.readString(reportDirectory.resolve("cats-summary-report.json"));

        Assertions.assertThat(html).contains(
                "Run Details", "Limit reached", "Execution stopped after reaching --stopAfterTests (25 tests)",
                "Quality gate", "PASSED", "Tests Reported", "1",
                "2 total tests executed (1 not in report)",
                "Authentication errors", "I/O errors",
                "Random seed", "12345", "Runtime resource reuse", "Enabled", "Redirect following", "Disabled (default)", "Configured stop limits",
                "Processing Limitations", "GET /customers", "Could not resolve a request schema reference")
                .doesNotContain("Execution accounting", "Skipped tests", "HTTP requests sent",
                        "Results included in report", "Omitted by reporting rules", ">422<");
        Assertions.assertThat(json).contains(
                "\"requestsAttempted\": 2", "\"reportedResults\": 1",
                "\"totalTestsExecuted\": 2",
                "\"skippedFromReporting\": 1",
                "\"authErrors\": 1", "\"ioErrors\": 1", "\"runStatus\": \"LIMIT_REACHED\"",
                "\"qualityGatePassed\": true", "\"randomSeed\": \"12345\"",
                "\"successfulResourceReuseEnabled\": true", "\"stopAfterTests\": 25",
                "Could not resolve a request schema reference")
                .doesNotContain("\"completedTests\":", "\"skipped\":", "\"totalTests\":", "\"totalRequests\":");
        JsonObject parsedSummary = JsonUtils.parseAsJsonElement(json).getAsJsonObject();
        Assertions.assertThat(parsedSummary.get("requestsAttempted").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsedSummary.get("reportedResults").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsedSummary.get("executionTime").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(parsedSummary.get("randomSeed").getAsJsonPrimitive().isString()).isTrue();
        Assertions.assertThatNoException().isThrownBy(() ->
                OffsetDateTime.parse(parsedSummary.get("timestamp").getAsString(), DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        Assertions.assertThatNoException().isThrownBy(() ->
                OffsetDateTime.parse(CatsRequest.empty().getTimestamp(), DateTimeFormatter.ISO_OFFSET_DATE_TIME));

        CatsTestReport legacy = JsonUtils.GSON.fromJson(
                "{\"totalTests\":\"3\",\"totalRequests\":\"5\",\"totalTestsExecuted\":\"4\",\"executionTime\":\"120\",\"randomSeed\":\"9223372036854775807\"}",
                CatsTestReport.class);
        Assertions.assertThat(legacy.getReportedResults()).isEqualTo(3L);
        Assertions.assertThat(legacy.getRequestsAttempted()).isEqualTo(5L);
        Assertions.assertThat(legacy.getTotalTestsExecuted()).isEqualTo(4L);
        Assertions.assertThat(legacy.getExecutionTime()).isEqualTo(120L);
        Assertions.assertThat(legacy.getRandomSeed()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void shouldWriteReplayEnvironmentGuidance() throws Exception {
        ReportingArguments reportingArguments = new ReportingArguments();
        reportingArguments.registerReplayEnvironmentVariable("Authorization");
        reportingArguments.registerReplayEnvironmentVariable("ACCESS_TOKEN");
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        TestCaseExporterHtmlOnly exporter = Mockito.spy(new TestCaseExporterHtmlOnly(reportingArguments,
                new CatsGlobalContext(), processingArguments, stopArguments));
        Mockito.doReturn(reportDirectory.resolve("replay.env.example")).when(exporter).replayEnvironmentExamplePath();
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());

        ProblemReportFixtures.writeSummary(exporter, List.of(summary()), new ExecutionStatisticsListener().snapshot(true, "Default: fail on any error"));

        Assertions.assertThat(Files.readString(reportDirectory.resolve("replay.env.example")))
                .contains("Authorization=", "ACCESS_TOKEN=").doesNotContain("secret");
        Assertions.assertThat(Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML)))
                .doesNotContain("Replay Environment Variables", "Authorization", "--envFile");
        Assertions.assertThat(Files.readString(reportDirectory.resolve("cats-summary-report.json")))
                .doesNotContain("replayEnvironmentVariables", "Authorization");
    }

    @Test
    void shouldNotOverwriteExistingReplayEnvironmentExample() throws Exception {
        ReportingArguments reportingArguments = new ReportingArguments();
        reportingArguments.registerReplayEnvironmentVariable("Authorization");
        Path existingExample = reportDirectory.resolve("replay.env.example");
        Files.writeString(existingExample, "EXISTING=value\n");
        TestCaseExporterHtmlOnly exporter = Mockito.spy(new TestCaseExporterHtmlOnly(reportingArguments,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class)));
        Mockito.doReturn(existingExample).when(exporter).replayEnvironmentExamplePath();
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.resolve("report").toString());

        ProblemReportFixtures.writeSummary(exporter, List.of(summary()), new ExecutionStatisticsListener().snapshot(true, "Default: fail on any error"));

        Assertions.assertThat(Files.readString(existingExample)).isEqualTo("EXISTING=value\n");
    }

    @Test
    void shouldRenderRedirectChainAndStopReasonInHtmlTestCase() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(reportingArguments,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());

        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 99");
        tc.setResult("error");
        tc.setResultReason("Redirect loop detected");
        tc.setResultDetails("Redirect loop detected");
        tc.setFuzzer("HappyPath");
        tc.setContractPath("/loop");
        tc.setFullRequestPath("http://localhost/loop");
        tc.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/loop").payload("").headers(List.of()).maxRedirects(5).build());
        tc.setResponse(CatsResponse.builder()
                .responseCode(302)
                .body("")
                .headers(List.of(new KeyValuePair<>("Location", "/loop")))
                .redirectChain(List.of(new RedirectHop(302, "GET", "http://localhost/loop", "/b")))
                .redirectStopReason(RedirectStopReason.REDIRECT_LOOP)
                .build());

        exporter.writeTestCase(tc);

        String testHtml = Files.readString(reportDirectory.resolve("Test99.html"));
        Assertions.assertThat(testHtml)
                .contains("cats replay Test99 --followRedirects --maxRedirects 5")
                .contains("Redirect status", "Redirect loop detected")
                .contains("Redirects followed", "302 GET http://localhost/loop -&gt; /b");
    }

    @Test
    void shouldNotIncludeExecutionAccountingForOrdinaryRuns() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();

        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());
        statistics.increaseSuccess("/customers");
        statistics.increaseRequestsAttempted();

        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(reportingArguments,
                new CatsGlobalContext(), processingArguments, stopArguments);
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());
        ProblemReportFixtures.writeSummary(exporter, List.of(summary()), statistics.snapshot(true, "Default: fail on any error"));

        String html = Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML));

        Assertions.assertThat(html)
                .contains("Tests Reported", "Run outcome", "Quality gate", "Execution diagnostics", "Reproduction")
                .doesNotContain("Execution accounting", "Tests completed", "HTTP requests sent",
                        "Results included in report", "Skipped tests", "Omitted by reporting rules");
    }

    @Test
    void shouldExportBaselineAnnotationAndErrorTemplatesJsForJsFormats() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());

        TestCaseExporterHtmlJs jsExporter = new TestCaseExporterHtmlJs(reportingArguments,
                new CatsGlobalContext(), processingArguments, stopArguments);
        jsExporter.appVersion = "test-version";
        jsExporter.initPath(reportDirectory.toString());

        CatsTestCase baselineCase = new CatsTestCase();
        baselineCase.setTestId("Test 3");
        baselineCase.setScenario("Happy path scenario");
        baselineCase.setResult("error");
        baselineCase.setResultReason("Unexpected response code: 500");
        baselineCase.setResultDetails("Unexpected 500");
        baselineCase.setFuzzer("HappyPath");
        baselineCase.setContractPath("/orders");
        baselineCase.setRequest(CatsRequest.builder().httpMethod("POST").payload("{}").build());
        baselineCase.setResponse(CatsResponse.builder().responseCode(500).responseTimeInMs(10).body("{\"message\":\"Database down\"}").build());

        CatsTestCase annotatedCase = new CatsTestCase();
        annotatedCase.setTestId("Test 12");
        annotatedCase.setScenario("Fuzzed scenario");
        annotatedCase.setResult("error");
        annotatedCase.setResultReason("Unexpected response code: 500");
        annotatedCase.setResultDetails("Unexpected 500");
        annotatedCase.setFuzzer("RemoveFields");
        annotatedCase.setContractPath("/orders");
        annotatedCase.setSameErrorAsBaselineTest("Test 3");
        annotatedCase.setSameErrorAsBaselineFuzzer("HappyPath");
        annotatedCase.setRequest(CatsRequest.builder().httpMethod("POST").payload("{}").build());
        annotatedCase.setResponse(CatsResponse.builder().responseCode(500).responseTimeInMs(10).body("{\"message\":\"Database down\"}").build());

        jsExporter.writeTestCase(annotatedCase);
        List<CatsTestCaseSummary> summaries = List.of(
                CatsTestCaseSummary.fromCatsTestCase(baselineCase),
                CatsTestCaseSummary.fromCatsTestCase(annotatedCase),
                summary());
        ExecutionSummary execSummary = new ExecutionStatisticsListener().snapshot(false, "Default: fail on any error");
        ProblemReportFixtures.writeSummary(jsExporter, summaries, execSummary);

        String testJson = Files.readString(reportDirectory.resolve("Test12.json"));
        String testHtml = Files.readString(reportDirectory.resolve("Test12.html"));
        String summaryJson = Files.readString(reportDirectory.resolve("cats-summary-report.json"));
        String problemsJs = Files.readString(reportDirectory.resolve(TestCaseExporter.PROBLEMS_JS));
        String summaryHtml = Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML));

        Assertions.assertThat(testJson).contains(
                "\"sameErrorAsBaselineTest\": \"Test 3\"",
                "\"sameErrorAsBaselineFuzzer\": \"HappyPath\"");
        Assertions.assertThat(testHtml).contains(
                "Same error as the unmodified request",
                "href=\"Test3.html\"",
                "Test 3",
                "HappyPath",
                "problems.js",
                "id=\"problem-banner\"",
                "data-test-key=\"Test12\"");
        Assertions.assertThat(summaryJson).contains(
                "\"sameErrorAsBaselineTest\": \"Test 3\"",
                "\"sameErrorAsBaselineFuzzer\": \"HappyPath\"");
        Assertions.assertThat(problemsJs)
                .startsWith("window.CATS_PROBLEMS_PAGE = true;")
                .contains("window.CATS_PROBLEMS_INDEX = ", "window.CATS_PROBLEMS = ", "\"Test12\":", "\"title\":\"Server error (HTTP 500): Database down\"", "\"count\":2",
                        "\"anchor\":\"problem-", "\"kind\":\"SERVER_ERROR\"")
                .doesNotContain("\"Test1\":");
        Assertions.assertThat(summaryHtml).contains("1 of 2 also fail the same way on the unmodified request");
    }

    @Test
    void shouldExportVolatileFieldsInSummaryJsonAndHtmlReport() throws Exception {
        VolatileFieldRegistry registry = new VolatileFieldRegistry();
        registry.observeRead("https://api.example.com/items/1", "/items/{id}",
                "{\"name\":\"A\",\"lastSeen\":\"t1\"}", 0L);
        registry.observeRead("https://api.example.com/items/1", "/items/{id}",
                "{\"name\":\"A\",\"lastSeen\":\"t2\"}", 0L);
        registry.probe("/items/{id}", "{\"name\":\"A\",\"seq\":1}",
                () -> CatsResponse.builder().responseCode(200).body("{\"name\":\"A\",\"seq\":2}").build());
        registry.isVolatile("/orders/{id}", "$.updatedAt");

        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(new ReportingArguments(),
                new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        exporter.appVersion = "test";
        exporter.setVolatileFieldRegistry(registry);
        exporter.initPath(reportDirectory.toString());

        ProblemReportFixtures.writeSummary(exporter, List.of(summary()),
                new ExecutionStatisticsListener().snapshot(false, "fail on errors"));

        String summaryJson = Files.readString(reportDirectory.resolve("cats-summary-report.json"));
        String summaryHtml = Files.readString(reportDirectory.resolve(TestCaseExporter.REPORT_HTML));

        Assertions.assertThat(summaryJson).contains(
                "\"volatileFields\"",
                "\"/items/{id}\"",
                "\"$.lastSeen\"",
                "\"$.seq\"",
                "\"/orders/{id}\"",
                "\"$.updatedAt\"");
        Assertions.assertThat(summaryHtml).contains(
                "Volatile Fields",
                "/items/{id}",
                "<code>$.lastSeen</code>",
                "passive",
                "<code>$.seq</code>",
                "probe",
                "/orders/{id}",
                "<code>$.updatedAt</code>",
                "name");
    }

    @Test
    void shouldSortErrorsByReasonDescendingFormatThousandsOrderCountersAndPreviewTopProblems() throws Exception {
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(new ReportingArguments(),
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.initPath(reportDirectory.toString());
        ReflectionTestUtils.setField(exporter, "t0", System.currentTimeMillis() - 1_134_073L);
        List<String> lines = new ArrayList<>();
        PrettyLogger capturingLogger = new PrettyLogger() {
            @Override
            protected void log(PrettyLevel level, String message, Object... params) {
                lines.add(ConsoleUtils.stripAnsi(MessageFormatter.arrayFormat(message, params).getMessage()));
            }
        };
        ReflectionTestUtils.setField(exporter, "logger", capturingLogger);

        List<CatsTestCaseSummary> errorSummaries = new ArrayList<>();
        for (int i = 0; i < 1200; i++) {
            errorSummaries.add(errorSummary("Unexpected behaviour 503"));
        }
        errorSummaries.add(errorSummary("Read timeout"));
        for (int i = 0; i < 15; i++) {
            errorSummaries.add(errorSummary("Server error"));
        }
        exporter.writeErrorsByReason(errorSummaries);

        Assertions.assertThat(lines).containsSubsequence(
                "▌Errors by reason",
                "  1,200  ━━━━━━━━━━━━━━  Unexpected behaviour 503",
                "     15  ━               Server error",
                "      1  ━               Read timeout");

        lines.clear();
        ExecutionSummary execSummary = new ExecutionSummary(74_856, 56_061, 0, 641, 55_420, 18_801, 0, 0,
                Map.of(), Map.of(), false, "Default: fail on any error",
                RunOutcome.completed());
        List<Problem> problems = List.of(
                ComparisonFixtures.problem("p1", ProblemKind.STATUS_CODE, 100),
                ComparisonFixtures.problem("p2", ProblemKind.SERVER_ERROR, 12_410),
                ComparisonFixtures.problem("p3", ProblemKind.SERVER_ERROR, 8_120),
                ComparisonFixtures.problem("p4", ProblemKind.SERVER_ERROR, 4_312),
                ComparisonFixtures.problem("p5", ProblemKind.STATUS_CODE, 50));
        exporter.printExecutionDetails(execSummary, problems);

        Assertions.assertThat(lines)
                .anyMatch(line -> line.startsWith("Finished in 18m54s · 56,061 tests reported · 74,856 requests sent"))
                .contains("✖ 55,420 errors  ·  ⚠ 641 warnings  ·  ✔ 0 passed")
                .contains("Distinct problems: 5 (3 server crashes)")
                .anyMatch(line -> line.contains("12,410"))
                .anyMatch(line -> line.contains("… +2 more · run cats triage"))
                .contains("Total tests executed: 74,862 · omitted from report: 18,801");
        FilterArguments lintFilter = new FilterArguments();
        lintFilter.setTotalCountType(FilterArguments.TotalCountType.LINTERS);
        exporter.setFilterArguments(lintFilter);
        List<String> fuzzingLines = List.copyOf(lines);
        lines.clear();
        exporter.printExecutionDetails(execSummary, problems);
        Assertions.assertThat(lines).anyMatch(line -> line.contains("… +2 more · see the report")).noneMatch(line -> line.contains("cats triage"));
        Assertions.assertThat(fuzzingLines.stream().filter(line -> line.contains("Problem p")).map(line -> line.replaceAll(".*Problem (p\\d).*", "$1")).toList())
                .as("the preview keeps the catalog rank shared with the HTML report and cats triage").containsExactly("p1", "p2", "p3");
    }

    @Test
    void shouldDisplayQualityGateNotEvaluatedInConsoleAndHtmlWhenRunIsCancelledOrFailed() throws Exception {
        ReportingArguments defaultArgs = new ReportingArguments();
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(defaultArgs,
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.initPath(reportDirectory.toString());

        List<String> lines = new ArrayList<>();
        PrettyLogger capturingLogger = new PrettyLogger() {
            @Override
            protected void log(PrettyLevel level, String message, Object... params) {
                lines.add(ConsoleUtils.stripAnsi(MessageFormatter.arrayFormat(message, params).getMessage()));
            }
        };
        ReflectionTestUtils.setField(exporter, "logger", capturingLogger);

        ExecutionStatisticsListener cancelledStats = new ExecutionStatisticsListener();
        cancelledStats.increaseSuccess("/token-owners/{id}");
        cancelledStats.increaseRequestsAttempted();
        cancelledStats.markCancelled("Execution cancelled by user");
        ExecutionSummary cancelledSummary = cancelledStats.snapshot(true, "Default: fail on any error");

        exporter.writeSummary(List.of(summary()), cancelledSummary, List.of());
        exporter.printExecutionDetails(cancelledSummary, List.of());

        Assertions.assertThat(lines)
                .anyMatch(line -> line.startsWith("Cancelled after ") && line.contains("1 test reported · 1 request sent"))
                .contains("✖ 0 errors  ·  ⚠ 0 warnings  ·  ✔ 1 passed")
                .contains(" NOT EVALUATED   Quality gate (run cancelled) · Default: fail on any error")
                .noneMatch(line -> line.contains("Quality gate failed"))
                .noneMatch(line -> line.contains("Quality gate passed"));

        String html = Files.readString(reportDirectory.resolve("index.html"));
        Assertions.assertThat(html)
                .contains("result-warn\">Cancelled</label>")
                .contains("result-warn\">NOT EVALUATED</label>");
        String summaryJson = Files.readString(reportDirectory.resolve("cats-summary-report.json"));
        Assertions.assertThat(summaryJson)
                .contains("\"runStatus\": \"CANCELLED\"", "\"qualityGatePassed\": false");

        lines.clear();
        ExecutionStatisticsListener failedStats = new ExecutionStatisticsListener();
        failedStats.markFailed("Target unreachable");
        ExecutionSummary failedSummary = failedStats.snapshot(true, "Default: fail on any error");
        exporter.printExecutionDetails(failedSummary, List.of());

        Assertions.assertThat(lines)
                .anyMatch(line -> line.startsWith("Failed after "))
                .contains(" NOT EVALUATED   Quality gate (run failed) · Default: fail on any error");
    }

    @Test
    void shouldPreserveLargeFuzzedNumbersAndEmitNumericResponseMetadataInReportsAndReplay() throws Exception {
        TestCaseExporterHtmlJs exporter = new TestCaseExporterHtmlJs(new ReportingArguments(),
                new CatsGlobalContext(), Mockito.mock(ProcessingArguments.class), Mockito.mock(StopArguments.class));
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());

        String hugeInteger = "9".repeat(500);
        String snowflakeId = "9007199254740993";
        String requestPayload = "{\"id\":" + snowflakeId + ",\"amount\":" + hugeInteger + "}";
        String responseBody = "{\"createdId\":" + snowflakeId + ",\"echo\":" + hugeInteger + "}";

        CatsTestCase tc = new CatsTestCase();
        tc.setTestId("Test 77");
        tc.setScenario("Very large integer payload");
        tc.setResult("error");
        tc.setResultReason("Unexpected response code: 500");
        tc.setResultDetails("Server failed");
        tc.setFuzzer("VeryLargeIntegersInNumericFields");
        tc.setContractPath("/orders");
        tc.setFullRequestPath("http://localhost/orders");
        tc.setValidJson(true);
        tc.setRequest(CatsRequest.builder().httpMethod("POST").url("http://localhost/orders").payload(requestPayload).headers(List.of()).build());
        tc.setResponse(CatsResponse.from(500, responseBody, "POST", 42L));

        exporter.writeTestCase(tc);

        Path jsonFile = reportDirectory.resolve("Test77.json");
        String testJson = Files.readString(jsonFile);
        String testHtml = Files.readString(reportDirectory.resolve("Test77.html"));

        Assertions.assertThat(testHtml).contains(hugeInteger, snowflakeId);

        JsonObject root = JsonUtils.parseAsJsonElement(testJson).getAsJsonObject();
        JsonObject responseObj = root.getAsJsonObject("response");
        Assertions.assertThat(responseObj.get("responseTimeInMs").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(responseObj.get("responseTimeInMs").getAsLong()).isEqualTo(42L);
        Assertions.assertThat(responseObj.get("contentLengthInBytes").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(responseObj.get("numberOfWordsInResponse").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(responseObj.get("numberOfLinesInResponse").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(responseObj.getAsJsonObject("jsonBody").get("createdId").getAsString()).isEqualTo(snowflakeId);
        Assertions.assertThat(responseObj.getAsJsonObject("jsonBody").get("echo").getAsString()).isEqualTo(hugeInteger);

        CatsTestCase reloaded = CatsTestCase.readTestCaseFile(jsonFile).orElseThrow();
        Assertions.assertThat(reloaded.getRequest().getPayload()).isEqualTo(requestPayload);
        Assertions.assertThat(reloaded.getResponse().getResponseTimeInMs()).isEqualTo(42L);

        CatsTestCase legacy = CatsTestCase.readTestCaseFile(Path.of("src/test/resources/Test12.json")).orElseThrow();
        Assertions.assertThat(legacy.getResponse().getResponseTimeInMs()).isEqualTo(90L);
    }

    @Test
    void shouldSkipPerTestJsonDuringLintUnlessFormatRequiresTestFiles() throws Exception {
        FilterArguments lintFilter = new FilterArguments();
        lintFilter.setTotalCountType(FilterArguments.TotalCountType.LINTERS);

        ReportingArguments htmlArgs = CommandLine.populateCommand(new ReportingArguments(), "--maxHtmlPerProblem", "1");
        TestCaseExporterHtmlJs htmlExporter = new TestCaseExporterHtmlJs(
                htmlArgs, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        htmlExporter.setFilterArguments(lintFilter);
        htmlExporter.appVersion = "test-version";
        htmlExporter.initPath(reportDirectory.toString());

        CatsTestCase first = lintCase("Test 1");
        CatsTestCase second = lintCase("Test 2");
        htmlExporter.writeTestCase(first);
        htmlExporter.writeTestCase(second);

        Assertions.assertThat(reportDirectory.resolve("Test1.html")).exists();
        Assertions.assertThat(reportDirectory.resolve("Test1.json")).doesNotExist();
        Assertions.assertThat(reportDirectory.resolve("Test2.html")).doesNotExist();
        Assertions.assertThat(reportDirectory.resolve("Test2.json")).doesNotExist();

        CatsTestCaseSummary firstSummary = CatsTestCaseSummary.fromCatsTestCase(first);
        CatsTestCaseSummary secondSummary = CatsTestCaseSummary.fromCatsTestCase(second);
        ExecutionStatisticsListener stats = new ExecutionStatisticsListener();
        stats.increaseErrors("/pets");
        stats.increaseErrors("/pets");
        ProblemReportFixtures.writeSummary(htmlExporter, List.of(firstSummary, secondSummary), stats.snapshot(false, "fail"));
        Assertions.assertThat(firstSummary.isFilesOmitted()).isFalse();
        Assertions.assertThat(secondSummary.isFilesOmitted()).isTrue();
        Assertions.assertThat(secondSummary.isHtmlOmitted()).isFalse();

        ReportingArguments harArgs = CommandLine.populateCommand(new ReportingArguments(), "--reportFormat", "HTML_JS,HAR");
        TestCaseExporterHtmlJs harExporter = new TestCaseExporterHtmlJs(
                harArgs, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        harExporter.setFilterArguments(lintFilter);
        harExporter.appVersion = "test-version";
        harExporter.initPath(reportDirectory.toString());
        harExporter.writeTestCase(lintCase("Test 3"));

        Assertions.assertThat(reportDirectory.resolve("Test3.html")).exists();
        Assertions.assertThat(reportDirectory.resolve("Test3.json")).exists();
    }

    @Test
    void shouldWritePerformanceReportWithDetailedStatisticsAndAddedOperations() throws Exception {
        ReportingArguments perfArgs = CommandLine.populateCommand(
                new ReportingArguments(), "--printExecutionStatistics", "--printDetailedExecutionStatistics");
        TestCaseExporterHtmlOnly exporter = new TestCaseExporterHtmlOnly(
                perfArgs, new CatsGlobalContext(), new ProcessingArguments(), new StopArguments());
        exporter.setDirectoryCleaner(new ReportDirectoryCleaner());
        exporter.setAddedOperations(null);
        exporter.setAddedOperations(List.of("GET /pets"));
        exporter.initPath(reportDirectory.toString());

        List<CatsTestCaseExecutionSummary> summaries = List.of(
                new CatsTestCaseExecutionSummary("Test 1", "/pets", "GET", 15L),
                new CatsTestCaseExecutionSummary("Test 2", "/pets", "GET", 45L),
                new CatsTestCaseExecutionSummary("Test 3", "/single", "POST", 10L));

        exporter.writePerformanceReport(summaries);

        Path perfFile = reportDirectory.resolve("execution_times.json");
        Assertions.assertThat(perfFile).exists();
        Assertions.assertThat(Files.readString(perfFile))
                .contains("GET /pets", "Test 1", "Test 2")
                .doesNotContain("/single");
    }

    private static CatsTestCase lintCase(String testId) {
        CatsTestCase tc = new CatsTestCase();
        tc.setTestId(testId);
        tc.setScenario("Check contract lint rule");
        tc.setResult("error");
        tc.setResultReason("Missing description");
        tc.setResultDetails("Description is missing");
        tc.setFuzzer("OperationDescriptionLinter");
        tc.setContractPath("/pets");
        tc.setRequest(CatsRequest.builder().httpMethod("GET").url("http://empty/pets").build());
        tc.setResponse(CatsResponse.builder().responseCode(999).body("{}").build());
        return tc;
    }

    private static CatsTestCaseSummary errorSummary(String reason) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 1");
        testCase.setScenario("scenario");
        testCase.setResult("error");
        testCase.setResultReason(reason);
        testCase.setResultDetails("");
        testCase.setFuzzer("HappyPath");
        testCase.setContractPath("/sys/health");
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").build());
        testCase.setResponse(CatsResponse.builder().responseCode(503).responseTimeInMs(10).body("{}").build());
        return CatsTestCaseSummary.fromCatsTestCase(testCase);
    }

    private static CatsTestCaseSummary summary() {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 1");
        testCase.setScenario("A report scenario");
        testCase.setResult("success");
        testCase.setResultReason("Response matches expectations");
        testCase.setResultDetails("");
        testCase.setFuzzer("HappyPathFuzzer");
        testCase.setContractPath("/customers");
        testCase.setRequest(CatsRequest.builder().httpMethod("POST").build());
        testCase.setResponse(CatsResponse.builder().responseCode(201).responseTimeInMs(12).body("{}").build());
        return CatsTestCaseSummary.fromCatsTestCase(testCase);
    }

}
