package com.endava.cats.command;

import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.CheckArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.IgnoreArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.QualityGateArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.SecurityFuzzerArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.args.UserArguments;
import com.endava.cats.auth.session.AccessOutcomeLedger;
import com.endava.cats.auth.session.SessionHealthMonitor;
import com.endava.cats.auth.wfc.WfcAuthProvider;
import com.endava.cats.command.model.CatsRunJsonOutput;
import com.endava.cats.command.model.CommandContext;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.config.FingerprintingConfig;
import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsException;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.execution.ExecutionStopController;
import com.endava.cats.factory.FuzzingDataFactory;
import com.endava.cats.fuzzer.FuzzerTypes;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.rules.LintRuleDocument;
import com.endava.cats.fuzzer.rules.LintRuleEngine;
import com.endava.cats.fuzzer.rules.LintRuleParser;
import com.endava.cats.fuzzer.special.FunctionalFlowFuzzer;
import com.endava.cats.fuzzer.special.FunctionalFlowParser;
import com.endava.cats.fuzzer.special.ContinuousFuzzingScheduler;
import com.endava.cats.fuzzer.special.RandomFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceCaller;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.openapi.diff.SpecDiffModels.SpecDiffSummary;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.openapi.handler.index.SpecPositionIndex;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.report.UnresolvedParametersSummary;
import com.endava.cats.tui.CatsTuiLauncher;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.tui.model.RunConfigurationSnapshot;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.OpenApiRefExtractor;
import com.endava.cats.util.OpenApiUtils;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.util.VersionChecker;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import jakarta.inject.Inject;
import lombok.Getter;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import picocli.AutoComplete;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Main application command.
 */
@CommandLine.Command(
        name = "cats",
        mixinStandardHelpOptions = true,
        header = {
                "%n@|green cats - OpenAPI fuzzer and negative testing tool; version ${app.version}|@ %n",
                """
                        # # # # # # # # # # # # # # # # # # # # # # # # # #
                        #             _____   ___ _____ _____             #
                        #            /  __ \\ / _ \\_   _/  ___|            #
                        #            | /  \\// /_\\ \\| | \\ `--.             #
                        #            | |    |  _  || |  `--. \\            #
                        #            | \\__/\\| | | || | /\\__/ /            #
                        #             \\____/\\_| |_/\\_/ \\____/             #
                        #           .. ...    -.-. --- --- .-..           #
                        #                                                 #
                        # # # # # # # # # # # # # # # # # # # # # # # # # #
                        """
        },
        usageHelpAutoWidth = true,
        versionProvider = VersionProvider.class,
        commandListHeading = "%n@|bold,underline Commands:|@%n",
        resourceBundle = "version",
        abbreviateSynopsis = true,
        synopsisHeading = "@|bold,underline Usage:|@%n",
        customSynopsis = {"@|bold cats|@ @|fg(yellow) -c|@ <CONTRACT> @|fg(yellow) -s|@ <SERVER> [ADDITIONAL OPTIONS]",
                "@|bold cats (list | replay | run | template | lint | info | stats | validate | random | generate | explain | smoke | compare | init | analyze | triage)|@ [OPTIONS]", "%n"},
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful execution and quality gate passed",
                "@|bold 1|@:Fuzzing findings violated the quality gate",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: an internal, configuration, or I/O execution error occurred",
                "@|bold 130|@:Execution cancelled (Ctrl+C, SIGTERM or terminal interface)"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Run CATS in blackbox mode: 5XX errors (except 501) and CONFIRMED high-severity security findings:",
                "    cats -c openapi.yml -s http://localhost:8080 -b -k",
                "", "  Run CATS with authentication headers from an environment variable called TOKEN:",
                "    cats -c openapi.yml -s http://localhost:8080 -H API-Token=$$TOKEN"},
        subcommands = {
                AutoComplete.GenerateCompletion.class,
                CommandLine.HelpCommand.class,
                ListCommand.class,
                ReplayCommand.class,
                RunCommand.class,
                TemplateFuzzCommand.class,
                LintCommand.class,
                InfoCommand.class,
                StatsCommand.class,
                ValidateCommand.class,
                RandomCommand.class,
                GenerateCommand.class,
                ExplainCommand.class,
                SmokeCommand.class,
                CompareCommand.class,
                InitCommand.class,
                AnalyzeCommand.class,
                TriageCommand.class
        })
public class CatsCommand implements Runnable, CommandLine.IExitCodeGenerator, AutoCloseable {

    private final PrettyLogger logger;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Inject
    FuzzingDataFactory fuzzingDataFactory;

    @Inject
    FunctionalFlowFuzzer functionalFlowFuzzer;
    @Inject
    TestCaseListener testCaseListener;
    @Inject
    CatsExecutionEventPublisher executionEventPublisher;
    @Inject
    CatsTuiLauncher tuiLauncher;
    @Inject
    ServiceCaller serviceCaller;
    @Inject
    SimpleExecutor simpleExecutor;
    @Inject
    ExecutionStopController executionStopController;

    @Inject
    @CommandLine.Mixin
    ConfigOptions configOptions;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline API Options:|@%n", exclusive = false)
    ApiArguments apiArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Authentication Options:|@%n", exclusive = false)
    AuthArguments authArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Check Options:|@%n", exclusive = false)
    CheckArguments checkArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Files Options:|@%n", exclusive = false)
    FilesArguments filesArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Filter Options:|@%n", exclusive = false)
    FilterArguments filterArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Ignore Options:|@%n", exclusive = false)
    IgnoreArguments ignoreArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Processing Options:|@%n", exclusive = false)
    ProcessingArguments processingArguments;

    @Inject
    RuntimeResourcePool runtimeResourcePool;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Reporting Options:|@%n", exclusive = false)
    ReportingArguments reportingArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Dictionary Options:|@%n", exclusive = false)
    UserArguments userArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Match Options (they are only active when supplying a custom dictionary):|@%n", exclusive = false)
    MatchArguments matchArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Security Fuzzer Options:|@%n", exclusive = false)
    SecurityFuzzerArguments securityFuzzerArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Quality Gate Options:|@%n", exclusive = false)
    QualityGateArguments qualityGateArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Stop Options:|@%n", exclusive = false)
    StopArguments stopArguments;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Inject
    ExecutionStatisticsListener executionStatisticsListener;

    @Inject
    CatsGlobalContext globalContext;

    @Inject
    SchemaWalker schemaWalker;

    @Inject
    SpecPositionIndex specPositionIndex;

    @Inject
    VersionChecker versionChecker;

    @Inject
    WfcAuthProvider wfcAuthProvider;

    @Inject
    AccessOutcomeLedger accessOutcomeLedger;

    @Inject
    SessionHealthMonitor sessionHealthMonitor;

    @Inject
    RandomFuzzer randomFuzzer;

    @Inject
    ContinuousFuzzingScheduler continuousFuzzingScheduler;

    @Inject
    LintRuleEngine lintRuleEngine;

    @Getter
    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion;

    private int exitCodeDueToErrors = CatsExitCode.OK;
    private boolean suppressJsonSummary;
    @Getter
    private SpecDiffSummary lastSpecDiffSummary;
    @Getter
    private boolean skippedDueToNoSpecChanges;
    private boolean breakingChangesViolated;
    private List<File> activeLintRulesFiles = List.of();
    private boolean activeRulesOnly;
    private boolean invokedViaSubcommand;
    private final FuzzerWaveExecutor waveExecutor;

    void setSuppressJsonSummary(boolean suppressJsonSummary) {
        this.suppressJsonSummary = suppressJsonSummary;
    }

    /**
     * Creates a new instance of CatsCommand.
     */
    public CatsCommand() {
        logger = PrettyLoggerFactory.getLogger(CatsCommand.class);
        waveExecutor = new FuzzerWaveExecutor(this, logger);
    }

    /**
     * Run with explicit context (used by subcommands).
     * This is the preferred method for subcommands to use.
     * Applies context properties to arguments before running normal execution.
     *
     * @param context the command context containing configuration
     */
    public void runWithContext(CommandContext context) {
        // customFilter also changes the count type
        FilterArguments.TotalCountType previousCountType = filterArguments.isLinting()
                ? FilterArguments.TotalCountType.LINTERS : FilterArguments.TotalCountType.FUZZERS;
        // Apply context to arguments
        context.getFuzzerType().ifPresent(filterArguments::customFilter);
        context.getFunctionalFlowFile().ifPresent(filesArguments::setFunctionalFlowFile);
        context.getSecurityFuzzerFile().ifPresent(filesArguments::setSecurityFuzzerFile);
        context.getHeadersFile().ifPresent(filesArguments::setHeadersFile);
        context.getHeadersMap().ifPresent(filesArguments::setHeadersMap);
        context.getRefDataFile().ifPresent(filesArguments::setRefDataFile);
        context.getCorrelationsFile().ifPresent(filesArguments::setCorrelationsFile);
        context.getQueryFile().ifPresent(filesArguments::setQueryFile);
        context.getContentType().ifPresent(processingArguments::setContentType);
        context.getXxxOfSelections().ifPresent(processingArguments::setXxxOfSelections);
        context.getDiscriminatorCasing().ifPresent(processingArguments::setDiscriminatorCasing);
        context.getSeed().ifPresent(processingArguments::setSeed);
        context.getPaths().ifPresent(filterArguments::setPaths);
        context.getHttpMethods().ifPresent(methods -> filterArguments.setHttpMethods(methods));
        context.getSkipFuzzers().ifPresent(filterArguments::setSkipFuzzers);
        context.getSuppliedFuzzers().ifPresent(filterArguments::setSuppliedFuzzers);
        context.getSkipPaths().ifPresent(filterArguments::setSkipPaths);
        context.getTags().ifPresent(filterArguments::setTags);
        context.getSkipTags().ifPresent(filterArguments::setSkipTags);
        context.getOperationIds().ifPresent(filterArguments::setOperationIds);
        context.getSkipOperationIds().ifPresent(filterArguments::setSkipOperationIds);
        context.getSkipFuzzersForExtension().ifPresent(filterArguments::setSkipFuzzersForExtension);
        context.getSkipDeprecated().ifPresent(filterArguments::setSkipDeprecated);
        context.getContract().ifPresent(apiArguments::setContract);
        context.getServer().ifPresent(apiArguments::setServer);
        context.getOverlays().ifPresent(apiArguments::setOverlays);
        context.getStrictOverlay().ifPresent(apiArguments::setStrictOverlay);
        context.getLimitXxxOfCombinations().ifPresent(processingArguments::setLimitXxxOfCombinations);
        context.getFilesArguments().ifPresent(filesArguments::copyFrom);
        context.getSkippedHttpMethods().ifPresent(filterArguments::setSkippedHttpMethods);
        filterArguments.setTotalCountType(context.getTotalCountType().orElse(FilterArguments.TotalCountType.FUZZERS));
        this.activeLintRulesFiles = context.getLintRulesFiles().orElse(List.of());
        this.activeRulesOnly = context.getRulesOnly().orElse(false);

        // Run normal execution
        this.invokedViaSubcommand = true;
        try {
            this.run();
        } finally {
            this.invokedViaSubcommand = false;
            filterArguments.setTotalCountType(previousCountType);
        }
    }

    @Override
    public void run() {
        exitCodeDueToErrors = CatsExitCode.OK;
        if (!invokedViaSubcommand) {
            prepareRootInvocation();
        }
        if (reportingArguments.isTui()) {
            runWithTui();
        } else {
            ExecutionInterruptGuard.run(this::executeSession, reportingArguments.isConsoleOutputSuppressed());
        }
    }

    private void prepareRootInvocation() {
        if (filterArguments != null) {
            filterArguments.setTotalCountType(FilterArguments.TotalCountType.FUZZERS);
        }
        if (filesArguments != null && filesArguments.getFunctionalFlowFile() != null) {
            ConsoleUtils.renderLine("Warning: --functionalFlow is deprecated. Use 'cats run <flow.yml>' for request-only flows.");
        }
    }

    private void runWithTui() {
        String configurationError = tuiConfigurationError();
        if (configurationError != null) {
            logger.fatal(configurationError);
            exitCodeDueToErrors = CatsExitCode.USAGE;
            return;
        }
        reportingArguments.processLogData();
        RuntimeException terminalFailure = null;
        try {
            if (tuiLauncher.run(this::executeSession, reportingArguments.getTuiMaxResults())) {
                exitCodeDueToErrors = CatsExitCode.CANCELLED;
            }
        } catch (RuntimeException e) {
            terminalFailure = e;
            exitCodeDueToErrors = CatsExitCode.RUNTIME_ERROR;
        } finally {
            reportingArguments.restoreLogDataAfterTui();
        }
        if (terminalFailure != null) {
            logger.fatal("Unable to run the CATS terminal interface: {}", terminalFailure.getMessage());
        }
    }

    private String tuiConfigurationError() {
        if (filterArguments.isDryRun()) {
            return "--tui cannot be combined with --dryRun";
        }
        if (reportingArguments.isJsonOutput() || reportingArguments.isQuiet()) {
            return "--tui cannot be combined with --json or --quiet";
        }
        return reportingArguments.getTuiMaxResults() < 1 ? "--tuiMaxResults must be greater than zero" : null;
    }

    private void executeSession() {
        boolean fuzzingCompleted = false;
        boolean parameterError = false;
        Future<VersionChecker.CheckResult> newVersion = null;
        try (var _ = FingerprintingContext.useIfPresent(configOptions != null ? configOptions.getProjectConfig() : null)) {
            reportingArguments.processLogData();
            testCaseListener.startSession();
            if (continuousFuzzingScheduler != null) {
                continuousFuzzingScheduler.reset();
            }
            newVersion = this.checkForNewVersion();
            executionStopController.startSession();
            this.doLogic();
            fuzzingCompleted = true;
            this.printVersion(newVersion);
        } catch (InterruptedException | CatsExecutionCancelledException _) {
            Thread.currentThread().interrupt();
        } catch (CatsExecutionLimitReachedException e) {
            executionStatisticsListener.markLimitReached(e.getMessage());
            logger.complete(e.getMessage());
        } catch (CommandLine.ParameterException e) {
            markFailed(e.getMessage());
            parameterError = true;
            exitCodeDueToErrors = CatsExitCode.USAGE;
            throw e;
        } catch (CatsUsageException e) {
            markFailed(e.getMessage());
            logger.fatal("{}", e.getMessage());
            exitCodeDueToErrors = CatsExitCode.USAGE;
        } catch (CatsException | IOException | ExecutionException | IllegalArgumentException e) {
            if (!ExecutionCancellation.isRequested()) {
                markFailed(e.toString());
                logger.fatal("Something went wrong while running CATS: {}", e.toString());
                logger.debug("Stacktrace: {}", e);
                exitCodeDueToErrors = CatsExitCode.RUNTIME_ERROR;
            }
        } catch (RuntimeException e) {
            if (!ExecutionCancellation.isRequested()) {
                markFailed(e.toString());
                exitCodeDueToErrors = CatsExitCode.RUNTIME_ERROR;
                throw e;
            }
        } finally {
            boolean cancelled = finishExecution(newVersion);
            finishSession(fuzzingCompleted && !cancelled, parameterError);
        }
    }

    private void markFailed(String details) {
        executionStatisticsListener.markFailed(details);
        if (filterArguments != null && filterArguments.isDryRun()) {
            // a dry run turns the logs off, which would also hide the error
            reportingArguments.restoreLogDataAfterSuppression();
        }
    }

    private boolean finishExecution(Future<VersionChecker.CheckResult> newVersion) {
        boolean cancelled = ExecutionCancellation.finish();
        if (cancelled) {
            executionStatisticsListener.markCancelled("Execution cancelled by user");
            exitCodeDueToErrors = CatsExitCode.CANCELLED;
        }
        if (newVersion != null && !newVersion.isDone()) {
            newVersion.cancel(true);
        }
        return cancelled;
    }

    private void finishSession(boolean fuzzingCompleted, boolean parameterError) {
        this.activeLintRulesFiles = List.of();
        this.activeRulesOnly = false;
        executionStopController.finishSession();
        ExecutionSummary executionSummary = testCaseListener.endSession();
        if (fuzzingCompleted && !reportingArguments.isConsoleOutputSuppressed()) {
            this.printSuggestions();
            this.printUnresolvedParameters();
        }
        updateFinalExitCode(executionSummary, parameterError);
        if (!parameterError) {
            emitJsonSummaryIfRequested(executionSummary);
        }
        if (reportingArguments.isQuiet() || reportingArguments.isJsonOutput()) {
            reportingArguments.restoreLogDataAfterSuppression();
        }
        if (executionSummary != null && executionEventPublisher.hasSubscribers()) {
            executionEventPublisher.publish(new CatsExecutionEvent.SessionEnded(Instant.now(), executionSummary));
        }
    }

    private void updateFinalExitCode(ExecutionSummary executionSummary, boolean parameterError) {
        if (exitCodeDueToErrors != CatsExitCode.CANCELLED && testCaseListener.isBaselineUsageError()) {
            exitCodeDueToErrors = CatsExitCode.USAGE;
        } else if (!parameterError && exitCodeDueToErrors != CatsExitCode.USAGE
                && executionSummary != null && executionSummary.outcome().status() == RunOutcome.Status.FAILED) {
            exitCodeDueToErrors = CatsExitCode.RUNTIME_ERROR;
        }
    }

    private void emitJsonSummaryIfRequested(ExecutionSummary executionSummary) {
        if (!reportingArguments.isJsonOutput() || filterArguments.isDryRun() || suppressJsonSummary) {
            return;
        }
        CatsRunJsonOutput jsonOutput = CatsRunJsonOutput.from(
                getExitCode(), executionSummary, testCaseListener.getReportingPath(), testCaseListener.getLastProblems(), lastSpecDiffSummary)
                .withBaselineComparison(testCaseListener.getLastBaselineComparison());
        PrettyLoggerFactory.getConsoleLogger().noFormat(jsonOutput.toJson());
    }

    void printVersion(Future<VersionChecker.CheckResult> newVersion) throws ExecutionException, InterruptedException {
        VersionChecker.CheckResult checkResult = newVersion.get();
        logger.debug("Current version {}. Latest version {}", appVersion, checkResult.getVersion());
        if (checkResult.isNewVersion() && !reportingArguments.isConsoleOutputSuppressed()) {
            logger.star("{} {}  {}",
                    AnsiUtils.bold("Update available:"),
                    AnsiUtils.boldGreen(checkResult.getVersion()),
                    AnsiUtils.dim(checkResult.getDownloadUrl()));
        }
    }

    private void doLogic() throws IOException {
        this.prepareRun();
        CatsExecutionCancelledException.check();
        OpenAPI openAPI = this.createOpenAPI();
        CatsExecutionCancelledException.check();
        OpenApiUtils.requireOperationPaths(openAPI);
        LintRuleDocument customLintRules = parseActiveLintRules();
        SpecDiffScope diffScope = resolveSpecDiffScope(openAPI);
        if (diffScope != null && diffScope.isEmpty()) {
            skippedDueToNoSpecChanges = true;
            if (!reportingArguments.isConsoleOutputSuppressed()) {
                reportingArguments.enableAdditionalLoggingIfSummary();
                logger.complete("No OpenAPI operation changes detected since {}; skipping fuzzing", filterArguments.getChangedSince());
            }
            return;
        }
        apiArguments.validateValidServer(spec, openAPI);
        filterArguments.validateValidPaths(openAPI);
        if (functionalFlowFuzzer != null) {
            functionalFlowFuzzer.validateOperations(openAPI);
        }
        this.printStartupSummary(openAPI);
        //reporting path is initialized only if OpenAPI spec is successfully parsed
        testCaseListener.initReportingPath();
        reportingArguments.registerSensitiveQueryParams(SensitiveDataPolicy.openApiQueryApiKeyNames(openAPI));
        this.initGlobalData(openAPI);
        this.initSchemaWalker(openAPI);
        testCaseListener.setProgressLabel(resolveProgressLabel());
        testCaseListener.renderFuzzingHeader();
        if (!activeRulesOnly) {
            if (diffScope == null) {
                this.startFuzzing(openAPI);
            } else {
                this.startFuzzing(openAPI, diffScope);
            }
        }
        if (customLintRules != null) {
            CatsExecutionCancelledException.check();
            lintRuleEngine.executeForSingleContract(apiArguments.getContract(), openAPI, customLintRules);
        }
        CatsExecutionCancelledException.check();
        this.executeCustomFuzzer();
    }

    private LintRuleDocument parseActiveLintRules() {
        if (activeLintRulesFiles == null || activeLintRulesFiles.isEmpty()) {
            if (activeRulesOnly) {
                throw new CatsUsageException("--rulesOnly requires at least one --rules file");
            }
            return null;
        }
        LintRuleDocument doc = LintRuleParser.parseFiles(activeLintRulesFiles);
        if (activeRulesOnly && doc.activeRules().isEmpty()) {
            throw new CatsUsageException("No active custom lint rules found in --rules file(s) after tag filtering");
        }
        return doc;
    }

    private SpecDiffScope resolveSpecDiffScope(OpenAPI openAPI) {
        String changedSince = filterArguments.getChangedSince();
        if (changedSince == null || changedSince.isBlank()) {
            return null;
        }
        if (processingArguments != null && processingArguments.isInferUndocumentedPaths()) {
            throw new CatsUsageException(
                    "--changedSince cannot be combined with --inferUndocumentedPaths; undocumented-path inference operates across the full contract");
        }
        SpecDiffScope scope = SpecDiffScope.compute(changedSince, openAPI);
        this.lastSpecDiffSummary = scope.summary();
        if (testCaseListener != null) {
            testCaseListener.setAddedOperations(scope.summary().added());
        }
        if (!reportingArguments.isConsoleOutputSuppressed()) {
            scope.logSummary(logger);
        }
        if (filterArguments.isFailOnBreakingChanges() && scope.hasBreakingChanges()) {
            this.breakingChangesViolated = true;
        }
        return scope;
    }

    private void initSchemaWalker(OpenAPI openAPI) throws IOException {
        if (filterArguments.isLinting()) {
            specPositionIndex.parseSpecs(Path.of(apiArguments.getContract()));
            schemaWalker.initHandlers(openAPI);
        }
    }

    Future<VersionChecker.CheckResult> checkForNewVersion() {
        Callable<VersionChecker.CheckResult> versionCallable = () -> VersionChecker.CheckResult.builder().build();
        if (reportingArguments.isCheckUpdate()) {
            versionCallable = () -> versionChecker.checkForNewVersion(this.appVersion);
        }
        return executor.submit(versionCallable);
    }

    /**
     * Prints hints about auth and i/o errors. This runs after {@link TestCaseListener#endSession()} because
     * the {@code star} log level is only enabled at that point when running with the default summary verbosity.
     */
    void printSuggestions() {
        try {
            if (executionStatisticsListener.areManyAuthErrors()) {
                String message = AnsiUtils.boldYellow("There were {} failing with authorisation errors. Either supply authentication details or check if the supplied credentials are correct!");
                logger.star(message, ConsoleUtils.pluralize(executionStatisticsListener.getAuthErrors(), "test"));
            }
            if (executionStatisticsListener.areManyIoErrors()) {
                String message = AnsiUtils.boldYellow("There were {} failing with i/o errors. Make sure that you have access to the service or that the --server url is correct!");
                logger.star(message, ConsoleUtils.pluralize(executionStatisticsListener.getIoErrors(), "test"));
            }
            printLegacyExpressionsSuggestion();
        } catch (RuntimeException e) {
            logger.debug("Unable to print suggestions", e);
        }
    }

    private void printLegacyExpressionsSuggestion() {
        List<String> legacyExpressions = filesArguments.findLegacyTypeExpressions();
        if (legacyExpressions.isEmpty()) {
            return;
        }
        String message = AnsiUtils.boldYellow("Found {} legacy T(...) expression(s) in headers, query params, reference data, correlations or flow files. " +
                "They are no longer evaluated and were sent as literal values. Replace them with #(...) shorthand functions: {}");
        logger.star(message, legacyExpressions.size(), legacyExpressions);
    }

    void printUnresolvedParameters() {
        if (!reportingArguments.isShowFullConfig()) {
            return;
        }
        try {
            OpenAPI openAPI = globalContext.getOpenAPI();
            List<RuntimeResourcePool.UnresolvedOperation> operations = runtimeResourcePool.unresolvedOperations().stream()
                    .filter(operation -> isDocumentedOperation(openAPI, operation.outcome().path(), operation.outcome().method()))
                    .toList();
            List<String> lines = UnresolvedParametersSummary.render(operations);
            if (lines.isEmpty()) {
                return;
            }
            ConsoleUtils.emptyLine();
            lines.forEach(line -> logger.noFormat("{}", line));
        } catch (RuntimeException e) {
            logger.debug("Unable to print unresolved parameters summary", e);
        }
    }

    private static boolean isDocumentedOperation(OpenAPI openAPI, String path, HttpMethod method) {
        PathItem pathItem = Optional.ofNullable(openAPI).map(OpenAPI::getPaths).map(paths -> paths.get(path)).orElse(null);
        return pathItem != null && pathItem.readOperationsMap().keySet().stream()
                .anyMatch(documentedMethod -> documentedMethod.name().equals(method.name()));
    }

    private void printBlackboxConfiguration() {
        if (ignoreArguments != null && ignoreArguments.isBlackbox()) {
            logger.config("Blackbox: true (high-severity only)");
        }
    }

    private void initGlobalData(OpenAPI openAPI) {
        CatsConfiguration catsConfiguration = new CatsConfiguration(appVersion, apiArguments.getContract(), apiArguments.getServer(), filterArguments.getHttpMethods(),
                filterArguments.getFirstPhaseFuzzersForPath().size() + filterArguments.getSecondPhaseFuzzers().size(), filterArguments.getTotalFuzzersOrLinters(),
                filterArguments.getPathsToRun(openAPI).size(), openAPI.getPaths().size(), filterArguments.getEffectiveProfile(),
                apiArguments.getMaxRequestsPerMinute(), apiArguments.getMaxRateLimitRetries(), apiArguments.getMaxRetryAfterInSec(),
                apiArguments.getEffectiveMaxRedirects());

        Set<String> refs = Collections.emptySet();
        if (filterArguments.isLinting()) {
            refs = OpenApiRefExtractor.extractRefsFromOpenAPI(apiArguments.getContract());
        }
        globalContext.init(openAPI, processingArguments.getContentType(), filesArguments.getFuzzConfigProperties(), catsConfiguration,
                filesArguments.getErrorLeaksKeywordsList(), refs);
        if (filterArguments.isLinting()) {
            globalContext.setRawContractOverlays(apiArguments.getOverlays());
        }
        List<String> activeIdentities = wfcAuthProvider != null && wfcAuthProvider.isEnabled()
                ? wfcAuthProvider.getActiveIdentityNames() : List.of();
        executionEventPublisher.publish(new CatsExecutionEvent.ConfigurationLoaded(Instant.now(),
                RunConfigurationSnapshot.from(catsConfiguration, ignoreArguments != null && ignoreArguments.isBlackbox(), activeIdentities)));

        logger.debug("Fuzzers custom configuration: {}", globalContext.getFuzzersConfiguration());
        logger.debug("Schemas: {}", globalContext.getSchemaMap().keySet());
    }

    void startFuzzing(OpenAPI openAPI) {
        waveExecutor.startFuzzing(openAPI);
    }

    void startFuzzing(OpenAPI openAPI, SpecDiffScope diffScope) {
        waveExecutor.startFuzzing(openAPI, diffScope);
    }

    void runDeferredHappyPathDeletes() {
        waveExecutor.runDeferredHappyPathDeletes();
    }

    void runSecondPhaseFuzzers(List<FuzzingData> fuzzingData, SecondPhaseFuzzer.Trigger trigger) {
        waveExecutor.runSecondPhaseFuzzers(fuzzingData, trigger);
    }

    private void executeCustomFuzzer() throws IOException {
        CatsExecutionCancelledException.check();
        if (filterArguments.getSuppliedFuzzers().contains(FunctionalFlowFuzzer.class.getSimpleName())
                || filesArguments.getFunctionalFlowFile() != null) {
            functionalFlowFuzzer.executeFlows();
            CatsExecutionCancelledException.check();
        }
    }

    OpenAPI createOpenAPI() throws IOException {
        String finishMessage = AnsiUtils.green("Finished parsing the contract in {} ms");
        long t0 = System.currentTimeMillis();
        OpenAPI openAPI = OpenApiUtils.readOpenApi(apiArguments.getContract(), apiArguments.getOverlays(), apiArguments.isStrictOverlay());
        logger.debug(finishMessage, (System.currentTimeMillis() - t0));
        return openAPI;
    }

    void prepareRun() throws IOException {
        this.lastSpecDiffSummary = null;
        this.skippedDueToNoSpecChanges = false;
        this.breakingChangesViolated = false;
        //this is a hack to set terminal width here in order to avoid importing a full-blown library like jline
        // just for getting the terminal width
        CatsRandom.initRandom(processingArguments.getSeed());
        runtimeResourcePool.clear();
        if (accessOutcomeLedger != null) {
            accessOutcomeLedger.clear();
        }
        if (sessionHealthMonitor != null) {
            sessionHealthMonitor.reset();
        }
        filterArguments.clearCaches();
        ConsoleUtils.initTerminalWidth(spec);
        authArguments.getEnvironmentVariables();
        authArguments.validateWfcAuth(spec);
        validateWfcAuthUsersEntries();
        apiArguments.validateRequired(spec);
        processingArguments.validatePreseedCollectionGets(spec);
        processingArguments.validateMaxInferredPaths(spec);
        processingArguments.validateInteractionStrength(spec);
        processingArguments.validatePayloadSizes(spec);
        if (filesArguments.getFunctionalFlowFile() != null) {
            if (!FunctionalFlowParser.isFunctionalFlowFile(filesArguments.getFunctionalFlowFile())) {
                throw new CatsException("Invalid FunctionalFlow file format. Make sure you supply a valid 'steps:' flow YAML file!");
            }
            if (filterArguments.getSuppliedFuzzers().isEmpty()) {
                filterArguments.customFilter(FunctionalFlowFuzzer.class.getSimpleName());
            }
            logger.config("FunctionalFlow file: {}",
                    AnsiUtils.boldYellow(filesArguments.getFunctionalFlowFile().getCanonicalPath()));
            if (!filesArguments.getStepTags().isEmpty()) {
                logger.config("Flow step tags: {}", AnsiUtils.boldYellow(filesArguments.getStepTags()));
            }
            if (!filesArguments.getSkipStepTags().isEmpty()) {
                logger.config("Skipped flow step tags: {}", AnsiUtils.boldYellow(filesArguments.getSkipStepTags()));
            }
            if (functionalFlowFuzzer != null) {
                functionalFlowFuzzer.validateFlowFile(filesArguments.getFunctionalFlowFile());
            }
        }
        if (filesArguments.getCorrelationsFile() != null) {
            logger.config("Correlations file: {}",
                    AnsiUtils.boldYellow(filesArguments.getCorrelationsFile().getCanonicalPath()));
        } else if (!filesArguments.getConfiguredCorrelations().isEmpty()) {
            logger.config("Correlations from config: {} rule(s)",
                    AnsiUtils.boldYellow(filesArguments.getConfiguredCorrelations().size()));
        }
        filesArguments.loadConfig();
        filterArguments.applyProfile(spec);
    }

    private void validateWfcAuthUsersEntries() {
        if (wfcAuthProvider == null || !wfcAuthProvider.isMultiIdentityEnabled()) {
            return;
        }
        try {
            wfcAuthProvider.getActiveIdentityNames();
        } catch (CatsException e) {
            CommandLine commandLine = spec != null ? spec.commandLine() : new CommandLine(this);
            throw new CommandLine.ParameterException(commandLine, e.getMessage(), e);
        }
    }

    void printStartupSummary(OpenAPI openAPI) {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        if (reportingArguments.isShowFullConfig()) {
            printConfiguration(openAPI);
            return;
        }
        printCompactBanner(openAPI);
    }

    private void printCompactBanner(OpenAPI openAPI) {
        String server = apiArguments.getServer();
        String contract = apiArguments.getContract();
        String target = filterArguments.isLinting() || server == null || server.isBlank() || "empty".equalsIgnoreCase(server)
                ? contract
                : "%s %s".formatted(server, AnsiUtils.dim("(" + contract + ")"));
        String version = Optional.ofNullable(appVersion).filter(v -> !v.isBlank()).map(v -> " " + AnsiUtils.dim(v)).orElse("");
        int configuredPaths = filterArguments.getPathsToRun(openAPI).size();
        int totalOperations = OpenApiUtils.getNumberOfOperations(openAPI);
        int configuredFuzzers = filterArguments.getFirstPhaseFuzzersForPath().size()
                + filterArguments.getSecondPhaseFuzzers().size();

        String sep = ConsoleUtils.dotSeparator();
        ConsoleUtils.renderLine("%s%s%s%s".formatted(ConsoleStyleUtils.brand("CATS"), version, sep, target));
        ConsoleUtils.renderLine(formatBannerScope(configuredPaths, totalOperations, configuredFuzzers, sep));

        List<String> modifiers = collectActiveBannerModifiers();
        if (!modifiers.isEmpty()) {
            ConsoleUtils.renderLine(AnsiUtils.dim(String.join(" · ", modifiers)));
        }
    }

    private String formatBannerScope(int configuredPaths, int totalOperations, int configuredFuzzers, String sep) {
        String scope = ConsoleStyleUtils.count(configuredPaths, "path") + sep + ConsoleStyleUtils.count(totalOperations, "operation");
        String seed = AnsiUtils.dim("seed " + CatsRandom.getStoredSeed());
        if (filterArguments.isLinting()) {
            return scope + sep + ConsoleStyleUtils.count(configuredFuzzers, "linter");
        }
        if (isOnlySpecialFuzzer(FuzzerTypes.FUNCTIONAL_FLOW)) {
            String flowName = filesArguments != null && filesArguments.getFunctionalFlowFile() != null
                    ? filesArguments.getFunctionalFlowFile().getName() : "functional flow";
            return "flow" + sep + AnsiUtils.cyan(flowName) + sep + seed;
        }
        if (isOnlySpecialFuzzer(FuzzerTypes.SECURITY)) {
            return scope + sep + AnsiUtils.cyan("security flow") + sep + seed;
        }
        if (isOnlySpecialFuzzer(FuzzerTypes.RANDOM)) {
            return scope + sep + AnsiUtils.cyan("random") + sep + seed;
        }
        String fuzzers = ConsoleStyleUtils.count(configuredFuzzers, "fuzzer");
        if (filterArguments.isProfileIgnored()) {
            return scope + sep + fuzzers + sep + seed;
        }
        String profile = Optional.ofNullable(filterArguments.getProfile()).orElse("full");
        return scope + sep + fuzzers + sep + "profile " + AnsiUtils.cyan(profile) + sep + seed;
    }

    private String resolveProgressLabel() {
        if (filterArguments.isLinting()) {
            return "Linting";
        }
        if (isOnlySpecialFuzzer(FuzzerTypes.FUNCTIONAL_FLOW)) {
            return "Flow";
        }
        if (isOnlySpecialFuzzer(FuzzerTypes.SECURITY)) {
            return "Security";
        }
        if (isOnlySpecialFuzzer(FuzzerTypes.RANDOM)) {
            return "Random";
        }
        return "Fuzzing";
    }

    private boolean isOnlySpecialFuzzer(String fuzzerType) {
        List<String> supplied = filterArguments.getSuppliedFuzzers();
        return supplied.size() == 1 && fuzzerType.equalsIgnoreCase(supplied.getFirst());
    }

    private List<String> collectActiveBannerModifiers() {
        return Stream.of(
                        configOptions != null && configOptions.getResolvedConfigFile() != null
                                ? "config=" + configOptions.getResolvedConfigFile() : null,
                        wfcAuthProvider != null && wfcAuthProvider.isEnabled()
                                ? "auth=" + authArguments.getWfcAuthFile() : null,
                        lastSpecDiffSummary != null
                                ? "changedSince=" + lastSpecDiffSummary.base() : null,
                        stopArguments != null && (stopArguments.isAnyStopConditionProvided()
                                || stopArguments.isStopAfterConsecutiveUnavailableCustomized())
                                ? formatStopModifier() : null,
                        ignoreArguments != null && ignoreArguments.isBlackbox()
                                ? "blackbox" : null,
                        filterArguments.isDryRun()
                                ? "dryRun" : null)
                .filter(Objects::nonNull)
                .toList();
    }

    private String formatStopModifier() {
        String unavailableModifier = null;
        if (stopArguments.isStopAfterConsecutiveUnavailableCustomized()) {
            unavailableModifier = stopArguments.getStopAfterConsecutiveUnavailable() <= 0
                    ? "unavailable=off"
                    : stopArguments.getStopAfterConsecutiveUnavailable() + " unavailable";
        }
        List<String> limits = Stream.of(
                        stopArguments.getStopAfterTimeInSec() > 0 ? stopArguments.getStopAfterTimeInSec() + "s" : null,
                        stopArguments.getStopAfterErrors() > 0 ? stopArguments.getStopAfterErrors() + " errors" : null,
                        stopArguments.getStopAfterMutations() > 0 ? stopArguments.getStopAfterMutations() + " tests" : null,
                        unavailableModifier)
                .filter(Objects::nonNull)
                .toList();
        return "stop=" + String.join(", ", limits);
    }

    private void printConfiguration(OpenAPI openAPI) {
        ConfigValueStyler values = configValueStyler();
        printConnectionConfiguration();
        printReportConfiguration();
        printWfcAuthConfiguration();
        printFuzzingScope(openAPI);
        printStopConfiguration();
        printReportingFilters();
        printPayloadConfiguration();
        logger.config("Seed value: {}", values.isCustomized("--seed")
                ? values.option(CatsRandom.getStoredSeed(), "--seed") : ConfigValueStyler.fact(CatsRandom.getStoredSeed()));
        logger.config("Quality gate: {}",
                values.option(qualityGateArguments.getQualityGateDescription(), "--qualityGate"));
        logger.config("Reuse successful runtime resources: {}",
                values.option(processingArguments.isReuseSuccessfulResources(), "--reuseSuccessfulResources"));

        int nofOfOperations = OpenApiUtils.getNumberOfOperations(openAPI);
        logger.config("Total number of OpenAPI operations: {}", ConfigValueStyler.fact(nofOfOperations));
    }

    private void printConnectionConfiguration() {
        ConfigValueStyler values = configValueStyler();
        logger.config("OpenAPI specs: {}", ConfigValueStyler.fact(apiArguments.getContract()));
        logger.config("API base url: {}", ConfigValueStyler.fact(apiArguments.getServer()));
        logger.config("Call timeout: {} seconds", values.option(apiArguments.getCallTimeout(), "--callTimeout"));
        logger.config("Max requests per minute: {}, max rate-limit retries: {}, max Retry-After: {} seconds",
                values.option(apiArguments.getMaxRequestsPerMinute(), "--maxRequestsPerMinute"),
                values.option(apiArguments.getMaxRateLimitRetries(), "--maxRateLimitRetries"),
                values.option(apiArguments.getMaxRetryAfterInSec(), "--maxRetryAfterInSec"));
        logger.config("Maximum captured response body: {} bytes", values.option(apiArguments.getMaxResponseBytes(), "--maxResponseBytes"));
        logger.config("Follow redirects: {}", redirectsValue(values));
    }

    private void printReportConfiguration() {
        ConfigValueStyler values = configValueStyler();
        logger.config("Reporting path: {}", values.option(reportingArguments.getOutputReportFolder(), "--output"));
        logger.config("Maximum HTML pages per problem: {}", values.option(reportingArguments.getMaxHtmlPerProblem(), "--maxHtmlPerProblem"));
        logger.config("Summary-only report: {}", values.option(reportingArguments.isSummaryOnly(), "--summaryOnly"));
        logger.config("--insecure: {}", values.option(authArguments.isInsecure(), "--insecure"));
        logger.config("--showSecrets: {}", values.option(reportingArguments.isShowSecrets(), "--showSecrets"));
        logger.config("Environment file: {}", values.option(authArguments.getEnvironmentFileStatus(), "--envFile"));
        if (configOptions != null && configOptions.getResolvedConfigFile() != null) {
            logger.config("Config file: {}", ConfigValueStyler.fact(configOptions.getResolvedConfigFile()));
        }
        FingerprintingConfig fingerprinting = FingerprintingContext.current();
        if (!fingerprinting.isEmpty()) {
            logger.config("Fingerprinting rules: {}", ConfigValueStyler.fact(fingerprinting));
        }
    }

    private void printWfcAuthConfiguration() {
        if (!wfcAuthProvider.isEnabled()) {
            return;
        }
        logger.config("WFC Auth file: {}", ConfigValueStyler.fact(authArguments.getWfcAuthFile()));
        if (wfcAuthProvider.isMultiIdentityEnabled()) {
            logger.config("WFC Auth identities: {} (primary: {})",
                    ConfigValueStyler.fact(wfcAuthProvider.getActiveIdentityNames()),
                    ConfigValueStyler.fact(wfcAuthProvider.getPrimaryIdentityName()));
        } else if (wfcAuthProvider.hasMultipleActiveIdentities()) {
            logger.config("WFC Auth entries: {} (fallback rotation; multi-identity oracles active)",
                    ConfigValueStyler.fact(wfcAuthProvider.getActiveIdentityNames()));
        } else {
            logger.config("WFC Auth entry: {}", ConfigValueStyler.fact(wfcAuthProvider.getSelectedAuthenticationName()));
        }
    }

    private void printFuzzingScope(OpenAPI openAPI) {
        ConfigValueStyler values = configValueStyler();
        logger.config("{} configured fuzzers out of {} total fuzzers (profile: {})",
                ConfigValueStyler.fact(filterArguments.getFirstPhaseFuzzersForPath().size() + filterArguments.getSecondPhaseFuzzers().size()),
                ConfigValueStyler.fact(filterArguments.getTotalFuzzersOrLinters()),
                values.option(filterArguments.getEffectiveProfile(), "--profile"));
        logger.config("{} configured paths out of {} total OpenAPI paths",
                ConfigValueStyler.fact(filterArguments.getPathsToRun(openAPI).size()),
                ConfigValueStyler.fact(openAPI.getPaths().size()));
        logger.config("HTTP methods in scope: {}", values.option(filterArguments.getHttpMethods(), "--httpMethods"));
    }

    private void printStopConfiguration() {
        ConfigValueStyler values = configValueStyler();
        if (stopArguments != null && stopArguments.isAnyStopConditionProvided()) {
            logger.config("Stop conditions: time={}s (fillTimeBudget={}), maxErrors={}, maxTests={}",
                    values.option(stopArguments.getStopAfterTimeInSec(), "--stopAfterTimeInSec"),
                    values.option(stopArguments.isFillTimeBudget(), "--fillTimeBudget"),
                    values.option(stopArguments.getStopAfterErrors(), "--stopAfterErrors"),
                    values.option(stopArguments.getStopAfterMutations(), "--stopAfterTests"));
        }
        if (stopArguments != null && stopArguments.isStopAfterConsecutiveUnavailableCustomized()) {
            logger.config("Target-unavailable circuit breaker: maxConsecutiveUnavailable={}",
                    values.option(stopArguments.getStopAfterConsecutiveUnavailable(), "--stopAfterConsecutiveUnavailable"));
        }
    }

    private void printReportingFilters() {
        ConfigValueStyler values = configValueStyler();
        printBlackboxConfiguration();
        if (ignoreArguments != null && (!ignoreArguments.getIgnoreResponseCodes().isEmpty() ||
                ignoreArguments.isSkipReportingForIgnoredCodes() ||
                ignoreArguments.isSkipReportingForSuccess() ||
                ignoreArguments.isSkipReportingForWarnings())) {
            logger.config("Ignored response codes: {}, skipReportingForIgnored: {}, skipReportingForSuccess: {}, skipReportingForWarnings: {}",
                    values.option(ignoreArguments.getIgnoreResponseCodes(), "--ignoreResponseCodes"),
                    values.option(ignoreArguments.isSkipReportingForIgnoredCodes(), "--skipReportingForIgnored"),
                    values.option(ignoreArguments.isSkipReportingForSuccess(), "--skipReportingForSuccess"),
                    values.option(ignoreArguments.isSkipReportingForWarnings(), "--skipReportingForWarning"));
        }
    }

    private void printPayloadConfiguration() {
        ConfigValueStyler values = configValueStyler();
        logger.config("Example flags: useRequestBodyExamples {}, useSchemaExamples {}, usePropertyExamples {}, useResponseBodyExamples {}, useDefaults {}",
                values.option(processingArguments.isUseRequestBodyExamples(), "--useRequestBodyExamples"),
                values.option(processingArguments.isUseSchemaExamples(), "--useSchemaExamples"),
                values.option(processingArguments.isUsePropertyExamples(), "--usePropertyExamples"),
                values.option(processingArguments.isUseResponseBodyExamples(), "--useResponseBodyExamples"),
                values.option(processingArguments.isUseDefaults(), "--useDefaults"));
        logger.config("selfReferenceDepth {}, largeStringsSize {}, randomHeadersNumber {}, extremePayloads {}, limitFuzzedFields {}, limitXxxOfCombinations {}",
                values.option(processingArguments.getSelfReferenceDepth(), "--selfReferenceDepth"),
                values.option(processingArguments.getLargeStringsSize(), "--largeStringsSize"),
                values.option(processingArguments.getRandomHeadersNumber(), "--randomHeadersNumber"),
                values.option(processingArguments.isExtremePayloads(), "--extremePayloads"),
                values.option(processingArguments.getLimitNumberOfFields(), "--limitFuzzedFields"),
                values.option(processingArguments.getLimitXxxOfCombinations(), "--limitXxxOfCombinations"));
        logger.config("How the service handles whitespaces and random unicodes: edgeSpacesStrategy {}, sanitizationStrategy {}",
                values.option(processingArguments.getEdgeSpacesStrategy(), "--edgeSpacesStrategy"),
                values.option(processingArguments.getSanitizationStrategy(), "--sanitizationStrategy"));
    }

    private ConfigValueStyler configValueStyler() {
        return new ConfigValueStyler(spec);
    }

    private String redirectsValue(ConfigValueStyler values) {
        String redirects = apiArguments.isFollowRedirectsEnabled()
                ? "same-origin (max %d hops)".formatted(apiArguments.getEffectiveMaxRedirects()) : "disabled";
        boolean customized = values.isCustomized("--followRedirects") || values.isCustomized("--maxRedirects");
        return customized ? AnsiUtils.boldYellow(redirects) : AnsiUtils.dim(redirects);
    }

    void runFirstPhaseFuzzers(List<FuzzingData> fuzzingData, List<Fuzzer> configuredFuzzers) {
        waveExecutor.runFirstPhaseFuzzers(fuzzingData, configuredFuzzers);
    }

    @Override
    public int getExitCode() {
        if (exitCodeDueToErrors > 0) {
            return exitCodeDueToErrors;
        }
        if (breakingChangesViolated) {
            logger.debug("Build failed due to --failOnBreakingChanges");
            return CatsExitCode.FINDINGS;
        }

        long errors = executionStatisticsListener.getErrors();
        long warnings = executionStatisticsListener.getWarns();

        if (qualityGateArguments.shouldFailBuild(errors, warnings)) {
            logger.debug("Build failed due to quality gate: {}", qualityGateArguments.getQualityGateDescription());
            return CatsExitCode.FINDINGS;
        }

        return CatsExitCode.OK;
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException _) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
