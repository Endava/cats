package com.endava.cats.command;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.args.QualityGateArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.model.CatsRunJsonOutput;
import com.endava.cats.command.model.CommandContext;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.fuzzer.FuzzerTypes;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner.CustomRulesOptions;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner.LinterFilter;
import com.endava.cats.fuzzer.portfolio.PortfolioLintRunner.PortfolioRunRequest;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.util.VersionProvider;
import io.quarkus.arc.Unremovable;
import jakarta.inject.Inject;
import picocli.CommandLine;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * This is responsible to run all @Linters.
 */
@CommandLine.Command(
        name = "lint",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Run OpenAPI contract linters",
        abbreviateSynopsis = true,
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful execution and quality gate passed",
                "@|bold 1|@:Contract linting findings violated the quality gate",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: contract could not be parsed or an execution error occurred"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Lint an OpenAPI contract:",
                "    cats lint -c openapi.yml",
                "", "  Lint an OpenAPI contract with custom declarative YAML rules:",
                "    cats lint -c openapi.yml --rules rules.yml",
                "", "  Run cross-contract portfolio consistency linters and custom org rules:",
                "    cats lint --portfolio \"./repos/*_contract\" --rules org-rules.yml --reportFormat HTML_JS,SARIF"},
        synopsisHeading = "%nUsage: ",
        versionProvider = VersionProvider.class)
@Unremovable
public class LintCommand implements Runnable, CommandLine.IExitCodeGenerator {

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Reporting Options:|@%n", exclusive = false)
    ReportingArguments reportingArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Naming Options:|@%n", exclusive = false)
    NamingArguments namingArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Quality Gate Options:|@%n", exclusive = false)
    QualityGateArguments qualityGateArguments;

    @Inject
    PortfolioLintRunner portfolioLintRunner;

    @CommandLine.Option(names = {"-c", "--contract"},
            description = "The OpenAPI contract/spec")
    private String contract;

    @CommandLine.Option(names = {"--portfolio"}, split = ",",
            description = "One or more folders, files, or glob patterns (e.g. @|bold \"./repos/*_contract\"|@ or @|bold \"./services/**/openapi.yaml\"|@) to run cross-contract portfolio consistency linters across. Repeatable or comma-separated.")
    private List<String> portfolio;

    @CommandLine.Option(names = {"--exclude"}, split = ",",
            description = "Glob pattern(s) to exclude when discovering contracts for @|bold --portfolio|@. Repeatable or comma-separated.")
    private List<String> excludes;

    @CommandLine.Option(names = {"--rules", "--rule"}, split = ",",
            description = "Custom declarative lint rules YAML file(s) aligned with @|bold flows.yml|@ syntax (@|bold variables|@, @|bold imports|@, @|bold rules|@ with @|bold on|@/@|bold when|@/@|bold expect|@). Works with both @|bold -c|@ and @|bold --portfolio|@. Repeatable or comma-separated.")
    private List<File> rules;

    @CommandLine.Option(names = {"--rulesOnly"},
            description = "Run only custom rules supplied via @|bold --rules|@, skipping built-in linters.")
    private boolean rulesOnly;

    @CommandLine.Option(names = {"--overlay"}, split = ",",
            description = "OpenAPI Overlay 1.0/1.1 YAML/JSON file(s) applied to the contract in supplied order. Repeatable or comma-separated.")
    private List<File> overlays;

    @CommandLine.Option(names = {"--strictOverlay"},
            description = "Fail with exit code 2 if any OpenAPI Overlay action target matches zero nodes.")
    private boolean strictOverlay;

    @CommandLine.Option(names = {"--linters", "--linter"},
            description = "A comma separated list of linters to run. They can be full or partial Linter names. All available can be listed using: @|bold cats list --linters|@", split = ",")
    private List<String> linters;

    @CommandLine.Option(names = {"--skipLinters", "--skipLinter"},
            description = "A comma separated list of linters to be ignored. They can be full or partial Linter names, or path-scoped expressions like @|bold /path=Linter1;Linter2|@ or @|bold /api/me/*=PathPluralsLinter|@", split = ",")
    private List<String> skipLinters;

    @CommandLine.Option(names = {"-p", "--paths", "--path"},
            description = "A comma separated list of paths to lint. Supports wildcards (e.g. @|bold /api/*|@). All available paths can be listed using: @|bold cats list -p -c api.yml|@", split = ",")
    private List<String> paths;

    @CommandLine.Option(names = {"--skipPaths", "--skipPath"},
            description = "A comma separated list of paths to ignore. Supports wildcards. All available paths can be listed using: @|bold cats list -p -c api.yml|@", split = ",")
    private List<String> skipPaths;

    @CommandLine.Option(names = {"-t", "--tags", "--tag"},
            description = "A comma separated list of OpenAPI tags to include", split = ",")
    private List<String> tags;

    @CommandLine.Option(names = {"--skipTags", "--skipTag"},
            description = "A comma separated list of OpenAPI tags to ignore", split = ",")
    private List<String> skipTags;

    @CommandLine.Option(names = {"--operationIds", "--operationId"},
            description = "A comma separated list of operationIds to include", split = ",")
    private List<String> operationIds;

    @CommandLine.Option(names = {"--skipOperationIds", "--skipOperationId"},
            description = "A comma separated list of operationIds to ignore", split = ",")
    private List<String> skipOperationIds;

    @CommandLine.Option(names = {"-X", "--httpMethods", "--httpMethod"},
            description = "A comma separated list of HTTP methods to include", split = ",")
    private List<HttpMethod> httpMethods;

    @CommandLine.Option(names = {"--skipHttpMethods", "--skipHttpMethod"},
            description = "A comma separated list of HTTP methods to skip", split = ",")
    private List<HttpMethod> skipHttpMethods;

    @CommandLine.Option(names = {"--skipDeprecatedOperations"},
            description = "Skip linting deprecated API operations")
    private Boolean skipDeprecated;

    @CommandLine.Option(names = {"--skipLintersForExtension", "--skipLinterForExtension"},
            description = "Skip specific linters for endpoints with certain OpenAPI extension values. Format: @|bold x-extension-name=value:Linter1,Linter2|@", split = ",(?=x-)")
    private List<String> skipLintersForExtension;

    @CommandLine.ParentCommand
    private CatsCommand catsCommand;

    private final PrettyLogger logger = PrettyLoggerFactory.getConsoleLogger();
    private Integer portfolioExitCode;


    @Override
    public void run() {
        portfolioExitCode = null;
        if (rulesOnly && (rules == null || rules.isEmpty())) {
            recordUsageError("--rulesOnly requires at least one --rules file");
            return;
        }
        if (portfolio != null && !portfolio.isEmpty()) {
            runPortfolioLint();
            return;
        }
        CommandContext context = new CommandContext();
        context.setContract(contract);
        context.setOverlays(Optional.ofNullable(overlays).orElse(Collections.emptyList()));
        context.setStrictOverlay(strictOverlay);
        context.setLintRulesFiles(Optional.ofNullable(rules).orElse(Collections.emptyList()));
        context.setRulesOnly(rulesOnly);
        context.setServer("http://empty");
        context.setFuzzerType(FuzzerTypes.LINTER);
        if (linters != null && !linters.isEmpty()) {
            context.setSuppliedFuzzers(linters);
        }
        context.setSkipFuzzers(Optional.ofNullable(skipLinters).orElse(Collections.emptyList()));
        context.setPaths(paths);
        context.setSkipPaths(Optional.ofNullable(skipPaths).orElse(Collections.emptyList()));
        context.setTags(tags);
        context.setSkipTags(skipTags);
        context.setOperationIds(operationIds);
        context.setSkipOperationIds(skipOperationIds);
        context.setHttpMethods(httpMethods);
        context.setSkippedHttpMethods(skipHttpMethods);
        context.setSkipDeprecated(skipDeprecated);
        context.setSkipFuzzersForExtension(skipLintersForExtension);
        context.setIncludeContract(true);
        context.setLimitXxxOfCombinations(6);
        context.setTotalCountType(FilterArguments.TotalCountType.LINTERS);

        namingArguments.loadVerbMapFile();

        catsCommand.runWithContext(context);
    }

    private void runPortfolioLint() {
        if (contract != null && !contract.isBlank()) {
            recordUsageError("--portfolio cannot be combined with -c/--contract");
            return;
        }
        PortfolioRunRequest request = new PortfolioRunRequest(
                portfolio, Optional.ofNullable(excludes).orElse(Collections.emptyList()),
                new LinterFilter(linters, skipLinters),
                new CustomRulesOptions(Optional.ofNullable(rules).orElse(Collections.emptyList()), rulesOnly));
        portfolioExitCode = portfolioLintRunner.run(request);
    }

    private void recordUsageError(String message) {
        if (reportingArguments != null && reportingArguments.isJsonOutput()) {
            CatsRunJsonOutput jsonOutput = CatsRunJsonOutput.from(CatsExitCode.USAGE, null, null, List.of(), null);
            PrettyLoggerFactory.getConsoleLogger().noFormat(jsonOutput.toJson());
        } else {
            logger.fatal("{}", message);
        }
        portfolioExitCode = CatsExitCode.USAGE;
    }

    @Override
    public int getExitCode() {
        return portfolioExitCode != null ? portfolioExitCode : catsCommand.getExitCode();
    }
}
