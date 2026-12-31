package com.endava.cats.report;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.IntStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

@QuarkusTest
class TestCaseExporterJunitTest {

    @TempDir
    Path reportDirectory;

    @Test
    void shouldExposeTheTypedSummaryContextToJunitTemplates() throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());
        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();
        statistics.increaseSuccess("/customers");
        ExecutionSummary executionSummary = statistics.snapshot(true, "Default: fail on any error");
        TestCaseExporterJunit exporter = new TestCaseExporterJunit(reportingArguments, new CatsGlobalContext(),
                processingArguments, stopArguments);
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());

        Assertions.assertThat(exporter.getSpecificHelperFiles()).isEmpty();
        Assertions.assertThat(exporter.reportFormat()).isEqualTo(ReportingArguments.ReportFormat.JUNIT);
        ProblemReportFixtures.writeSummary(exporter, List.of(summary()), executionSummary);

        Assertions.assertThat(Files.readString(reportDirectory.resolve("junit.xml")))
                .startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                .contains("name=\"CATS test-version\"", "tests=\"1\"", "HappyPathFuzzer")
                .containsPattern("timestamp=\"[^\"]+\"");
    }

    @Test
    void shouldMaintainStrictErrorFailureSkippedParityAndParseWithXmlDom() throws Exception {
        TestCaseExporterJunit exporter = createExporter();
        List<CatsTestCaseSummary> summaries = List.of(
                summary("Test 1", "HappyPathFuzzer", "/pets", "POST", "success", 201, 15, "All good", ""),
                summary("Test 2", "SqlInjectionFuzzer", "/pets", "POST", "error", 500, 250, "Unexpected response code: 500", "Server crashed"),
                summary("Test 3", "SqlInjectionFuzzer", "/pets", "POST", "error", 953, 5000, "Connection refused", "Transport error"),
                summary("Test 4", "SqlInjectionFuzzer", "/pets", "POST", "error", 0, 10, "Empty status", "Zero code"),
                summary("Test 5", "SqlInjectionFuzzer", "/pets", "POST", "error", 200, 30, "Unexpected behaviour: 200", "Validation bypass"),
                summary("Test 6", "SqlInjectionFuzzer", "/pets", "POST", "warn", 400, 12, "Undocumented response code", "Not in contract"),
                summary("Test 7", "PathCaseLinter", "/Pets", "####", "error", 999, 1, "Path not kebab-case", "Linter violation"));

        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();
        statistics.increaseSuccess("/pets");
        statistics.increaseErrors("/pets");
        statistics.increaseErrors("/pets");
        statistics.increaseErrors("/pets");
        statistics.increaseErrors("/pets");
        statistics.increaseWarns("/pets");
        statistics.increaseErrors("/Pets");
        ExecutionSummary executionSummary = statistics.snapshot(false, "Default: fail on any error");

        Locale previousLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.FRANCE);
            ProblemReportFixtures.writeSummary(exporter, summaries, executionSummary);
        } finally {
            Locale.setDefault(previousLocale);
        }

        String xml = Files.readString(reportDirectory.resolve("junit.xml"), StandardCharsets.UTF_8);
        Document doc = parseXml(xml);
        Element root = doc.getDocumentElement();
        Assertions.assertThat(root.getTagName()).isEqualTo("testsuites");
        Assertions.assertThat(root.getAttribute("tests")).isEqualTo("7");
        Assertions.assertThat(root.getAttribute("errors")).isEqualTo("3");
        Assertions.assertThat(root.getAttribute("failures")).isEqualTo("2");
        Assertions.assertThat(root.getAttribute("skipped")).isEqualTo("1");

        NodeList suites = root.getElementsByTagName("testsuite");
        Assertions.assertThat(suites.getLength()).isEqualTo(3);

        int totalErrors = 0;
        int totalFailures = 0;
        int totalSkipped = 0;
        int totalTests = 0;
        for (int i = 0; i < suites.getLength(); i++) {
            Element suite = (Element) suites.item(i);
            int suiteErrors = suite.getElementsByTagName("error").getLength();
            int suiteFailures = suite.getElementsByTagName("failure").getLength();
            int suiteSkipped = suite.getElementsByTagName("skipped").getLength();
            int suiteTests = suite.getElementsByTagName("testcase").getLength();
            Assertions.assertThat(suite.getAttribute("errors")).isEqualTo(String.valueOf(suiteErrors));
            Assertions.assertThat(suite.getAttribute("failures")).isEqualTo(String.valueOf(suiteFailures));
            Assertions.assertThat(suite.getAttribute("skipped")).isEqualTo(String.valueOf(suiteSkipped));
            Assertions.assertThat(suite.getAttribute("tests")).isEqualTo(String.valueOf(suiteTests));
            Assertions.assertThat(suite.getAttribute("time")).doesNotContain(",");
            totalErrors += suiteErrors;
            totalFailures += suiteFailures;
            totalSkipped += suiteSkipped;
            totalTests += suiteTests;
        }
        Assertions.assertThat(totalTests).isEqualTo(7);
        Assertions.assertThat(totalErrors).isEqualTo(3);
        Assertions.assertThat(totalFailures).isEqualTo(2);
        Assertions.assertThat(totalSkipped).isEqualTo(1);

        NodeList testCaseNodes = root.getElementsByTagName("testcase");
        Assertions.assertThat(((Element) testCaseNodes.item(0)).getAttribute("name")).isEqualTo("Test1 - POST /pets");
        Assertions.assertThat(((Element) testCaseNodes.item(6)).getAttribute("name")).isEqualTo("Test7 - /Pets");

        NodeList errorNodes = root.getElementsByTagName("error");
        Assertions.assertThat(((Element) errorNodes.item(0)).getAttribute("type")).isEqualTo("SERVER_ERROR_5XX");
        Assertions.assertThat(((Element) errorNodes.item(1)).getAttribute("type")).isEqualTo("TRANSPORT_ERROR");
        Assertions.assertThat(((Element) errorNodes.item(2)).getAttribute("type")).isEqualTo("TRANSPORT_ERROR");

        NodeList failureNodes = root.getElementsByTagName("failure");
        Assertions.assertThat(((Element) failureNodes.item(0)).getAttribute("type")).isEqualTo("UNEXPECTED_BEHAVIOUR");
        Assertions.assertThat(((Element) failureNodes.item(1)).getAttribute("type")).isEqualTo("CONTRACT_LINT");

        Element skippedNode = (Element) root.getElementsByTagName("skipped").item(0);
        Assertions.assertThat(skippedNode.getAttribute("type")).isEqualTo("warning");
        Assertions.assertThat(skippedNode.getAttribute("message")).isEqualTo("WARN - Undocumented response code");
    }

    @Test
    void shouldEmitRawIntegerCountsWithoutGroupingSeparatorsForLargeTestRuns() throws Exception {
        TestCaseExporterJunit exporter = createExporter();
        List<CatsTestCaseSummary> summaries = IntStream.rangeClosed(1, 1234)
                .mapToObj(i -> summary("Test " + i, "BulkFuzzer", "/items", "GET", "success", 200, 2, "OK", ""))
                .toList();
        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();
        IntStream.rangeClosed(1, 1234).forEach(_ -> statistics.increaseSuccess("/items"));

        ProblemReportFixtures.writeSummary(exporter, summaries, statistics.snapshot(true, "pass"));

        Document doc = parseXml(Files.readString(reportDirectory.resolve("junit.xml"), StandardCharsets.UTF_8));
        Element root = doc.getDocumentElement();
        Assertions.assertThat(root.getAttribute("tests")).isEqualTo("1234");
        Element suite = (Element) root.getElementsByTagName("testsuite").item(0);
        Assertions.assertThat(suite.getAttribute("tests")).isEqualTo("1234");
    }

    @Test
    void shouldSanitizeHostileControlCharactersAndSurrogatesIntoValidXml10() throws Exception {
        TestCaseExporterJunit exporter = createExporter();
        String hostile = "bad\u0000nul\u0007bel\u000Bvt\u000Cff\u001Besc\uD800loneHigh\uDC00loneLow\uFFFE\uFFFF<tag>&\"'😀";
        List<CatsTestCaseSummary> summaries = List.of(
                summary("Test 1", "ControlChar\u0000Fuzzer", "/items/\u0007id", "POST", "error", 500, 15, hostile, hostile),
                summary("Test 2", "ControlChar\u0000Fuzzer", "/items/\u001Bid", "POST", "error", 400, 15, hostile, hostile),
                summary("Test 3", "ControlChar\u0000Fuzzer", "/items", "POST", "warn", 200, 5, hostile, hostile));
        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();
        statistics.increaseErrors("/items");
        statistics.increaseErrors("/items");
        statistics.increaseWarns("/items");

        ProblemReportFixtures.writeSummary(exporter, summaries, statistics.snapshot(false, "fail"));

        String xml = Files.readString(reportDirectory.resolve("junit.xml"), StandardCharsets.UTF_8);
        Document doc = parseXml(xml);
        Element root = doc.getDocumentElement();
        Assertions.assertThat(root.getElementsByTagName("error").getLength()).isEqualTo(1);
        Assertions.assertThat(root.getElementsByTagName("failure").getLength()).isEqualTo(1);
        Assertions.assertThat(root.getElementsByTagName("skipped").getLength()).isEqualTo(1);
        Assertions.assertThat(root.getElementsByTagName("error").item(0).getTextContent())
                .contains("badnulbelvtffescloneHighloneLow<tag>&\"'😀")
                .doesNotContain("\u0000", "\u0007", "\u001B");
    }

    @Test
    void shouldFormatBlankReasonOrDetailsWithoutDanglingDelimiters() throws Exception {
        TestCaseExporterJunit exporter = createExporter();
        List<CatsTestCaseSummary> summaries = List.of(
                summary("Test 1", "FuzzerA", "/a", "GET", "error", 500, 10, "Server crash", ""),
                summary("Test 2", "FuzzerA", "/b", "GET", "error", 400, 10, "", "Only details"),
                summary("Test 3", "FuzzerA", "/c", "GET", "warn", 200, 10, "", ""));
        ExecutionStatisticsListener statistics = new ExecutionStatisticsListener();
        statistics.increaseErrors("/a");
        statistics.increaseErrors("/b");
        statistics.increaseWarns("/c");

        ProblemReportFixtures.writeSummary(exporter, summaries, statistics.snapshot(false, "fail"));

        Document doc = parseXml(Files.readString(reportDirectory.resolve("junit.xml"), StandardCharsets.UTF_8));
        Assertions.assertThat(doc.getElementsByTagName("error").item(0).getTextContent()).isEqualTo("Server crash");
        Assertions.assertThat(doc.getElementsByTagName("failure").item(0).getTextContent()).isEqualTo("Only details");
        Assertions.assertThat(doc.getElementsByTagName("skipped").item(0).getTextContent()).isEqualTo("WARN");
    }

    @Test
    void shouldWriteJsonWithoutHtmlForJunitAndSkipPerTestFilesWhenSummaryOnly() throws Exception {
        TestCaseExporterJunit defaultExporter = createExporter(false);
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test 1");
        testCase.setScenario("Lint check");
        testCase.setResult("error");
        testCase.setRequest(CatsRequest.builder().httpMethod("GET").url("http://localhost/pets").build());
        testCase.setResponse(CatsResponse.builder().responseCode(999).body("{}").build());

        defaultExporter.writeTestCase(testCase);

        Assertions.assertThat(reportDirectory.resolve("Test1.json")).exists();
        Assertions.assertThat(reportDirectory.resolve("Test1.html")).doesNotExist();

        Files.deleteIfExists(reportDirectory.resolve("Test1.json"));
        TestCaseExporterJunit summaryOnlyExporter = createExporter(true);
        summaryOnlyExporter.writeTestCase(testCase);

        Assertions.assertThat(reportDirectory.resolve("Test1.json")).doesNotExist();
        Assertions.assertThat(reportDirectory.resolve("Test1.html")).doesNotExist();

        FilterArguments lintFilter = new FilterArguments();
        lintFilter.setTotalCountType(FilterArguments.TotalCountType.LINTERS);
        defaultExporter.setFilterArguments(lintFilter);
        defaultExporter.writeTestCase(testCase);

        Assertions.assertThat(reportDirectory.resolve("Test1.json")).doesNotExist();
        Assertions.assertThat(reportDirectory.resolve("Test1.html")).doesNotExist();
    }

    private TestCaseExporterJunit createExporter() throws Exception {
        return createExporter(false);
    }

    private TestCaseExporterJunit createExporter(boolean summaryOnly) throws Exception {
        ReportingArguments reportingArguments = Mockito.mock(ReportingArguments.class);
        ProcessingArguments processingArguments = Mockito.mock(ProcessingArguments.class);
        StopArguments stopArguments = Mockito.mock(StopArguments.class);
        Mockito.when(reportingArguments.getOutputReportFolder()).thenReturn(reportDirectory.toString());
        Mockito.when(reportingArguments.getMaskedHeaders()).thenReturn(Set.of());
        Mockito.when(reportingArguments.isSummaryOnly()).thenReturn(summaryOnly);
        TestCaseExporterJunit exporter = new TestCaseExporterJunit(reportingArguments, new CatsGlobalContext(),
                processingArguments, stopArguments);
        exporter.appVersion = "test-version";
        exporter.initPath(reportDirectory.toString());
        return exporter;
    }

    private static Document parseXml(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static CatsTestCaseSummary summary() {
        return summary("Test 1", "HappyPathFuzzer", "/customers", "POST", "success", 201, 12,
                "Response matches expectations", "");
    }

    private static CatsTestCaseSummary summary(String id, String fuzzer, String path, String method,
                                               String result, int status, long timeMs, String reason, String details) {
        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId(id);
        testCase.setScenario("A report scenario");
        testCase.setResult(result);
        testCase.setResultReason(reason);
        testCase.setResultDetails(details);
        testCase.setFuzzer(fuzzer);
        testCase.setContractPath(path);
        testCase.setRequest(CatsRequest.builder().httpMethod(method).build());
        testCase.setResponse(CatsResponse.builder().responseCode(status).responseTimeInMs(timeMs).body("{}").build());
        return CatsTestCaseSummary.fromCatsTestCase(testCase);
    }
}
