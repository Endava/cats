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
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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
        Path target = Paths.get(reportDir.toFile().getAbsolutePath(), HAR_REPORT_FILE);
        Stream<CatsTestCase> testCaseStream = Optional.ofNullable(summaries).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .sorted()
                .map(summary -> reportDir.resolve(summary.getKey() + ".json"))
                .map(CatsTestCase::readTestCaseFile)
                .flatMap(Optional::stream);

        try (Writer writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
            HarArchiveBuilder.writeStreaming(writer, testCaseStream, getAppVersion(), reportingArguments);
        } catch (IOException e) {
            throw reportFailure("Unable to write HAR " + HAR_REPORT_FILE, e);
        }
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
