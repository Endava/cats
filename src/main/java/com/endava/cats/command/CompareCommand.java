package com.endava.cats.command;

import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.exception.UnsupportedReportException;
import com.endava.cats.report.BaselineComparisonEngine;
import com.endava.cats.report.ComparisonPolicy;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import lombok.Getter;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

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
                "@|bold 1|@:New or escalated error occurrences (or warnings with --failOnNewWarnings, new variants with --failOnNewVariants, unassessed target occurrences with --failOnNotComparable)",
                "@|bold 2|@:Usage error: missing, invalid or incompatible report",
                "@|bold 3|@:Runtime error: a report could not be read or an internal execution error occurred"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Compare a baseline report folder against a PR report folder (summary view):",
                "    cats compare --baseline baseline-report --target pr-report",
                "", "  Show full per-occurrence details, coverage explanations, and count changes:",
                "    cats compare --baseline baseline-report --target pr-report -v",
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

    @CommandLine.Option(names = {"--failOnNewWarnings"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "Also exit with code 1 when new warnings are introduced. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    boolean failOnNewWarnings;

    @CommandLine.Option(names = {"--failOnNewVariants"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "Also exit with code 1 on new server messages inside occurrences the baseline already had. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    boolean failOnNewVariants;

    @CommandLine.Option(names = {"--failOnNotComparable"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "Also exit with code 1 on target occurrences that could not be assessed against the baseline. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    boolean failOnNotComparable;

    @CommandLine.Option(names = {"-v", "--verbose"},
            description = "Show full per-occurrence details, coverage explanations, and unchanged count changes.")
    boolean verbose;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output the comparison result as JSON.")
    boolean json;

    @CommandLine.Option(names = {"--markdown"},
            description = "Output the comparison result as GitHub-flavored Markdown (capped at 60 KB for PR comments and $GITHUB_STEP_SUMMARY).")
    boolean markdown;

    @CommandLine.Option(names = {"--markdownOut"},
            description = "Write the GitHub-flavored Markdown comparison summary to the given file (e.g. pr-comment.md).")
    File markdownOut;

    @Getter
    private int exitCode = CatsExitCode.OK;

    @Getter
    private ComparisonResult lastResult;

    @Override
    public void run() {
        exitCode = CatsExitCode.OK;
        lastResult = null;
        try {
            if (json && markdown) {
                throw new CatsUsageException("Cannot combine --json with --markdown on stdout; pass --markdownOut <file> alongside --json.");
            }
            compareReports();
            exitCode = lastResult.regression() ? CatsExitCode.FINDINGS : CatsExitCode.OK;
        } catch (FileSystemException e) {
            logger.error("Failed to read reports: {}: {}", e.getClass().getSimpleName(), e.getMessage());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        } catch (CatsUsageException | IOException | UnsupportedReportException e) {
            logger.error("Failed to compare reports: {}", e.getMessage());
            exitCode = CatsExitCode.USAGE;
        } catch (RuntimeException e) {
            logger.error("Failed to compare reports: {}", e.toString());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    private void compareReports() throws IOException {
        try (var _ = FingerprintingContext.useIfPresent(configOptions != null ? configOptions.getProjectConfig() : null)) {
            var reports = new BaselineComparisonEngine.Reports(baseline.toString(), target.toString(),
                    BaselineComparisonEngine.loadReport(baseline.toPath()), BaselineComparisonEngine.loadReport(target.toPath()));
            lastResult = BaselineComparisonEngine.compare(reports,
                    new ComparisonPolicy(failOnNewWarnings, failOnNewVariants, failOnNotComparable));
            String renderedMarkdown = (markdown || markdownOut != null)
                    ? BaselineComparisonEngine.renderToMarkdown(lastResult, reports)
                    : null;
            if (markdownOut != null) {
                writeMarkdownOut(markdownOut.toPath(), renderedMarkdown);
            }
            if (json) {
                logger.noFormat(JsonUtils.GSON.toJson(lastResult));
            } else if (markdown) {
                logger.noFormat(renderedMarkdown);
            } else {
                BaselineComparisonEngine.renderToConsole(logger, lastResult, reports, verbose);
            }
        }
    }

    private static void writeMarkdownOut(Path targetPath, String markdownContent) throws IOException {
        if (targetPath.getParent() != null) {
            Files.createDirectories(targetPath.getParent());
        }
        Files.writeString(targetPath, markdownContent, StandardCharsets.UTF_8);
    }
}
