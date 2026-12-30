package com.endava.cats.report;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.report.har.HarArchiveBuilder;
import com.github.mustachejava.Mustache;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Concrete {@link TestCaseExporter} that streams an HTTP Archive (HAR 1.2) file ({@code cats-report.har})
 * by sequentially reading the already-masked {@code TestN.json} files from disk at summary time.
 */
@Singleton
@Named("har")
public class TestCaseExporterHar extends TestCaseExporter {
    public static final String HAR_REPORT_FILE = "cats-report.har";

    @Inject
    public TestCaseExporterHar(ReportingArguments reportingArguments,
                               CatsGlobalContext catsGlobalContext,
                               ProcessingArguments processingArguments,
                               StopArguments stopArguments) {
        super(reportingArguments, catsGlobalContext, processingArguments, stopArguments);
    }

    @Override
    @DryRun
    public void writeTestCase(CatsTestCase testCase) {
        writeJsonTestCase(testCase);
    }

    @Override
    public void writeSummary(List<CatsTestCaseSummary> summaries, ExecutionSummary executionSummary, List<Problem> problems) {
        Path reportDir = getReportingPath();
        try {
            ReportFileWriter.write(reportDir.resolve(HAR_REPORT_FILE), writer -> {
                try (Stream<CatsTestCase> testCaseStream = streamTestCases(reportDir, summaries)) {
                    HarArchiveBuilder.writeStreaming(writer, testCaseStream, getAppVersion(), reportingArguments);
                }
            });
        } catch (IOException e) {
            throw reportFailure("Unable to write HAR " + HAR_REPORT_FILE, e);
        }
    }

    private static Stream<CatsTestCase> streamTestCases(Path reportDir, List<CatsTestCaseSummary> summaries) {
        return Optional.ofNullable(summaries).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .sorted()
                .map(summary -> reportDir.resolve(summary.getKey() + ".json"))
                .map(CatsTestCase::readTestCaseFile)
                .flatMap(Optional::stream);
    }

    @Override
    public String[] getSpecificHelperFiles() {
        return new String[0];
    }

    @Override
    public ReportingArguments.ReportFormat reportFormat() {
        return ReportingArguments.ReportFormat.HAR;
    }

    @Override
    public Mustache getSummaryTemplate() {
        return SUMMARY_MUSTACHE;
    }

    @Override
    public String getSummaryReportTitle() {
        return HAR_REPORT_FILE;
    }
}
