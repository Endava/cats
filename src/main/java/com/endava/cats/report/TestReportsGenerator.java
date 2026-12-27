package com.endava.cats.report;

import com.endava.cats.args.ReportingArguments;
import com.endava.cats.exception.CatsException;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseExecutionSummary;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.util.SensitiveDataPolicy;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A class responsible for generating test reports based on the provided test case exporters and reporting arguments.
 * It initializes the report generation path, writes test cases, helper files, summaries, errors by reason, and performance reports.
 */
@Singleton
public class TestReportsGenerator {
    private static final Set<ReportingArguments.ReportFormat> FORMATS_READING_TEST_FILES = Set.of(
            ReportingArguments.ReportFormat.HAR, ReportingArguments.ReportFormat.WFC_REPORT);
    private final Map<ReportingArguments.ReportFormat, TestCaseExporter> exportersByFormat;
    private final ReportingArguments reportingArguments;
    private final AtomicReference<ReportCleanupProgressObserver> cleanupProgressObserver =
            new AtomicReference<>(ReportCleanupProgressObserver.NOOP);

    /**
     * Constructs a new TestReportsGenerator with the specified test case exporters and reporting arguments.
     *
     * @param testCaseExporters the instance of TestCaseExporter to be used for generating reports
     * @param reportingArguments the reporting arguments that determine the report format
     */
    public TestReportsGenerator(Instance<TestCaseExporter> testCaseExporters,
                                ReportingArguments reportingArguments) {
        this.exportersByFormat = testCaseExporters.stream()
                .collect(Collectors.toMap(TestCaseExporter::reportFormat, Function.identity(),
                        (first, _) -> {
                            throw new CatsException("Multiple report exporters registered for format " + first.reportFormat());
                        }, LinkedHashMap::new));
        this.reportingArguments = reportingArguments;
        resolveSelectedExporters();
    }

    private List<TestCaseExporter> resolveSelectedExporters() {
        List<ReportingArguments.ReportFormat> selectedFormats = reportingArguments.getReportFormat().stream()
                .distinct()
                .toList();
        if (selectedFormats.isEmpty()) {
            throw new CatsException("At least one report format must be selected");
        }
        return selectedFormats.stream()
                .map(format -> findExporter(exportersByFormat, format))
                .toList();
    }

    private TestCaseExporter resolvePrimaryExporter() {
        return resolveSelectedExporters().getFirst();
    }

    private TestCaseExporter findExporter(Map<ReportingArguments.ReportFormat, TestCaseExporter> exportersByFormat,
                                          ReportingArguments.ReportFormat format) {
        TestCaseExporter exporter = exportersByFormat.get(format);
        if (exporter == null) {
            throw new CatsException("No report exporter registered for format " + format);
        }
        return exporter;
    }

    /**
     * Attaches an observer to receive report-folder cleanup progress callbacks.
     *
     * @param observer progress observer, or {@code null} to disable notifications
     */
    public void setCleanupProgressObserver(ReportCleanupProgressObserver observer) {
        this.cleanupProgressObserver.set(observer != null ? observer : ReportCleanupProgressObserver.NOOP);
    }

    /**
     * Initializes the path for the test case exporters to write reports.
     *
     * @param folder the folder where the reports will be written
     * @throws IOException if an I/O error occurs while initializing the path
     */
    public void initPath(String folder) throws IOException {
        reportingArguments.resetSensitiveData();
        ReportCleanupProgressObserver observer = cleanupProgressObserver.get();
        List<TestCaseExporter> currentExporters = resolveSelectedExporters();
        TestCaseExporter currentPrimary = currentExporters.getFirst();
        currentPrimary.initPath(folder, observer);
        for (TestCaseExporter exporter : currentExporters) {
            if (exporter != currentPrimary) {
                if (currentPrimary.getReportingPath() != null) {
                    exporter.shareReportingPath(currentPrimary.getReportingPath(), currentPrimary.getT0());
                } else {
                    exporter.initPath(folder, observer);
                }
            }
        }
    }

    /**
     * Waits for any asynchronous background report directory cleanup to finish before session exit.
     */
    public void awaitPendingCleanup() {
        resolvePrimaryExporter().awaitPendingCleanup(cleanupProgressObserver.get());
    }

    /**
     * Writes a format-independent test case artifact using the explicitly selected primary exporter.
     *
     * @param catsTestCase the test case to be written to the report
     */
    public void writeTestCase(CatsTestCase catsTestCase) {
        SensitiveDataPolicy.sanitize(catsTestCase, reportingArguments);
        List<TestCaseExporter> currentExporters = resolveSelectedExporters();
        if (reportingArguments.isSummaryOnly()) {
            currentExporters.stream()
                    .filter(exp -> FORMATS_READING_TEST_FILES.contains(exp.reportFormat()))
                    .findFirst()
                    .ifPresent(exp -> exp.writeTestCase(catsTestCase));
            return;
        }
        TestCaseExporter currentPrimary = currentExporters.getFirst();
        TestCaseExporter writerExporter = currentExporters.stream()
                .filter(exp -> exp.reportFormat() == ReportingArguments.ReportFormat.HTML_JS
                        || exp.reportFormat() == ReportingArguments.ReportFormat.HTML_ONLY)
                .findFirst()
                .orElse(currentPrimary);
        writerExporter.writeTestCase(catsTestCase);
    }

    /**
     * Writes helper files for the test case exporters.
     */
    public void writeHelperFiles() {
        resolveSelectedExporters().forEach(TestCaseExporter::writeHelperFiles);
    }

    /**
     * Records operations known to be newly added in this run (from {@code --changedSince}) on all selected exporters.
     *
     * @param addedOperations newly added operation identifiers ({@code METHOD /path})
     */
    public void setAddedOperations(List<String> addedOperations) {
        resolveSelectedExporters().forEach(exporter -> exporter.setAddedOperations(addedOperations));
    }

    /**
     * Writes a summary of the test case execution details.
     *
     * @param testCaseSummaryDetails the list of test case summaries to be written
     * @param problems the precomputed problems shared with the baseline gate
     * @param executionSummary the single execution snapshot shared by every exporter
     */
    public void writeSummary(List<CatsTestCaseSummary> testCaseSummaryDetails, ExecutionSummary executionSummary, List<Problem> problems) {
        resolveSelectedExporters().forEach(testCaseExporter ->
                testCaseExporter.writeSummary(testCaseSummaryDetails, executionSummary, problems));
    }

    /**
     * Writes errors by reason for the provided test case summary details.
     *
     * @param testCaseSummaryDetails the list of test case summaries containing error details
     */
    public void writeErrorsByReason(List<CatsTestCaseSummary> testCaseSummaryDetails) {
        resolvePrimaryExporter().writeErrorsByReason(testCaseSummaryDetails);
    }


    /**
     * Writes a performance report based on the provided test case execution details.
     *
     * @param testCaseExecutionDetails the list of test case execution summaries to be included in the performance report
     */
    public void writePerformanceReport(List<CatsTestCaseExecutionSummary> testCaseExecutionDetails) {
        resolvePrimaryExporter().writePerformanceReport(testCaseExecutionDetails);
    }

    /**
     * Prints execution details through the explicitly selected primary exporter.
     */
    public void printExecutionDetails(ExecutionSummary executionSummary) {
        resolvePrimaryExporter().printExecutionDetails(executionSummary);
    }

    /**
     * Prints execution details including deduplicated problem counts through the explicitly selected primary exporter.
     */
    public void printExecutionDetails(ExecutionSummary executionSummary, List<Problem> problems) {
        resolvePrimaryExporter().printExecutionDetails(executionSummary, problems);
    }

    public void writeTopFuzzers(List<CatsTestCaseSummary> testCaseSummaries) {
        resolvePrimaryExporter().writeTopFuzzers(testCaseSummaries);
    }

    public Path getReportingPath() {
        return resolvePrimaryExporter().getReportingPath();
    }
}
