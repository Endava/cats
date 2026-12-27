package com.endava.cats.report;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsReportException;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseExecutionSummary;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.model.ProcessingError;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.model.TimeExecution;
import com.endava.cats.model.TimeExecutionDetails;
import com.endava.cats.pool.VolatileFieldRegistry;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.ConsoleUtils;
import com.github.mustachejava.DefaultMustacheFactory;
import com.github.mustachejava.Mustache;
import com.github.mustachejava.MustacheFactory;
import com.google.gson.Gson;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Inject;
import lombok.Getter;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.fusesource.jansi.Ansi;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.NumberFormat;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;


/**
 * This class is responsible for writing the final report file(s).
 */

public abstract class TestCaseExporter {
    static final String REPORT_HTML = "index.html";
    static final MustacheFactory mustacheFactory = new DefaultMustacheFactory();
    static final Mustache SUMMARY_MUSTACHE = mustacheFactory.compile("summary.mustache");
    private static final String REPORT_JS = "cats-summary-report.json";
    static final String PROBLEMS_JS = "problems.js";
    private static final Gson SCRIPT_SERIALIZER = new Gson();
    private static final String EXECUTION_TIME_REPORT = "execution_times.json";
    private static final String REPLAY_ENV_EXAMPLE = "replay.env.example";
    private static final String HTML = ".html";
    private static final String JSON = ".json";
    private static final Mustache TEST_CASE_MUSTACHE = mustacheFactory.compile("test-case.mustache");
    private static final int MAX_DISTINCT_PROBLEMS_PREVIEW = 3;
    private static final int MAX_PROBLEM_TITLE_PREVIEW = 68;
    private static final int REASON_BAR_WIDTH = 14;
    private static final int RESULT_BAR_WIDTH = 48;
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(TestCaseExporter.class);

    final ReportingArguments reportingArguments;
    final CatsGlobalContext catsGlobalContext;
    final ProcessingArguments processingArguments;
    final StopArguments stopArguments;

    @Getter
    private Path reportingPath;
    @Getter
    private long t0;
    @Getter
    private final Gson maskingSerializer;
    private final TestCaseReportRenderer testCaseRenderer;
    private final HtmlPageLimit htmlPageLimit = new HtmlPageLimit();
    @Getter
    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion;

    private VolatileFieldRegistry volatileFieldRegistry;
    private FilterArguments filterArguments;
    private List<String> addedOperations = List.of();
    private ReportDirectoryCleaner directoryCleaner = new ReportDirectoryCleaner();

    @Inject
    void setVolatileFieldRegistry(VolatileFieldRegistry volatileFieldRegistry) {
        this.volatileFieldRegistry = volatileFieldRegistry;
    }

    @Inject
    void setFilterArguments(FilterArguments filterArguments) {
        this.filterArguments = filterArguments;
    }

    void setDirectoryCleaner(ReportDirectoryCleaner directoryCleaner) {
        this.directoryCleaner = Objects.requireNonNull(directoryCleaner);
    }

    public void setAddedOperations(List<String> addedOperations) {
        this.addedOperations = addedOperations == null ? List.of() : List.copyOf(addedOperations);
    }

    final String osDetails;

    /**
     * Constructs a TestCaseExporter with the specified reporting arguments and global context.
     *
     * @param reportingArguments          the reporting arguments
     * @param catsGlobalContext           the global context
     * @param processingArguments         the processing arguments
     * @param stopArguments               the execution stop arguments
     */
    @Inject
    protected TestCaseExporter(ReportingArguments reportingArguments, CatsGlobalContext catsGlobalContext,
                               ProcessingArguments processingArguments,
                               StopArguments stopArguments) {
        this.reportingArguments = reportingArguments;
        this.catsGlobalContext = catsGlobalContext;
        this.processingArguments = processingArguments;
        this.stopArguments = stopArguments;
        testCaseRenderer = new TestCaseReportRenderer(reportingArguments);
        maskingSerializer = testCaseRenderer.maskingSerializer();
        this.osDetails = System.getProperty("os.name") + "-" + System.getProperty("os.version") + "-" + System.getProperty("os.arch");
    }

    /**
     * Initializes the reporting path for the test reports.
     *
     * @param folder The custom output folder path. If not provided (or blank), the default folder from reporting arguments is used.
     * @throws IOException If an I/O error occurs during file or directory operations.
     */
    public void initPath(String folder) throws IOException {
        initPath(folder, ReportCleanupProgressObserver.NOOP);
    }

    /**
     * Initializes the reporting path for the test reports, reporting cleanup progress to the given observer.
     *
     * @param folder   The custom output folder path. If not provided (or blank), the default folder from reporting arguments is used.
     * @param observer Progress observer notified when cleanup runs in the foreground.
     * @throws IOException If an I/O error occurs during file or directory operations.
     */
    public void initPath(String folder, ReportCleanupProgressObserver observer) throws IOException {
        htmlPageLimit.reset();
        String outputFolder = reportingArguments.getOutputReportFolder();
        if (!StringUtils.isBlank(folder)) {
            outputFolder = folder;
        }
        String subFolder = reportingArguments.isTimestampReports() ? String.valueOf(System.currentTimeMillis()) : "";
        reportingPath = Paths.get(outputFolder, subFolder);

        if (!reportingArguments.isTimestampReports() && Files.exists(reportingPath)) {
            logger.debug("Start cleaning up {} folder ...", reportingPath);
            directoryCleaner.clean(reportingPath, observer);
            logger.debug("Cleanup complete!");
        }
        if (!Files.exists(reportingPath)) {
            Files.createDirectories(reportingPath);
        }

        t0 = System.currentTimeMillis();
    }

    /**
     * Waits for any asynchronous background report directory cleanup initiated by {@link #initPath} to complete.
     *
     * @param observer Progress observer notified if cleanup is still running.
     */
    public void awaitPendingCleanup(ReportCleanupProgressObserver observer) {
        directoryCleaner.awaitPendingCleanup(observer);
    }

    void shareReportingPath(Path sharedPath, long sharedT0) {
        htmlPageLimit.reset();
        this.reportingPath = sharedPath;
        this.t0 = sharedT0;
    }

    /**
     * Writes number of errors encountered by reason.
     *
     * @param testCaseSummaryDetails a list of test case summaries
     */
    public void writeErrorsByReason(List<CatsTestCaseSummary> testCaseSummaryDetails) {
        if (reportingArguments.isConsoleOutputSuppressed() || testCaseSummaryDetails == null || testCaseSummaryDetails.isEmpty()) {
            return;
        }
        List<Map.Entry<String, Long>> sortedReasons = testCaseSummaryDetails.stream()
                .filter(testCase -> StringUtils.isNotBlank(testCase.getResultReason()))
                .filter(CatsTestCaseSummary::getError)
                .collect(Collectors.groupingBy(CatsTestCaseSummary::getResultReason, Collectors.counting()))
                .entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                .toList();

        if (sortedReasons.isEmpty()) {
            return;
        }
        long maxCount = sortedReasons.getFirst().getValue();
        int countWidth = ConsoleUtils.formatNumber(maxCount).length();
        emptyConsoleLine();
        logger.noFormat(ConsoleStyleUtils.sectionTitle("Errors by reason"));
        sortedReasons.forEach(entry -> logger.noFormat("  {}  {}  {}",
                ConsoleStyleUtils.padVisibleLeft(AnsiUtils.bold(ConsoleUtils.formatNumber(entry.getValue())), countWidth),
                ConsoleStyleUtils.countBar(entry.getValue(), maxCount, REASON_BAR_WIDTH, Ansi.Color.RED),
                ConsoleStyleUtils.statusCodesIn(entry.getKey())));
    }

    /**
     * Writes performance statistics for the executed test cases, including execution time details.
     * The method checks if printing execution statistics is enabled in the reporting arguments before generating and printing the report.
     *
     * @param executionSummaries a map containing the summaries of executed test cases
     */
    public void writePerformanceReport(List<CatsTestCaseExecutionSummary> executionSummaries) {
        if (reportingArguments.isPrintExecutionStatistics()) {
            Map<String, List<CatsTestCaseExecutionSummary>> executionDetails = extractExecutionDetails(executionSummaries);

            if (!executionDetails.isEmpty() && !reportingArguments.isConsoleOutputSuppressed()) {
                emptyConsoleLine();
                logger.noFormat(ConsoleStyleUtils.sectionTitle("Execution time details"));
            }
            List<TimeExecutionDetails> allDetails = new ArrayList<>();
            executionDetails.forEach((key, value) ->
                    allDetails.add(buildAndPrintExecutionTimesForPathAndHttpMethod(key, value)));
            if (!allDetails.isEmpty()) {
                writeExecutionTimesFile(allDetails);
            }
        } else if (!reportingArguments.isConsoleOutputSuppressed()) {
            logger.debug("Skip printing time execution statistics. You can use --printExecutionStatistics to enable this feature!");
        }
    }

    private Map<String, List<CatsTestCaseExecutionSummary>> extractExecutionDetails(List<CatsTestCaseExecutionSummary> summaries) {
        return summaries
                .stream()
                .collect(Collectors.groupingBy(testCase -> testCase.httpMethod() + " " + testCase.path()))
                .entrySet()
                .stream()
                .filter(entry -> entry.getValue().size() > 1)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private TimeExecutionDetails buildAndPrintExecutionTimesForPathAndHttpMethod(String key, List<CatsTestCaseExecutionSummary> value) {
        double average = value.stream().mapToLong(CatsTestCaseExecutionSummary::responseTimeInMs).average().orElse(0);
        List<CatsTestCaseExecutionSummary> sortedRuns = value.stream()
                .sorted(Comparator.comparingLong(CatsTestCaseExecutionSummary::responseTimeInMs))
                .toList();

        CatsTestCaseExecutionSummary bestCaseTestCase = sortedRuns.getFirst();
        CatsTestCaseExecutionSummary worstCaseTestCase = sortedRuns.getLast();
        List<TimeExecution> executions = sortedRuns.stream()
                .map(tetCase -> TimeExecution.builder()
                        .testId(tetCase.testId())
                        .executionInMs(tetCase.responseTimeInMs())
                        .build())
                .toList();

        TimeExecutionDetails timeExecutionDetails = TimeExecutionDetails.builder().average(average)
                .path(key).bestCase(TimeExecution.builder()
                        .testId(bestCaseTestCase.testId())
                        .executionInMs(bestCaseTestCase.responseTimeInMs())
                        .build())
                .worstCase(TimeExecution.builder()
                        .testId(worstCaseTestCase.testId())
                        .executionInMs(worstCaseTestCase.responseTimeInMs())
                        .build())
                .executions(executions).build();


        if (!reportingArguments.isConsoleOutputSuppressed()) {
            String avg = NumberFormat.getInstance().format(timeExecutionDetails.getAverage()) + "ms";
            String sep = ConsoleUtils.dotSeparator();
            logger.noFormat("  {}  {} {}{}{} {}{}{} {}",
                    ConsoleStyleUtils.operation(timeExecutionDetails.getPath()),
                    AnsiUtils.dim("avg"), avg, sep,
                    AnsiUtils.dim("best"), AnsiUtils.green(timeExecutionDetails.getBestCase().executionTimeString()), sep,
                    AnsiUtils.dim("worst"), AnsiUtils.red(timeExecutionDetails.getWorstCase().executionTimeString()));

            if (reportingArguments.isPrintDetailedExecutionStatistics()) {
                logger.noFormat("    {}", AnsiUtils.dim(timeExecutionDetails.getExecutions().size() + " tests: " + timeExecutionDetails.getExecutions()));
            }
        }
        return timeExecutionDetails;
    }

    private void writeExecutionTimesFile(Object payload) {
        try {
            ReportFileWriter.write(reportingPath.resolve(EXECUTION_TIME_REPORT), writer -> maskingSerializer.toJson(payload, writer));
        } catch (IOException e) {
            throw reportFailure("Unable to write " + EXECUTION_TIME_REPORT, e);
        }
    }

    /**
     * Prints execution, request, and result accounting together with the final result distribution.
     * It also provides a message with a link to the generated report if available.
     */
    public void printExecutionDetails(ExecutionSummary executionSummary) {
        printExecutionDetails(executionSummary, List.of());
    }

    /**
     * Prints execution, request, distinct problem counts, and result accounting together with the report link.
     *
     * @param executionSummary immutable execution summary
     * @param problems         deduplicated problems identified in this session
     */
    public void printExecutionDetails(ExecutionSummary executionSummary, List<Problem> problems) {
        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        String duration = ConsoleUtils.formatDurationMillis(t0 > 0 ? System.currentTimeMillis() - t0 : 0L);

        emptyConsoleLine();

        String sep = ConsoleUtils.dotSeparator();
        logger.noFormat("%s%s%s reported%s%s sent".formatted(
                formatCompletionHeader(executionSummary, duration), sep,
                ConsoleUtils.pluralize(executionSummary.reportedResults(), "test"), sep,
                ConsoleUtils.pluralize(executionSummary.requestsAttempted(), "request")));
        printResultBar(executionSummary);
        logger.noFormat(formatFinalResultCounts(executionSummary));
        printDistinctProblemsSummary(problems);
        if (executionSummary.skippedFromReporting() > 0) {
            logger.noFormat(AnsiUtils.dim("Total tests executed: %s · omitted from report: %s".formatted(
                    ConsoleUtils.formatNumber(executionSummary.totalTestsExecuted()),
                    ConsoleUtils.formatNumber(executionSummary.skippedFromReporting()))));
        }
        if (StringUtils.isNotBlank(executionSummary.throttlingSummary())) {
            logger.noFormat(AnsiUtils.yellow(executionSummary.throttlingSummary() + "."));
        }
        if (StringUtils.isNotBlank(executionSummary.rateLimitedOperationsHint())) {
            logger.noFormat(AnsiUtils.yellow(executionSummary.rateLimitedOperationsHint()));
        }

        emptyConsoleLine();
        logger.noFormat(formatQualityGateStatus(executionSummary)
                + AnsiUtils.dim(" · " + executionSummary.qualityGateDescription()));
        logger.noFormat(AnsiUtils.dim("Report") + "  " + formatReportLink());
    }

    private void printResultBar(ExecutionSummary summary) {
        if (!Ansi.isEnabled() || summary.errors() + summary.warnings() + summary.success() == 0) {
            return;
        }
        int width = Math.clamp(ConsoleUtils.getTerminalWidth() - 2L, 3, RESULT_BAR_WIDTH);
        logger.noFormat(ConsoleStyleUtils.resultBar(width, summary.errors(), summary.warnings(), summary.success()));
    }

    private String formatReportLink() {
        String reportUri = reportingPath.toUri() + getSummaryReportTitle();
        return ConsoleStyleUtils.hyperlink(reportUri, AnsiUtils.cyan(reportingPath.resolve(getSummaryReportTitle()).toString()) + " " + AnsiUtils.dim("↗"));
    }

    private static String formatCompletionHeader(ExecutionSummary executionSummary, String duration) {
        RunOutcome.Status status = executionSummary.outcome() != null
                ? executionSummary.outcome().status()
                : RunOutcome.Status.COMPLETED;
        return switch (status) {
            case CANCELLED -> "Cancelled after " + duration;
            case FAILED -> "Failed after " + duration;
            case COMPLETED, LIMIT_REACHED -> "Finished in " + duration;
        };
    }

    private static String formatQualityGateStatus(ExecutionSummary executionSummary) {
        if (!executionSummary.isQualityGateEvaluated()) {
            String reason = executionSummary.outcome().status() == RunOutcome.Status.CANCELLED
                    ? "run cancelled"
                    : "run failed";
            return AnsiUtils.badge("NOT EVALUATED", Ansi.Color.YELLOW) + "  " + AnsiUtils.bold("Quality gate") + " " + AnsiUtils.yellow("(" + reason + ")");
        }
        return executionSummary.qualityGatePassed()
                ? AnsiUtils.badge("PASS", Ansi.Color.GREEN) + "  " + AnsiUtils.bold("Quality gate passed")
                : AnsiUtils.badge("FAIL", Ansi.Color.RED) + "  " + AnsiUtils.bold("Quality gate failed");
    }

    private static String formatFinalResultCounts(ExecutionSummary summary) {
        String errors = summary.errors() > 0
                ? AnsiUtils.boldRed("✖ " + ConsoleUtils.formatNumber(summary.errors()) + (summary.errors() == 1 ? " error" : " errors"))
                : AnsiUtils.dim("✖ 0 errors");
        String warnings = summary.warnings() > 0
                ? AnsiUtils.boldColor("⚠ " + ConsoleUtils.formatNumber(summary.warnings()) + (summary.warnings() == 1 ? " warning" : " warnings"), Ansi.Color.YELLOW)
                : AnsiUtils.dim("⚠ 0 warnings");
        String passed = summary.success() > 0
                ? AnsiUtils.green("✔ " + ConsoleUtils.formatNumber(summary.success()) + " passed")
                : AnsiUtils.dim("✔ 0 passed");
        String sep = AnsiUtils.dim("  ·  ");
        return errors + sep + warnings + sep + passed;
    }

    private void printDistinctProblemsSummary(List<Problem> problems) {
        if (problems == null || problems.isEmpty()) {
            return;
        }
        List<Problem> rankedProblems = problems.stream().filter(Objects::nonNull).toList();
        if (rankedProblems.isEmpty()) {
            return;
        }
        long crashes = rankedProblems.stream().filter(p -> p.kind() == ProblemKind.SERVER_ERROR).count();
        boolean hasErrors = rankedProblems.stream().anyMatch(Problem::isError);
        String problemUnit = rankedProblems.size() == 1 ? "problem" : "problems";
        String problemCount = ConsoleUtils.formatNumber(rankedProblems.size());
        String countText = hasErrors
                ? AnsiUtils.boldRed(problemCount)
                : AnsiUtils.boldColor(problemCount, Ansi.Color.YELLOW);
        String label = "Distinct " + problemUnit + ": ";
        if (crashes > 0) {
            String crashUnit = crashes == 1 ? "server crash" : "server crashes";
            logger.noFormat(label + countText + AnsiUtils.dim(" (")
                    + AnsiUtils.boldRed(ConsoleUtils.formatNumber(crashes) + " " + crashUnit) + AnsiUtils.dim(")"));
        } else {
            logger.noFormat(label + countText);
        }
        printTopProblemsPreview(rankedProblems);
    }

    private void printTopProblemsPreview(List<Problem> rankedProblems) {
        List<Problem> preview = rankedProblems.stream().limit(MAX_DISTINCT_PROBLEMS_PREVIEW).toList();
        int countWidth = preview.stream()
                .mapToInt(p -> ConsoleUtils.formatNumber(p.testCount()).length())
                .max().orElse(1);
        for (Problem problem : preview) {
            String mark = problem.isError() ? AnsiUtils.red("✖") : AnsiUtils.yellow("⚠");
            String testsCol = ConsoleStyleUtils.padVisibleLeft(AnsiUtils.bold(ConsoleUtils.formatNumber(problem.testCount())), countWidth);
            String rawTitle = Objects.toString(problem.title(), "").replaceAll("\\s+", " ").strip();
            String title = ConsoleStyleUtils.statusCodesIn(StringUtils.abbreviate(rawTitle, MAX_PROBLEM_TITLE_PREVIEW));
            String opsSuffix = formatProblemScopeSuffix(problem);
            logger.noFormat("  {}  {}  {}{}", mark, testsCol, title, opsSuffix);
        }
        int remaining = rankedProblems.size() - preview.size();
        if (remaining > 0) {
            String hint = canBeTriaged() ? "run cats triage" : "see the report";
            logger.noFormat("  {}", AnsiUtils.dim("… +%s more · %s".formatted(ConsoleUtils.formatNumber(remaining), hint)));
        }
    }

    private static String formatProblemScopeSuffix(Problem problem) {
        List<Problem.Occurrence> occurrences = problem.occurrences();
        if (occurrences == null || occurrences.isEmpty()) {
            return "";
        }
        if (occurrences.size() == 1) {
            String op = occurrences.getFirst().operation();
            return StringUtils.isBlank(op) ? "" : "  " + ConsoleStyleUtils.operation(op);
        }
        return "  " + AnsiUtils.dim("(%d ops)".formatted(occurrences.size()));
    }


    /**
     * Writes a summary report based on the provided test case map and execution statistics.
     * It creates a CatsTestReport and extracts information such as warnings, success, errors, and total tests.
     * The gathered information is exposed through a typed template context.
     *
     * @param summaries                   the pre-created summary for each test case
     * @param problems the precomputed problems shared with the baseline gate
     * @param executionSummary immutable statistics and outcome captured for this execution
     */
    public void writeSummary(List<CatsTestCaseSummary> summaries, ExecutionSummary executionSummary, List<Problem> problems) {
        Objects.requireNonNull(summaries, "summaries must not be null");
        linkToWrittenFiles(summaries);
        CatsTestReport report = this.createTestReport(summaries, executionSummary, problems);
        double averageResponseTime = summaries.stream().mapToDouble(CatsTestCaseSummary::getTimeToExecuteInMs).average().orElse(0);

        CatsConfiguration catsConfiguration = catsGlobalContext.getCatsConfiguration();
        SummaryReportContext context = SummaryReportContext.create(report, executionSummary, catsConfiguration,
                this.isJavascript(), osDetails, averageResponseTime, volatileFieldEntries());

        try {
            ReportFileWriter.write(reportingPath.resolve(this.getSummaryReportTitle()), writer -> this.getSummaryTemplate().execute(writer, context));
            ReportFileWriter.write(reportingPath.resolve(REPORT_JS), writer -> maskingSerializer.toJson(report, writer));
            writeProblemsJs(context.getProblemPage(), report);
            writeReplayEnvironmentExample(replayEnvironmentVariables());
        } catch (IOException e) {
            throw reportFailure("Unable to write the report summary", e);
        }

    }

    /**
     * Writes {@code problems.js}, which test pages load to say which problem they belong to. Script tags work from
     * {@code file://}, where fetching JSON does not.
     *
     * @param report the report with its problems
     * @throws IOException if the file cannot be written
     */
    @DryRun
    void writeProblemsJs(ProblemPage page, CatsTestReport report) throws IOException {
        if (!this.isJavascript()) {
            return;
        }
        Map<String, CatsTestCaseSummary> testsById = report.getTestCases().stream().filter(Objects::nonNull)
                .collect(Collectors.toMap(CatsTestCaseSummary::getId, Function.identity(), (left, _) -> left));
        Map<String, ProblemBannerEntry> entries = new LinkedHashMap<>();
        Map<String, ProblemIndexEntry> index = page.cards().stream().collect(Collectors.toMap(ProblemCard::id,
                card -> ProblemIndexEntry.of(card, report.getProblems().get(card.rank() - 1)), (first, _) -> first, LinkedHashMap::new));
        page.cards().forEach(card -> bannerEntries(report.getProblems().get(card.rank() - 1), testsById)
                .forEach(entry -> entries.put(entry.getKey(), entry.getValue())));
        ReportFileWriter.write(reportingPath.resolve(PROBLEMS_JS), writer -> writeProblemsScript(writer, index, entries));
    }

    private static void writeProblemsScript(Writer writer, Map<String, ProblemIndexEntry> index,
                                            Map<String, ProblemBannerEntry> entries) throws IOException {
        writer.write("window.CATS_PROBLEMS_PAGE = true;\nwindow.CATS_PROBLEMS_INDEX = ");
        SCRIPT_SERIALIZER.toJson(index, writer);
        writer.write(";\nwindow.CATS_PROBLEMS = ");
        SCRIPT_SERIALIZER.toJson(entries, writer);
        writer.write(";\n");
    }

    private static List<Map.Entry<String, ProblemBannerEntry>> bannerEntries(Problem problem, Map<String, CatsTestCaseSummary> testsById) {
        return problem.occurrences().stream().flatMap(occurrence -> occurrence.testIds().stream())
                .map(testId -> Map.entry(testId.replace(" ", ""), ProblemBannerEntry.of(problem, testsById.get(testId))))
                .toList();
    }

    /**
     * Per-test problem entry serialized into {@code problems.js}.
     *
     * @param problem    the problem id
     * @param fields     the request fields this test mutated
     */
    public record ProblemBannerEntry(String problem, List<String> fields) {
        static ProblemBannerEntry of(Problem problem, CatsTestCaseSummary test) {
            List<String> fields = Optional.ofNullable(test).map(CatsTestCaseSummary::getMutatedFields).orElse(List.of());
            return new ProblemBannerEntry(problem.id(), fields);
        }
    }

    /** Shared metadata serialized once per problem; test entries retain only their problem and fields. */
    public record ProblemIndexEntry(int count, String anchor, String title, String kind, int operations) {
        static ProblemIndexEntry of(ProblemCard card, Problem problem) {
            return new ProblemIndexEntry(problem.testCount(), card.anchor(), problem.title(), problem.kind().name(), problem.occurrences().size());
        }
    }

    private List<String> replayEnvironmentVariables() {
        return Optional.ofNullable(reportingArguments.getReplayEnvironmentVariables())
                .orElseGet(Set::of).stream().sorted().toList();
    }

    private void writeReplayEnvironmentExample(List<String> variables) throws IOException {
        if (variables.isEmpty()) {
            return;
        }
        String content = variables.stream().map(variable -> variable + "=").collect(Collectors.joining(System.lineSeparator()))
                + System.lineSeparator();
        Path destination = replayEnvironmentExamplePath();
        try {
            Files.writeString(destination, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException _) {
            logger.config("Replay environment example already exists and was not overwritten: {}", destination);
        }
    }

    Path replayEnvironmentExamplePath() {
        return Paths.get(REPLAY_ENV_EXAMPLE).toAbsolutePath().normalize();
    }

    private CatsTestReport createTestReport(List<CatsTestCaseSummary> summaries, ExecutionSummary executionSummary, List<Problem> problems) {
        List<CatsTestCaseSummary> sortedSummaries = summaries.stream().sorted().toList();
        List<ProcessingError> processingErrors = catsGlobalContext.getRecordedErrors().stream()
                .sorted(Comparator.comparing(ProcessingError::toString))
                .toList();

        List<String> persistedAddedOps = addedOperations.isEmpty() ? null : List.copyOf(addedOperations);
        addedOperations = List.of();
        List<String> persistedContractOps = contractOperations(catsGlobalContext.getOpenAPI());
        return CatsTestReport.builder().testCases(sortedSummaries).errors(executionSummary.errors())
                .success(executionSummary.success())
                .reportedResults(executionSummary.reportedResults())
                .totalTestsExecuted(executionSummary.totalTestsExecuted())
                .requestsAttempted(executionSummary.requestsAttempted())
                .skippedFromReporting(executionSummary.skippedFromReporting())
                .authErrors(executionSummary.authenticationErrors())
                .ioErrors(executionSummary.ioErrors())
                .warnings(executionSummary.warnings()).timestamp(currentIsoTimestamp())
                .executionTime(((System.currentTimeMillis() - t0) / 1000))
                .catsVersion(appVersion)
                .profile(resolveProfile())
                .runStatus(executionSummary.outcome().status().name())
                .runStatusDetails(executionSummary.outcome().details())
                .qualityGatePassed(executionSummary.qualityGatePassed())
                .qualityGateDescription(executionSummary.qualityGateDescription())
                .randomSeed(CatsRandom.getStoredSeed())
                .successfulResourceReuseEnabled(processingArguments.isReuseSuccessfulResources())
                .stopAfterTests(stopArguments.getStopAfterMutations())
                .stopAfterErrors(stopArguments.getStopAfterErrors())
                .stopAfterTimeInSec(stopArguments.getStopAfterTimeInSec())
                .stopAfterConsecutiveUnavailable(stopArguments.getStopAfterConsecutiveUnavailable())
                .throttledRequests(executionSummary.throttledRequests())
                .throttledRequestsRetried(executionSummary.throttledRequestsRetried())
                .throttledOperations(executionSummary.throttledOperations())
                .effectiveRequestsPerMinute(executionSummary.effectiveRequestsPerMinute())
                .throttlingSummary(executionSummary.throttlingSummary())
                .rateLimitedOperations(executionSummary.rateLimitedOperations())
                .processingErrors(processingErrors)
                .problemKeyVersion(Problem.KEY_VERSION)
                .problems(problems)
                .volatileFields(volatileFieldRegistry == null ? Map.of() : volatileFieldRegistry.volatileFieldsByOperation())
                .addedOperations(persistedAddedOps)
                .contractOperations(persistedContractOps.isEmpty() ? null : persistedContractOps)
                .testFilesOmitted(!canBeTriaged())
                .build();
    }

    private String resolveProfile() {
        CatsConfiguration config = catsGlobalContext.getCatsConfiguration();
        if (config == null || config.profile() == null || config.profile().isBlank()) {
            return null;
        }
        return config.profile();
    }

    static List<String> contractOperations(OpenAPI openAPI) {
        if (openAPI == null || openAPI.getPaths() == null) {
            return List.of();
        }
        return openAPI.getPaths().entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .flatMap(entry -> entry.getValue().readOperationsMap().keySet().stream()
                        .map(method -> method.name().toUpperCase(Locale.ROOT) + " " + entry.getKey()))
                .sorted()
                .toList();
    }

    private List<SummaryReportContext.VolatileFieldEntry> volatileFieldEntries() {
        if (volatileFieldRegistry == null) {
            return List.of();
        }
        return volatileFieldRegistry.allVolatileFieldRecords().stream()
                .map(field -> new SummaryReportContext.VolatileFieldEntry(
                        field.operationPath(), field.jsonPath(), field.source().label()))
                .toList();
    }

    /**
     * Writes helper files, such as assets and specific files, to the reporting path.
     * It includes assets and copies specific helper files from the classpath to the reporting path.
     * The specific helper files are determined by the implementation of getSpecificHelperFiles method.
     */
    public void writeHelperFiles() {
        String[] specificFiles = this.getSpecificHelperFiles();
        if (specificFiles == null || specificFiles.length == 0) {
            return;
        }
        try {
            writeAssets();
            for (String file : specificFiles) {
                try (InputStream stream = this.getClass().getClassLoader().getResourceAsStream(file)) {
                    Files.copy(Objects.requireNonNull(stream),
                            Paths.get(reportingPath.toFile().getAbsolutePath(), file),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            throw reportFailure("Unable to write report helper files", e);
        }
    }

    /**
     * Writes assets to the reporting path. Assets are stored in a directory named "assets"
     * within the reporting path. It creates the "assets" directory if it doesn't exist.
     *
     * @throws IOException if an I/O error occurs while creating directories
     */
    public void writeAssets() throws IOException {
        Path assetsPath = Paths.get(reportingPath.toFile().getAbsolutePath(), "assets");
        Files.createDirectories(assetsPath);

        try (ZipInputStream zis = new ZipInputStream(Objects.requireNonNull(this.getClass().getClassLoader().getResourceAsStream("assets.zip")))) {
            ZipEntry zipEntry = zis.getNextEntry();

            while (zipEntry != null) {
                Files.copy(zis, Paths.get(assetsPath.toFile().getAbsolutePath(), zipEntry.getName()), StandardCopyOption.REPLACE_EXISTING);
                zipEntry = zis.getNextEntry();
            }
            zis.closeEntry();
        }
    }

    /**
     * We mark it as DryRun in order to avoid writing test cases when in dryRun mode.
     *
     * @param testCase the current test case
     */
    @DryRun
    public void writeTestCase(CatsTestCase testCase) {
        if (reportingArguments.isSummaryOnly()) {
            return;
        }
        if (htmlPageLimit.allows(testCase, reportingArguments.getMaxHtmlPerProblem()) || testCase.isBaselineFailure()) {
            writeHtmlTestCase(testCase);
        }
        if (shouldWriteJsonTestCase()) {
            writeJsonTestCase(testCase);
        }
    }

    protected boolean shouldWriteJsonTestCase() {
        return !isLinting() || hasFormatReadingTestFiles();
    }

    private boolean canBeTriaged() {
        return hasFormatReadingTestFiles() || (!reportingArguments.isSummaryOnly() && !isLinting());
    }

    private boolean isLinting() {
        return filterArguments != null && filterArguments.isLinting();
    }

    private boolean hasFormatReadingTestFiles() {
        return Optional.ofNullable(reportingArguments.getReportFormat()).orElse(List.of()).stream()
                .anyMatch(TestReportsGenerator.FORMATS_READING_TEST_FILES::contains);
    }

    public void writeTopFuzzers(List<CatsTestCaseSummary> summaries) {
        if (reportingArguments.isConsoleOutputSuppressed() || !reportingArguments.isShowFullConfig()) {
            return;
        }
        List<Map.Entry<String, Long>> topFuzzers = summaries.stream()
                .filter(CatsTestCaseSummary::getError)          // only issues
                .collect(Collectors.groupingBy(
                        CatsTestCaseSummary::getFuzzer,
                        Collectors.counting()
                ))
                .entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5)
                .toList();
        if (topFuzzers.isEmpty()) {
            return;
        }
        int countWidth = ConsoleUtils.formatNumber(topFuzzers.getFirst().getValue()).length();
        emptyConsoleLine();
        long maxCount = topFuzzers.getFirst().getValue();
        logger.noFormat(ConsoleStyleUtils.sectionTitle("Top 5 fuzzers with most errors"));
        for (Map.Entry<String, Long> fuzzer : topFuzzers) {
            logger.noFormat("  {}  {}  {}",
                    ConsoleStyleUtils.padVisibleLeft(AnsiUtils.bold(ConsoleUtils.formatNumber(fuzzer.getValue())), countWidth),
                    ConsoleStyleUtils.countBar(fuzzer.getValue(), maxCount, REASON_BAR_WIDTH, Ansi.Color.RED),
                    fuzzer.getKey());
        }
    }

    protected void writeJsonTestCase(CatsTestCase testCase) {
        String testFileName = testCase.getTestId().replace(" ", "").concat(JSON);
        try {
            // Write raw bytes to preserve exact payload for replay - don't sanitize
            String json = testCaseRenderer.json(testCase);
            Files.write(Paths.get(reportingPath.toFile().getAbsolutePath(), testFileName), json.getBytes(StandardCharsets.UTF_8));
            testCase.setSavedLines(StringUtils.countMatches(json, '\n') + 1);
        } catch (IOException e) {
            throw reportFailure("Unable to write JSON for test case " + testCase.getTestId(), e);
        }
    }

    private void linkToWrittenFiles(List<CatsTestCaseSummary> summaries) {
        if (!reportingArguments.isSummaryOnly() && reportingArguments.getMaxHtmlPerProblem() <= 0) {
            return;
        }
        summaries.stream().filter(Objects::nonNull)
                .filter(summary -> Files.notExists(reportingPath.resolve(summary.getKey() + HTML)))
                .forEach(this::linkToJson);
    }

    private void linkToJson(CatsTestCaseSummary summary) {
        if (Files.exists(reportingPath.resolve(summary.getKey() + JSON))) {
            summary.omitHtml();
        } else {
            summary.omitFiles();
        }
    }

    private void writeHtmlTestCase(CatsTestCase testCase) {
        StringWriter stringWriter = new StringWriter();
        Map<String, Object> context = new HashMap<>();
        testCase.setJs(this.isJavascript());
        testCase.setMaskingSerializer(maskingSerializer);
        context.put("TEST_CASE", testCase);
        context.put("REQUEST_HEADERS", testCaseRenderer.headersJson(testCase));
        testCaseRenderer.omittedBodySize(testCase).ifPresentOrElse(
                size -> context.put("OMITTED_BODY_SIZE", size),
                () -> context.put("REQUEST_CURL", testCaseRenderer.curl(testCase)));
        context.put("TIMESTAMP", currentIsoTimestamp());
        context.put("VERSION", appVersion);
        context.put("JS", this.isJavascript());
        Writer writer = TEST_CASE_MUSTACHE.execute(stringWriter, context);
        String testFileName = testCase.getTestId().replace(" ", "").concat(HTML);
        try {
            Files.write(Paths.get(reportingPath.toFile().getAbsolutePath(), testFileName), writer.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw reportFailure("Unable to write HTML for test case " + testCase.getTestId(), e);
        } catch (NegativeArraySizeException e) {
            throw reportFailure("Unable to render HTML for test case " + testCase.getTestId(), e);
        }
    }

    protected CatsReportException reportFailure(String operation, Exception cause) {
        return new CatsReportException("%s in %s: %s".formatted(
                operation, reportingPath.toAbsolutePath(), cause.getMessage()), cause);
    }

    private static String currentIsoTimestamp() {
        return OffsetDateTime.now(ZoneId.systemDefault())
                .truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }


    /**
     * Indicates whether the report format involves JavaScript functionality.
     *
     * @return {@code true} if the report format requires JavaScript, {@code false} otherwise.
     */
    protected boolean isJavascript() {
        return false;
    }

    private void emptyConsoleLine() {
        if (!reportingArguments.isConsoleOutputSuppressed()) {
            ConsoleUtils.emptyLine();
        }
    }

    /**
     * Retrieves an array of specific helper files required for the reporting format.
     *
     * @return An array of file names representing the specific helper files.
     */
    public abstract String[] getSpecificHelperFiles();

    /**
     * Retrieves the report format associated with the exporter.
     *
     * @return The report format of the exporter.
     */
    public abstract ReportingArguments.ReportFormat reportFormat();

    /**
     * Retrieves the Mustache template used for generating the summary section of the report.
     *
     * @return The Mustache template for the summary section.
     */
    public abstract Mustache getSummaryTemplate();

    /**
     * Retrieves the title for the summary report.
     *
     * @return The title for the summary report.
     */
    public abstract String getSummaryReportTitle();

}
