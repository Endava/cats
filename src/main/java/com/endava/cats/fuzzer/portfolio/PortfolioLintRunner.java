package com.endava.cats.fuzzer.portfolio;

import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.QualityGateArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.model.CatsRunJsonOutput;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.api.PortfolioLinter;
import com.endava.cats.fuzzer.rules.LintRuleDocument;
import com.endava.cats.fuzzer.rules.LintRuleEngine;
import com.endava.cats.fuzzer.rules.LintRuleParser;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.openapi.portfolio.PortfolioContractDiscovery;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.OpenApiParseResult;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

@Singleton
public class PortfolioLintRunner {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(PortfolioLintRunner.class);
    private final Instance<PortfolioLinter> portfolioLinters;
    private final TestCaseListener testCaseListener;
    private final ExecutionStatisticsListener executionStatisticsListener;
    private final ReportingArguments reportingArguments;
    private final QualityGateArguments qualityGateArguments;
    private final CatsGlobalContext globalContext;

    @Inject
    LintRuleEngine lintRuleEngine;

    @Inject
    FilterArguments filterArguments;

    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion = "1.0.0";

    @Inject
    public PortfolioLintRunner(Instance<PortfolioLinter> portfolioLinters,
                               TestCaseListener testCaseListener,
                               ExecutionStatisticsListener executionStatisticsListener,
                               ReportingArguments reportingArguments,
                               QualityGateArguments qualityGateArguments,
                               CatsGlobalContext globalContext) {
        this.portfolioLinters = portfolioLinters;
        this.testCaseListener = testCaseListener;
        this.executionStatisticsListener = executionStatisticsListener;
        this.reportingArguments = reportingArguments;
        this.qualityGateArguments = qualityGateArguments;
        this.globalContext = globalContext;
    }

    public int run(PortfolioRunRequest request) {
        boolean suppressed = reportingArguments.isQuiet() || reportingArguments.isJsonOutput();
        reportingArguments.processLogData();
        try {
            CustomRulesOptions customRulesOpts = request.customRules();
            if (customRulesOpts.rulesOnly() && customRulesOpts.files().isEmpty()) {
                return handleUsageError("--rulesOnly requires at least one --rules file");
            }
            LintRuleDocument customRules = parseCustomRules(customRulesOpts);
            List<Path> specPaths = PortfolioContractDiscovery.discover(request.inputs(), request.excludes());
            if (specPaths.isEmpty()) {
                return handleUsageError("No OpenAPI contracts matched --portfolio %s".formatted(request.inputs()));
            }
            List<PortfolioLinter> selected = customRulesOpts.rulesOnly()
                    ? List.of()
                    : selectLinters(request.linterFilter().includeLinters(), request.linterFilter().skipLinters());
            int customRuleCount = customRules == null ? 0 : customRules.activeRules().size();
            if (selected.isEmpty() && customRuleCount == 0) {
                return handleUsageError("No portfolio linters or custom rules selected after applying filters");
            }
            return executePortfolioSession(specPaths, selected, customRules, request.inputs());
        } catch (CatsUsageException e) {
            return handleUsageError(e.getMessage());
        } finally {
            if (suppressed) {
                reportingArguments.restoreLogDataAfterSuppression();
            }
        }
    }

    private static LintRuleDocument parseCustomRules(CustomRulesOptions options) {
        if (options == null || options.files().isEmpty()) {
            return null;
        }
        return LintRuleParser.parseFiles(options.files());
    }

    private int handleUsageError(String message) {
        if (reportingArguments.isJsonOutput()) {
            CatsRunJsonOutput jsonOutput = CatsRunJsonOutput.from(CatsExitCode.USAGE, null, null, List.of(), null);
            PrettyLoggerFactory.getConsoleLogger().noFormat(jsonOutput.toJson());
        } else {
            logger.fatal("{}", message);
        }
        return CatsExitCode.USAGE;
    }

    public List<PortfolioLinter> getAllRegisteredPortfolioLinters() {
        return portfolioLinters.stream()
                .sorted(Comparator.comparing(PortfolioLinter::name))
                .toList();
    }

    private int executePortfolioSession(List<Path> specPaths, List<PortfolioLinter> selected,
                                        LintRuleDocument customRules, List<String> inputs) {
        int exitCode = CatsExitCode.OK;
        ExecutionSummary summary = null;
        int customRuleCount = customRules == null ? 0 : customRules.activeRules().size();
        boolean wasLinting = filterArguments != null && filterArguments.isLinting();
        if (filterArguments != null) {
            filterArguments.setTotalCountType(FilterArguments.TotalCountType.LINTERS);
        }
        try {
            testCaseListener.startSession();
            PortfolioContext portfolio = loadPortfolio(specPaths);
            if (portfolio.contractCount() == 0 && !portfolio.parseFailures().isEmpty()) {
                String msg = "All %d discovered contracts failed to parse: %s".formatted(
                        portfolio.parseFailures().size(), portfolio.parseFailures());
                executionStatisticsListener.markFailed(msg);
                logger.fatal("{}", msg);
                exitCode = CatsExitCode.RUNTIME_ERROR;
                return exitCode;
            }
            printStartupBanner(portfolio, selected.size(), customRuleCount, inputs);
            testCaseListener.initReportingPath();
            initPortfolioContext(portfolio, selected.size() + customRuleCount, inputs);
            testCaseListener.setProgressLabel("Portfolio");
            testCaseListener.renderFuzzingHeader();
            for (PortfolioLinter linter : selected) {
                testCaseListener.beforeFuzz(linter.getClass(), "N/A", "N/A");
                try {
                    linter.lint(portfolio);
                } finally {
                    testCaseListener.afterFuzz("N/A");
                }
            }
            if (customRules != null && customRuleCount > 0) {
                lintRuleEngine.executeForPortfolio(portfolio, customRules);
            }
        } catch (IOException | RuntimeException e) {
            executionStatisticsListener.markFailed(e.toString());
            logger.fatal("Something went wrong while running portfolio linting: {}", e.toString());
            exitCode = CatsExitCode.RUNTIME_ERROR;
        } finally {
            try {
                summary = testCaseListener.endSession();
            } finally {
                restoreTotalCountType(wasLinting);
            }
            exitCode = computeExitCode(exitCode);
            emitJsonIfRequested(exitCode, summary);
        }
        return exitCode;
    }

    private void restoreTotalCountType(boolean wasLinting) {
        if (filterArguments != null && !wasLinting) {
            filterArguments.setTotalCountType(FilterArguments.TotalCountType.FUZZERS);
        }
    }

    private PortfolioContext loadPortfolio(List<Path> specPaths) {
        Map<String, Long> parentCounts = specPaths.stream()
                .collect(Collectors.groupingBy(PortfolioLintRunner::parentNameKey, Collectors.counting()));

        List<LoadedContract> contracts = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (Path specPath : specPaths) {
            boolean disambiguate = parentCounts.getOrDefault(parentNameKey(specPath), 0L) > 1;
            String displayName = PortfolioContractDiscovery.contractDisplayName(specPath, disambiguate);
            loadSingleContract(specPath, displayName, contracts, failures);
        }
        return new PortfolioContext(contracts, failures);
    }

    private void loadSingleContract(Path specPath, String displayName,
                                    List<LoadedContract> contracts, List<String> failures) {
        try {
            OpenApiParseResult parseResult = OpenApiUtils.readAsParseResult(specPath.toString());
            OpenAPI openAPI = parseResult.getSwaggerParseResult() != null
                    ? parseResult.getSwaggerParseResult().getOpenAPI()
                    : null;
            if (openAPI == null) {
                failures.add(displayName + ": unable to parse OpenAPI specification");
                return;
            }
            String version = StringUtils.defaultIfBlank(openAPI.getOpenapi(),
                    parseResult.getVersion() != null ? parseResult.getVersion().name() : "unknown");
            contracts.add(new LoadedContract(displayName, specPath, openAPI, version));
        } catch (IOException | RuntimeException e) {
            logger.debug("Skipping unreadable contract '{}': {}", specPath, e.getMessage());
            failures.add(displayName + ": " + e.getMessage());
        }
    }

    private void initPortfolioContext(PortfolioContext portfolio, int selectedCount, List<String> inputs) {
        CatsConfiguration config = new CatsConfiguration(
                appVersion, String.join(",", inputs), "portfolio", List.of(),
                selectedCount, getAllRegisteredPortfolioLinters().size(),
                portfolio.contractCount(), portfolio.contractCount());
        globalContext.init(new OpenAPI(), List.of("application/json"), new Properties(), config, Set.of(), Set.of());
    }

    private void printStartupBanner(PortfolioContext portfolio, int linterCount, int customRuleCount, List<String> inputs) {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        String sep = ConsoleUtils.dotSeparator();
        String version = StringUtils.isNotBlank(appVersion) ? " " + appVersion : "";
        ConsoleUtils.renderLine("%s%s%s%s".formatted(ConsoleStyleUtils.brand("CATS"), version, sep, "portfolio " + String.join(", ", inputs)));
        String customSuffix = customRuleCount > 0
                ? sep + ConsoleUtils.pluralize(customRuleCount, "custom rule")
                : "";
        ConsoleUtils.renderLine("%s%s%s%s".formatted(
                ConsoleUtils.pluralize(portfolio.contractCount(), "contract"),
                sep,
                ConsoleUtils.pluralize(linterCount, "portfolio linter"),
                customSuffix));
        if (!portfolio.parseFailures().isEmpty()) {
            logger.warning("Skipped {} unreadable contract(s): {}", portfolio.parseFailures().size(), portfolio.parseFailures());
        }
    }

    private int computeExitCode(int currentExitCode) {
        if (currentExitCode > 0) {
            return currentExitCode;
        }
        if (testCaseListener.isBaselineUsageError()) {
            return CatsExitCode.USAGE;
        }
        long errors = executionStatisticsListener.getErrors();
        long warnings = executionStatisticsListener.getWarns();
        return qualityGateArguments.shouldFailBuild(errors, warnings) ? CatsExitCode.FINDINGS : CatsExitCode.OK;
    }

    private void emitJsonIfRequested(int exitCode, ExecutionSummary summary) {
        if (!reportingArguments.isJsonOutput()) {
            return;
        }
        CatsRunJsonOutput jsonOutput = CatsRunJsonOutput.from(
                        exitCode, summary, testCaseListener.getReportingPath(), testCaseListener.getLastProblems(), null)
                .withBaselineComparison(testCaseListener.getLastBaselineComparison());
        PrettyLoggerFactory.getConsoleLogger().noFormat(jsonOutput.toJson());
    }

    List<PortfolioLinter> selectLinters(List<String> includeLinters, List<String> skipLinters) {
        List<String> includes = includeLinters == null ? List.of() : includeLinters;
        List<String> skips = skipLinters == null ? List.of() : skipLinters;
        return getAllRegisteredPortfolioLinters().stream()
                .filter(linter -> includes.isEmpty() || matchesAny(linter.name(), includes))
                .filter(linter -> !matchesAny(linter.name(), skips))
                .toList();
    }

    private static boolean matchesAny(String linterName, List<String> filters) {
        if (CatsUtil.isEmpty(filters)) {
            return false;
        }
        String lowerName = linterName.toLowerCase(Locale.ROOT);
        return filters.stream()
                .filter(StringUtils::isNotBlank)
                .map(f -> f.trim().toLowerCase(Locale.ROOT))
                .anyMatch(filter -> lowerName.contains(filter) || lowerName.replace("-", "").contains(filter.replace("-", "")));
    }

    private static String parentNameKey(Path path) {
        return path.getParent() != null && path.getParent().getFileName() != null
                ? path.getParent().getFileName().toString()
                : "";
    }

    public record LinterFilter(List<String> includeLinters, List<String> skipLinters) {
        public LinterFilter {
            includeLinters = includeLinters == null ? List.of() : List.copyOf(includeLinters);
            skipLinters = skipLinters == null ? List.of() : List.copyOf(skipLinters);
        }
    }

    public record CustomRulesOptions(List<File> files, boolean rulesOnly) {
        public static final CustomRulesOptions NONE = new CustomRulesOptions(List.of(), false);

        public CustomRulesOptions {
            files = files == null ? List.of() : List.copyOf(files);
        }
    }

    public record PortfolioRunRequest(List<String> inputs, List<String> excludes,
                                      LinterFilter linterFilter, CustomRulesOptions customRules) {
        public PortfolioRunRequest {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            excludes = excludes == null ? List.of() : List.copyOf(excludes);
            linterFilter = linterFilter == null ? new LinterFilter(List.of(), List.of()) : linterFilter;
            customRules = customRules == null ? CustomRulesOptions.NONE : customRules;
        }

        public PortfolioRunRequest(List<String> inputs, List<String> excludes,
                                   List<String> includeLinters, List<String> skipLinters) {
            this(inputs, excludes, new LinterFilter(includeLinters, skipLinters), CustomRulesOptions.NONE);
        }
    }
}
