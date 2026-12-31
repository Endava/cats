package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.exception.CatsException;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseExecutionSummary;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.model.ProcessingError;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.Instance;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import picocli.CommandLine;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@QuarkusTest
class TestReportsGeneratorTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldShareOneExecutionSummaryWithEveryReportConsumer() {
        TestCaseExporter htmlExporter = Mockito.mock(TestCaseExporter.class);
        TestCaseExporter junitExporter = Mockito.mock(TestCaseExporter.class);
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        ExecutionSummary summary = new ExecutionSummary(5, 4, 3, 0, 1, 1, 0, 0,
                Map.of(200, 3), Map.of("/orders", 1L), false, "fail on errors", RunOutcome.completed());

        Mockito.when(exporters.stream()).thenReturn(Stream.of(htmlExporter, junitExporter));
        Mockito.when(reportingArguments.getReportFormat()).thenReturn(List.of(
                ReportingArguments.ReportFormat.HTML_ONLY, ReportingArguments.ReportFormat.JUNIT));
        Mockito.when(htmlExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HTML_ONLY);
        Mockito.when(junitExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.JUNIT);
        TestReportsGenerator generator = new TestReportsGenerator(exporters, reportingArguments);

        var problems = List.of(ComparisonFixtures.problem("problem-a", com.endava.cats.model.ProblemKind.SERVER_ERROR, 1));
        generator.writeSummary(List.of(), summary, problems);
        generator.printExecutionDetails(summary, problems);

        Mockito.verify(htmlExporter).writeSummary(Mockito.eq(List.of()), Mockito.same(summary), Mockito.same(problems));
        Mockito.verify(junitExporter).writeSummary(Mockito.eq(List.of()), Mockito.same(summary), Mockito.same(problems));
        Mockito.verify(htmlExporter).printExecutionDetails(summary, problems);
        Mockito.verify(junitExporter, Mockito.never()).printExecutionDetails(Mockito.any(), Mockito.anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldChoosePrimaryExporterByRequestedFormatRatherThanCdiOrder() {
        TestCaseExporter junitExporter = Mockito.mock(TestCaseExporter.class);
        TestCaseExporter htmlExporter = Mockito.mock(TestCaseExporter.class);
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        CatsTestCase testCase = new CatsTestCase();

        Mockito.when(exporters.stream()).thenReturn(Stream.of(junitExporter, htmlExporter));
        Mockito.when(reportingArguments.getReportFormat()).thenReturn(List.of(
                ReportingArguments.ReportFormat.HTML_ONLY, ReportingArguments.ReportFormat.JUNIT));
        Mockito.when(htmlExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HTML_ONLY);
        Mockito.when(junitExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.JUNIT);

        TestReportsGenerator generator = new TestReportsGenerator(exporters, reportingArguments);
        generator.writeTestCase(testCase);

        Mockito.verify(htmlExporter).writeTestCase(testCase);
        Mockito.verify(junitExporter, Mockito.never()).writeTestCase(Mockito.any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSanitizeSensitiveDataBeforeWritingTestCase() {
        TestCaseExporter exporter = Mockito.mock(TestCaseExporter.class);
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        ReportingArguments reportingArguments = new ReportingArguments();
        Mockito.when(exporters.stream()).thenReturn(Stream.of(exporter));
        Mockito.when(exporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HTML_JS);
        CatsTestCase testCase = new CatsTestCase();
        testCase.setRequest(CatsRequest.builder()
                .headers(List.of(new KeyValuePair<>("Authorization", "Bearer secret")))
                .url("https://service.test/items?access_token=secret")
                .build());
        testCase.setFullRequestPath(testCase.getRequest().getUrl());
        testCase.setPath(testCase.getRequest().getUrl());
        testCase.setContractPath(testCase.getRequest().getUrl());
        testCase.setResponse(CatsResponse.builder()
                .headers(List.of(new KeyValuePair<>("Set-Cookie", "session=secret")))
                .build());

        TestReportsGenerator generator = new TestReportsGenerator(exporters, reportingArguments);
        generator.writeTestCase(testCase);

        Assertions.assertThat(testCase.getRequest().getHeaders().getFirst().getValue()).isEqualTo("$$Authorization");
        Assertions.assertThat(testCase.getRequest().getUrl()).contains("access_token=$$ACCESS_TOKEN").doesNotContain("secret");
        Assertions.assertThat(testCase.getFullRequestPath()).doesNotContain("secret");
        Assertions.assertThat(testCase.getPath()).doesNotContain("secret");
        Assertions.assertThat(testCase.getContractPath()).doesNotContain("secret");
        Assertions.assertThat(testCase.getResponse().getHeaders().getFirst().getValue()).isEqualTo(SensitiveDataPolicy.REDACTED);
        Assertions.assertThat(reportingArguments.getReplayEnvironmentVariables())
                .containsExactlyInAnyOrder("Authorization", "ACCESS_TOKEN");
        Mockito.verify(exporter).writeTestCase(testCase);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSkipPerTestFilesWhenSummaryOnlyEnabledUnlessAReportIsBuiltFromThem() {
        TestCaseExporter htmlExporter = Mockito.mock(TestCaseExporter.class);
        TestCaseExporter junitExporter = Mockito.mock(TestCaseExporter.class);
        TestCaseExporter harExporter = Mockito.mock(TestCaseExporter.class);
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        Mockito.when(exporters.stream()).thenReturn(Stream.of(htmlExporter, junitExporter, harExporter));
        Mockito.when(htmlExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HTML_JS);
        Mockito.when(junitExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.JUNIT);
        Mockito.when(harExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HAR);

        ReportingArguments summaryOnlyArgs = CommandLine.populateCommand(
                new ReportingArguments(), "--reportFormat", "HTML_JS,JUNIT", "--summaryOnly");
        TestReportsGenerator generator = new TestReportsGenerator(exporters, summaryOnlyArgs);
        CatsTestCase testCase = new CatsTestCase();
        testCase.setRequest(CatsRequest.builder()
                .headers(List.of(new KeyValuePair<>("Authorization", "Bearer top-secret")))
                .build());

        generator.writeTestCase(testCase);

        Assertions.assertThat(testCase.getRequest().getHeaders().getFirst().getValue()).isEqualTo("$$Authorization");
        Mockito.verify(htmlExporter, Mockito.never()).writeTestCase(Mockito.any());
        Mockito.verify(junitExporter, Mockito.never()).writeTestCase(Mockito.any());

        Mockito.when(exporters.stream()).thenReturn(Stream.of(htmlExporter, junitExporter, harExporter));
        ReportingArguments harSummaryOnlyArgs = CommandLine.populateCommand(
                new ReportingArguments(), "--reportFormat", "HTML_JS,HAR", "--summaryOnly");
        TestReportsGenerator harGenerator = new TestReportsGenerator(exporters, harSummaryOnlyArgs);
        harGenerator.writeTestCase(testCase);

        Mockito.verify(htmlExporter, Mockito.never()).writeTestCase(Mockito.any());
        Mockito.verify(harExporter).writeTestCase(testCase);

        TestCaseExporter wfcExporter = Mockito.mock(TestCaseExporter.class);
        Mockito.when(wfcExporter.reportFormat()).thenReturn(ReportingArguments.ReportFormat.WFC_REPORT);
        Mockito.when(exporters.stream()).thenReturn(Stream.of(htmlExporter, wfcExporter));
        new TestReportsGenerator(exporters, CommandLine.populateCommand(
                new ReportingArguments(), "--reportFormat", "HTML_JS,WFC_REPORT", "--summaryOnly")).writeTestCase(testCase);

        Mockito.verify(htmlExporter, Mockito.never()).writeTestCase(Mockito.any());
        Mockito.verify(wfcExporter).writeTestCase(testCase);
    }

    @Test
    void shouldCreateSummaryReportContextAcrossAllOutcomesAndBranches() {
        CatsTestReport failingReport = CatsTestReport.builder()
                .warnings(2).success(7).errors(1).reportedResults(10).requestsAttempted(10)
                .authErrors(1).ioErrors(2).timestamp("2026-10-19").executionTime(15).catsVersion("14.0.1")
                .runStatus("LIMIT_REACHED").runStatusDetails("stopped").qualityGatePassed(false)
                .qualityGateDescription("failed gate").randomSeed(42L).successfulResourceReuseEnabled(true)
                .stopAfterTests(100).stopAfterErrors(5).stopAfterTimeInSec(60)
                .processingErrors(List.of(
                        new ProcessingError(null, null, "global err"),
                        new ProcessingError("/items", "", "path err"),
                        new ProcessingError("", "POST", "method err"),
                        new ProcessingError("/items", "GET", "full err")))
                .testCases(List.of())
                .build();
        CatsConfiguration config = new CatsConfiguration(
                "14.0.1", "openapi.yaml", "http://localhost:8080", List.of(HttpMethod.GET), 5, 10L, 2, 4);

        for (RunOutcome outcome : List.of(
                RunOutcome.completed(),
                new RunOutcome(RunOutcome.Status.LIMIT_REACHED, "limit"),
                new RunOutcome(RunOutcome.Status.CANCELLED, "cancelled"),
                new RunOutcome(RunOutcome.Status.FAILED, "failed"))) {
            ExecutionSummary execSummary = new ExecutionSummary(10, 10, 7, 0, 2, 1, 1, 2,
                    Map.of(100, 1, 200, 7, 302, 1, 404, 1, 500, 1, 600, 1),
                    Map.of("/items", 1L), false, "failed gate", outcome);
            SummaryReportContext ctx = SummaryReportContext.create(failingReport, execSummary, config, true, "macOS", 12.34);
            assertPopulatedSummaryReportContext(ctx, execSummary.isQualityGateEvaluated());
        }

        CatsTestReport emptyReport = CatsTestReport.builder()
                .reportedResults(0).runStatus("COMPLETED").qualityGatePassed(true)
                .successfulResourceReuseEnabled(false).processingErrors(List.of()).testCases(List.of())
                .build();
        ExecutionSummary emptySummary = new ExecutionSummary(0, 0, 0, 0, 0, 0, 0, 0,
                Map.of(), Map.of(), true, "passed", RunOutcome.completed());
        SummaryReportContext emptyCtx = SummaryReportContext.create(emptyReport, emptySummary, null, false, "Linux", 0.0);
        Assertions.assertThat(emptyCtx.getQualityGateStatus()).isEqualTo("PASSED");
        Assertions.assertThat(emptyCtx.getQualityGateResult()).isEqualTo("success");
        Assertions.assertThat(emptyCtx.getResourceReuseStatus()).isEqualTo("Disabled");
        Assertions.assertThat(emptyCtx.isHasStopLimits()).isFalse();
        Assertions.assertThat(emptyCtx.isHasProcessingErrors()).isFalse();
        Assertions.assertThat(emptyCtx.isHasResponseCodes()).isFalse();
        Assertions.assertThat(emptyCtx.isHasFailingPaths()).isFalse();
        Assertions.assertThat(emptyCtx.getSuccessPercentage()).isZero();

        CatsTestReport defaultUnavailable = CatsTestReport.builder()
                .runStatus("COMPLETED").stopAfterConsecutiveUnavailable(50L).processingErrors(List.of()).testCases(List.of()).build();
        CatsTestReport customUnavailable = CatsTestReport.builder()
                .runStatus("COMPLETED").stopAfterConsecutiveUnavailable(15L).processingErrors(List.of()).testCases(List.of()).build();
        CatsTestReport disabledUnavailable = CatsTestReport.builder()
                .runStatus("COMPLETED").stopAfterConsecutiveUnavailable(0L).processingErrors(List.of()).testCases(List.of()).build();

        Assertions.assertThat(SummaryReportContext.create(defaultUnavailable, emptySummary, null, false, "Linux", 0.0).getStopLimits())
                .isEmpty();
        Assertions.assertThat(SummaryReportContext.create(customUnavailable, emptySummary, null, false, "Linux", 0.0).getStopLimits())
                .containsExactly(new SummaryReportContext.StopLimit("Unavailable", 15L, " consecutive"));
        Assertions.assertThat(SummaryReportContext.create(disabledUnavailable, emptySummary, null, false, "Linux", 0.0).getStopLimits())
                .containsExactly(new SummaryReportContext.StopLimit("Unavailable", 0L, " (disabled)"));
    }

    private static void assertPopulatedSummaryReportContext(SummaryReportContext ctx, boolean gateEvaluated) {
        Assertions.assertThat(ctx.getQualityGateStatus()).isEqualTo(gateEvaluated ? "FAILED" : "NOT EVALUATED");
        Assertions.assertThat(ctx.getQualityGateResult()).isEqualTo(gateEvaluated ? "error" : "warn");
        Assertions.assertThat(ctx.getResourceReuseStatus()).isEqualTo("Enabled");
        Assertions.assertThat(ctx.isHasStopLimits()).isTrue();
        Assertions.assertThat(ctx.getStopLimits()).hasSize(3);
        Assertions.assertThat(ctx.isHasProcessingErrors()).isTrue();
        Assertions.assertThat(ctx.getProcessingErrors()).extracting(SummaryReportContext.ProcessingErrorEntry::operation)
                .containsExactly("Global", "/items", "POST", "GET /items");
        Assertions.assertThat(ctx.isHasResponseCodes()).isTrue();
        Assertions.assertThat(ctx.getResponseCodeDistribution()).extracting(SummaryReportContext.ResponseCodeEntry::family)
                .containsExactly("other", "2xx", "3xx", "4xx", "5xx", "other");
        Assertions.assertThat(ctx.isHasFailingPaths()).isTrue();
        Assertions.assertThat(ctx.getContractName()).isEqualTo("openapi.yaml");
        Assertions.assertThat(ctx.getBaseUrl()).isEqualTo("http://localhost:8080");
        Assertions.assertThat(ctx.getHttpMethods()).containsExactly("get");
        Assertions.assertThat(ctx.getFuzzers()).isEqualTo(5);
        Assertions.assertThat(ctx.getTotalFuzzers()).isEqualTo(10);
        Assertions.assertThat(ctx.getPaths()).isEqualTo(2);
        Assertions.assertThat(ctx.getTotalPaths()).isEqualTo(4);
        Assertions.assertThat(ctx.getProfile()).isEqualTo("full");
        assertPopulatedSummaryMetrics(ctx);
    }

    private static void assertPopulatedSummaryMetrics(SummaryReportContext ctx) {
        Assertions.assertThat(ctx.getWarnings()).isEqualTo("2");
        Assertions.assertThat(ctx.getSuccess()).isEqualTo("7");
        Assertions.assertThat(ctx.getErrors()).isEqualTo("1");
        Assertions.assertThat(ctx.getErrorsJunit()).isEqualTo("0");
        Assertions.assertThat(ctx.getFailuresJunit()).isEqualTo("0");
        Assertions.assertThat(ctx.getTestsReported()).isEqualTo("10");
        Assertions.assertThat(ctx.getReportedResults()).isEqualTo("10");
        Assertions.assertThat(ctx.getAuthErrors()).isEqualTo("1");
        Assertions.assertThat(ctx.getIoErrors()).isEqualTo("2");
        Assertions.assertThat(ctx.getTimestamp()).isEqualTo("2026-10-19");
        Assertions.assertThat(ctx.getTimestampIso()).isNotBlank();
        Assertions.assertThat(ctx.getTestCases()).isEmpty();
        Assertions.assertThat(ctx.getTestSuites()).isEmpty();
        Assertions.assertThat(ctx.getExecution()).isNotBlank();
        Assertions.assertThat(ctx.getTime()).isEqualTo(15);
        Assertions.assertThat(ctx.getVersion()).isEqualTo("14.0.1");
        Assertions.assertThat(ctx.isJavascript()).isTrue();
        Assertions.assertThat(ctx.getOs()).isEqualTo("macOS");
        Assertions.assertThat(ctx.getAverageResponseTime()).isNotBlank();
        Assertions.assertThat(ctx.getRunStatus()).isEqualTo("Limit reached");
        Assertions.assertThat(ctx.getRunStatusDetails()).isEqualTo("stopped");
        Assertions.assertThat(ctx.getRunStatusResult()).isNotBlank();
        Assertions.assertThat(ctx.getQualityGateDescription()).isEqualTo("failed gate");
        Assertions.assertThat(ctx.getRandomSeed()).isEqualTo(42L);
        Assertions.assertThat(ctx.getWarnPercentage()).isEqualTo(20.0);
        Assertions.assertThat(ctx.getErrorPercentage()).isEqualTo(10.0);
        Assertions.assertThat(ctx.getSuccessPercentage()).isEqualTo(70.0);
        Assertions.assertThat(ctx.getProblemPage().hasProblems()).isFalse();
        Assertions.assertThat(ctx.getTopFailingPaths()).hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRejectDuplicateEmptyOrUnknownReportFormats() {
        TestCaseExporter firstHtml = Mockito.mock(TestCaseExporter.class);
        TestCaseExporter secondHtml = Mockito.mock(TestCaseExporter.class);
        Mockito.when(firstHtml.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HTML_ONLY);
        Mockito.when(secondHtml.reportFormat()).thenReturn(ReportingArguments.ReportFormat.HTML_ONLY);
        Instance<TestCaseExporter> duplicateInstance = Mockito.mock(Instance.class);
        Mockito.when(duplicateInstance.stream()).thenReturn(Stream.of(firstHtml, secondHtml));
        ReportingArguments args = Mockito.mock(ReportingArguments.class);
        Mockito.when(args.getReportFormat()).thenReturn(List.of(ReportingArguments.ReportFormat.HTML_ONLY));

        Assertions.assertThatThrownBy(() -> new TestReportsGenerator(duplicateInstance, args))
                .isInstanceOf(CatsException.class)
                .hasMessageContaining("Multiple report exporters");

        Instance<TestCaseExporter> singleInstance = Mockito.mock(Instance.class);
        Mockito.when(singleInstance.stream()).thenReturn(Stream.of(firstHtml));
        Mockito.when(args.getReportFormat()).thenReturn(List.of());
        Assertions.assertThatThrownBy(() -> new TestReportsGenerator(singleInstance, args))
                .isInstanceOf(CatsException.class)
                .hasMessageContaining("At least one report format");

        Mockito.when(singleInstance.stream()).thenReturn(Stream.of(firstHtml));
        Mockito.when(args.getReportFormat()).thenReturn(List.of(ReportingArguments.ReportFormat.SARIF));
        Assertions.assertThatThrownBy(() -> new TestReportsGenerator(singleInstance, args))
                .isInstanceOf(CatsException.class)
                .hasMessageContaining("No report exporter registered");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldDelegateLifecycleHelperAndReportingOperationsAcrossSelectedExporters() throws Exception {
        TestCaseExporter primary = Mockito.mock(TestCaseExporter.class);
        TestCaseExporter secondary = Mockito.mock(TestCaseExporter.class);
        Instance<TestCaseExporter> exporters = Mockito.mock(Instance.class);
        ReportingArguments reportingArguments = new ReportingArguments();
        CommandLine.populateCommand(reportingArguments, "--reportFormat", "JUNIT,SARIF");

        Mockito.when(exporters.stream()).thenReturn(Stream.of(primary, secondary));
        Mockito.when(primary.reportFormat()).thenReturn(ReportingArguments.ReportFormat.JUNIT);
        Mockito.when(secondary.reportFormat()).thenReturn(ReportingArguments.ReportFormat.SARIF);
        Path sharedPath = Path.of("cats-report");
        Mockito.when(primary.getReportingPath()).thenReturn(sharedPath);
        Mockito.when(primary.getT0()).thenReturn(1234L);

        TestReportsGenerator generator = new TestReportsGenerator(exporters, reportingArguments);
        ReportCleanupProgressObserver observer = Mockito.mock(ReportCleanupProgressObserver.class);
        generator.setCleanupProgressObserver(observer);
        generator.initPath("cats-report");
        Mockito.verify(primary).initPath("cats-report", observer);
        Mockito.verify(secondary).shareReportingPath(sharedPath, 1234L);

        Mockito.when(primary.getReportingPath()).thenReturn(null);
        generator.setCleanupProgressObserver(null);
        generator.initPath("cats-report");
        Mockito.verify(secondary).initPath("cats-report", ReportCleanupProgressObserver.NOOP);

        generator.awaitPendingCleanup();
        Mockito.verify(primary).awaitPendingCleanup(ReportCleanupProgressObserver.NOOP);

        CatsTestCase tc = new CatsTestCase();
        generator.writeTestCase(tc);
        Mockito.verify(primary).writeTestCase(tc);

        generator.writeHelperFiles();
        Mockito.verify(primary).writeHelperFiles();
        Mockito.verify(secondary).writeHelperFiles();

        List<String> added = List.of("GET /new");
        generator.setAddedOperations(added);
        Mockito.verify(primary).setAddedOperations(added);
        Mockito.verify(secondary).setAddedOperations(added);

        List<CatsTestCaseSummary> summaries = List.of();
        generator.writeErrorsByReason(summaries);
        Mockito.verify(primary).writeErrorsByReason(summaries);

        List<CatsTestCaseExecutionSummary> perf = List.of();
        generator.writePerformanceReport(perf);
        Mockito.verify(primary).writePerformanceReport(perf);

        ExecutionSummary execSummary = new ExecutionSummary(0, 0, 0, 0, 0, 0, 0, 0,
                Map.of(), Map.of(), true, "ok", RunOutcome.completed());
        generator.printExecutionDetails(execSummary);
        Mockito.verify(primary).printExecutionDetails(execSummary);

        generator.writeTopFuzzers(summaries);
        Mockito.verify(primary).writeTopFuzzers(summaries);

        Mockito.when(primary.getReportingPath()).thenReturn(sharedPath);
        Assertions.assertThat(generator.getReportingPath()).isEqualTo(sharedPath);
        Assertions.assertThat(ProblemKind.SERVER_ERROR).isNotNull();
    }
}
