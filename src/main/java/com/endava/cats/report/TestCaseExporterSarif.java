package com.endava.cats.report;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.openapi.handler.index.SpecPositionIndex;
import com.endava.cats.report.sarif.SarifModels.SarifLog;
import com.endava.cats.report.sarif.SarifReportBuilder;
import com.endava.cats.report.sarif.SarifReportBuilder.SarifBuildContext;
import com.github.mustachejava.Mustache;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;

/**
 * Concrete {@link TestCaseExporter} that generates an OASIS SARIF 2.1.0 report ({@code cats-report.sarif}).
 * Can be used standalone ({@code --reportFormat SARIF}) or combined with other formats ({@code --reportFormat HTML_JS,SARIF}).
 */
@Singleton
@Named("sarif")
public class TestCaseExporterSarif extends TestCaseExporter {
    public static final String SARIF_REPORT_FILE = "cats-report.sarif";
    private static final Gson SARIF_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    @Inject
    SpecPositionIndex specPositionIndex;

    @Inject
    public TestCaseExporterSarif(ReportingArguments reportingArguments,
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
        String contract = Optional.ofNullable(catsGlobalContext.getCatsConfiguration())
                .map(CatsConfiguration::contract)
                .orElse(null);
        SarifBuildContext context = new SarifBuildContext(getAppVersion(), contract, specPositionIndex, reportingArguments);
        SarifLog sarifLog = SarifReportBuilder.build(summaries, new SarifReportBuilder.SarifFindings(problems, ComparisonUnits.keysByTestId(problems)), context);

        try {
            Path target = Paths.get(getReportingPath().toFile().getAbsolutePath(), SARIF_REPORT_FILE);
            Files.write(target, SARIF_GSON.toJson(sarifLog).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw reportFailure("Unable to write SARIF " + SARIF_REPORT_FILE, e);
        }
    }

    @Override
    public String[] getSpecificHelperFiles() {
        return new String[0];
    }

    @Override
    public ReportingArguments.ReportFormat reportFormat() {
        return ReportingArguments.ReportFormat.SARIF;
    }

    @Override
    public Mustache getSummaryTemplate() {
        return SUMMARY_MUSTACHE;
    }

    @Override
    public String getSummaryReportTitle() {
        return SARIF_REPORT_FILE;
    }
}
