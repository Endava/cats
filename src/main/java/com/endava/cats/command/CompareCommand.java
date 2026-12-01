package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.report.BaselineComparisonEngine;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import lombok.Getter;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemException;

/**
 * Compares the persisted problem occurrences of two CATS summaries.
 */
@CommandLine.Command(
        name = "compare",
        aliases = {"diff"},
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Compare problem occurrences in two cats-report folders or cats-summary-report.json files.",
        abbreviateSynopsis = true,
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:No new regressions detected compared to baseline",
                "@|bold 1|@:New error occurrences (or warnings with --failOnNewWarnings)",
                "@|bold 2|@:Usage error: missing, invalid or incompatible report",
                "@|bold 3|@:Runtime error: a report could not be read or an internal execution error occurred"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Compare a baseline report folder against a PR report folder:",
                "    cats compare --baseline baseline-report --target pr-report",
                "", "  Compare two reports and output JSON, failing on new warnings as well:",
                "    cats compare --baseline baseline/cats-summary-report.json --target current/cats-summary-report.json --failOnNewWarnings -j"},
        synopsisHeading = "%nUsage: ",
        versionProvider = VersionProvider.class)
@Unremovable
public class CompareCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @CommandLine.Option(names = {"--baseline"}, required = true,
            description = "Baseline cats-report folder or cats-summary-report.json file.")
    File baseline;

    @CommandLine.Option(names = {"--target"}, required = true,
            description = "Target (current/PR) cats-report folder or cats-summary-report.json file.")
    File target;

    @CommandLine.Option(names = {"--failOnNewWarnings"},
            description = "Also exit with code 1 when new warnings are introduced. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    boolean failOnNewWarnings;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output the comparison result as JSON.")
    boolean json;

    @Getter
    private int exitCode = CatsExitCode.OK;

    @Getter
    private ComparisonResult lastResult;

    @Override
    public void run() {
        exitCode = CatsExitCode.OK;
        lastResult = null;
        try {
            compareReports();
            exitCode = lastResult.regression() ? CatsExitCode.FINDINGS : CatsExitCode.OK;
        } catch (FileSystemException e) {
            logger.error("Failed to read reports: {}: {}", e.getClass().getSimpleName(), e.getMessage());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        } catch (IOException | UnsupportedReportException e) {
            logger.error("Failed to compare reports: {}", e.getMessage());
            exitCode = CatsExitCode.USAGE;
        } catch (RuntimeException e) {
            logger.error("Failed to compare reports: {}", e.toString());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    private void compareReports() throws IOException {
        var reports = new BaselineComparisonEngine.Reports(baseline.toString(), target.toString(),
                BaselineComparisonEngine.loadReport(baseline.toPath()), BaselineComparisonEngine.loadReport(target.toPath()));
        lastResult = BaselineComparisonEngine.compare(reports, failOnNewWarnings);
        if (json) {
            logger.noFormat(JsonUtils.GSON.toJson(lastResult));
        } else {
            BaselineComparisonEngine.renderToConsole(logger, lastResult, reports);
        }
    }
}
