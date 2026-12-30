package com.endava.cats.report;

import com.endava.cats.annotations.DryRun;
import com.endava.cats.command.model.ComparisonResult;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.IgnoreArguments;
import com.endava.cats.args.NamingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.execution.ExecutionStopController;
import com.endava.cats.execution.ExecutionSummaryProvider;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyDynamic;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.CatsTestCase;
import com.endava.cats.model.CatsTestCaseExecutionSummary;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.ExpectedResponse;
import com.endava.cats.model.FindingConfidence;
import com.endava.cats.model.FindingEvidence;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.Problem;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.RedirectStopReason;
import com.endava.cats.report.problem.ProblemCatalog;
import com.endava.cats.report.problem.ResponseSchemaNames;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.model.SecurityFinding;
import com.endava.cats.report.error.contract.ErrorResponseContract;
import com.endava.cats.report.error.contract.ErrorResponseContracts;
import com.endava.cats.report.error.mask.ErrorSignatureMasker;
import com.endava.cats.tui.event.CatsExecutionEvent;
import com.endava.cats.tui.event.CatsExecutionEventPublisher;
import com.endava.cats.tui.model.TestResultSnapshot;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.KeyValuePair;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.util.WordUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.Getter;
import org.apache.commons.lang3.math.NumberUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.MDC;
import org.slf4j.event.Level;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.endava.cats.context.CatsGlobalContext.CONTRACT_PATH;
import static com.endava.cats.context.CatsGlobalContext.HTTP_METHOD;
import static com.endava.cats.model.CatsTestCase.SKIP_REPORTING;

/**
 * This class exposes methods to record the progress of a test case.
 * Instances are confined to the execution thread and are not safe for concurrent test execution because lifecycle
 * context and report buffers are session-owned.
 */
@ApplicationScoped
@DryRun
public class TestCaseListener {
    static final String ID = "id";
    private static final String FUZZER_KEY = "fuzzerKey";
    private static final String FUZZER = "fuzzer";
    private static final int NO_COLOR_PROGRESS_INTERVAL = 500;
    private static final List<String> NOT_NECESSARILY_DOCUMENTED = Arrays.asList("406", "415", "414", "501", "413", "431");
    private static final String RECEIVED_RESPONSE_IS_MARKED_AS_IGNORED_SKIPPING = "Received response is marked as ignored... skipping!";
    private static final List<String> CONTENT_TYPE_DONT_MATCH_SCHEMA = List.of("application/csv", "application/pdf");
    private static final Set<Integer> IO_ERROR_RESPONSE_CODES = Set.of(
            CatsResponse.ExceptionalResponse.EMPTY_BODY.responseCode(),
            CatsResponse.ExceptionalResponse.CONNECTION_REFUSED.responseCode(),
            CatsResponse.ExceptionalResponse.READ_TIMEOUT.responseCode(),
            CatsResponse.ExceptionalResponse.WRITE_TIMEOUT.responseCode(),
            CatsResponse.ExceptionalResponse.CONNECTION_TIMEOUT.responseCode(),
            CatsResponse.ExceptionalResponse.PROTOCOL_EXCEPTION.responseCode(),
            CatsResponse.ExceptionalResponse.CONNECTION_RESET.responseCode());
    final AtomicInteger testCounter = new AtomicInteger(0);
    final Map<String, CatsTestCase> testCaseMap = new HashMap<>();
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(TestCaseListener.class);
    private final ExecutionStatisticsListener executionStatisticsListener;
    private final TestReportsGenerator testReportsGenerator;
    private final CatsGlobalContext globalContext;
    private final IgnoreArguments ignoreArguments;
    private final ReportingArguments reportingArguments;
    private final FilterArguments filterArguments;
    private final CatsExecutionEventPublisher executionEventPublisher;
    private final ExecutionStopController executionStopController;
    private final ExecutionSummaryProvider executionSummaryProvider;
    private final ResponseSchemaValidator responseSchemaValidator;
    private final AtomicReference<PreparedDiscriminatorPaths> preparedDiscriminatorPaths = new AtomicReference<>();
    @Inject
    NamingArguments namingArguments;
    final BaselineFailureRegistry baselineFailureRegistry = new BaselineFailureRegistry();
    private boolean reportingInitialized;
    private boolean diagnosticOnlyMode;
    private List<String> addedOperations = List.of();
    private Consumer<String> beforeDeleteTestCallback;
    final List<CatsTestCaseSummary> testCaseSummaryDetails = new ArrayList<>();
    final List<CatsTestCaseExecutionSummary> testCaseExecutionDetails = new ArrayList<>();

    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion;
    @ConfigProperty(name = "quarkus.application.name", defaultValue = "cats")
    String appName;
    @ConfigProperty(name = "app.timestamp", defaultValue = "1-1-1")
    String appBuildTime;

    private final ConsoleProgressRenderer consoleProgressRenderer;

    /**
     * Constructs a TestCaseListener with the provided dependencies and configuration.
     *
     * @param catsGlobalContext    the global context for Cats
     * @param er                   the listener for execution statistics
     * @param testReportsGenerator the generator for test reports
     * @param ignoreArguments      the arguments for ignoring test cases
     * @param reportingArguments   the arguments for reporting test cases
     * @param filterArguments      the arguments for filtering fuzzers
     * @param executionEventPublisher publisher for presentation-neutral execution events
     * @param executionStopController controller for global execution limits
     * @param executionSummaryProvider provider for the final immutable execution snapshot
     */
    public TestCaseListener(CatsGlobalContext catsGlobalContext, ExecutionStatisticsListener er,
                            TestReportsGenerator testReportsGenerator, IgnoreArguments ignoreArguments,
                            ReportingArguments reportingArguments, FilterArguments filterArguments,
                            CatsExecutionEventPublisher executionEventPublisher,
                            ExecutionStopController executionStopController,
                            ExecutionSummaryProvider executionSummaryProvider) {
        this.executionStatisticsListener = er;
        this.testReportsGenerator = testReportsGenerator;
        this.ignoreArguments = ignoreArguments;
        this.globalContext = catsGlobalContext;
        this.reportingArguments = reportingArguments;
        this.filterArguments = filterArguments;
        this.executionEventPublisher = executionEventPublisher;
        this.executionStopController = executionStopController;
        this.executionSummaryProvider = executionSummaryProvider;
        this.responseSchemaValidator = new ResponseSchemaValidator();
        this.consoleProgressRenderer = new ConsoleProgressRenderer(reportingArguments, er);
    }

    private final class CleanupProgressBridge implements ReportCleanupProgressObserver {
        private static final long TUI_THROTTLE_NANOS = 100_000_000L;
        private final AtomicLong lastTuiEventNanos = new AtomicLong();

        @Override
        public void onCleanupStarted(Path reportingPath) {
            String label = formatCleanupFolder(reportingPath);
            consoleProgressRenderer.onCleanupStarted(label);
            lastTuiEventNanos.set(System.nanoTime());
            publishCleanupEvent(label, 0L, false);
        }

        @Override
        public void onCleanupProgress(Path reportingPath, long removedFiles) {
            consoleProgressRenderer.onCleanupProgress(removedFiles);
            long now = System.nanoTime();
            long previous = lastTuiEventNanos.get();
            if (now - previous >= TUI_THROTTLE_NANOS && lastTuiEventNanos.compareAndSet(previous, now)) {
                publishCleanupEvent(formatCleanupFolder(reportingPath), removedFiles, false);
            }
        }

        @Override
        public void onCleanupFinished(Path reportingPath, long removedFiles) {
            consoleProgressRenderer.onCleanupFinished(removedFiles);
            publishCleanupEvent(formatCleanupFolder(reportingPath), removedFiles, true);
        }

        private void publishCleanupEvent(String folder, long removedFiles, boolean finished) {
            if (executionEventPublisher != null && executionEventPublisher.hasSubscribers()) {
                executionEventPublisher.publish(new CatsExecutionEvent.ReportCleanupProgress(
                        Instant.now(), folder, removedFiles, finished));
            }
        }
    }

    private static String formatCleanupFolder(Path reportingPath) {
        return reportingPath == null ? "cats-report" : reportingPath.toString();
    }

    private static String replaceBrackets(String message, Object... params) {
        for (Object obj : params) {
            message = message.replaceFirst(Pattern.quote("{}"), Matcher.quoteReplacement(String.valueOf(obj)));
        }
        return message;
    }

    private static String separatorLine() {
        return ConsoleUtils.hairline(Math.max(ConsoleUtils.getConsoleColumns(22), 20));
    }

    /**
     * Performs setup actions before fuzzing for the specified fuzzer class.
     *
     * @param fuzzer the class representing the fuzzer
     */
    public void beforeFuzz(Class<?> fuzzer, String path, String httpMethod) {
        beforeFuzz(ConsoleUtils.removeFuzzerSuffix(fuzzer.getSimpleName()), path, httpMethod);
    }

    /**
     * Performs setup actions before fuzzing for a named fuzzer or custom rule.
     *
     * @param fuzzerName the display/rule name to record in reports and events
     * @param path       the contract path
     * @param httpMethod the HTTP method
     */
    public void beforeFuzz(String fuzzerName, String path, String httpMethod) {
        String clazz = fuzzerName.replaceAll("[a-z]", "");
        MDC.put(FUZZER, clazz);
        MDC.put(FUZZER_KEY, fuzzerName);
        MDC.put(CONTRACT_PATH, path);
        MDC.put(HTTP_METHOD, httpMethod);
        executionEventPublisher.publish(new CatsExecutionEvent.FuzzerStarted(Instant.now(),
                fuzzerName, path, httpMethod));
        this.notifySummaryObservers(path);
    }

    /**
     * Performs cleanup actions after fuzzing for a specific path and HTTP method.
     *
     * @param path the path for which fuzzing has been completed
     */
    public void afterFuzz(String path) {
        this.notifySummaryObservers(path);
        executionEventPublisher.publish(new CatsExecutionEvent.FuzzerCompleted(Instant.now(),
                MDC.get(FUZZER_KEY), path, MDC.get(HTTP_METHOD)));

        MDC.remove(FUZZER);
        MDC.remove(FUZZER_KEY);
        MDC.remove(CONTRACT_PATH);
        MDC.remove(HTTP_METHOD);
    }

    public void setBeforeDeleteTestCallback(Consumer<String> beforeDeleteTestCallback) {
        this.beforeDeleteTestCallback = beforeDeleteTestCallback;
    }

    /**
     * Enables or disables diagnostic-only reporting for unchanged {@code SEED_ONLY} upstream producers
     * during {@code --changedSince} runs so their failures are reported as {@code info} context without
     * failing the PR quality gate.
     */
    public void setDiagnosticOnlyMode(boolean diagnosticOnlyMode) {
        this.diagnosticOnlyMode = diagnosticOnlyMode;
    }

    /**
     * Records operations known to be newly added in this run (from {@code --changedSince}) so baseline
     * comparison classifies findings on them as {@code NEW} instead of {@code NOT_COMPARABLE}.
     */
    public void setAddedOperations(List<String> addedOperations) {
        this.addedOperations = addedOperations == null ? List.of() : List.copyOf(addedOperations);
    }

    /**
     * Creates and executes a test by running the provided runnable.
     * Logs test start, catches exceptions during execution, logs results, and performs necessary cleanup.
     *
     * @param externalLogger the external logger for logging test-related information
     * @param fuzzer         the fuzzer associated with the test
     * @param s              the runnable representing the test logic
     */
    public void createAndExecuteTest(PrettyLogger externalLogger, Fuzzer fuzzer, Runnable s, FuzzingData data) {
        CatsExecutionCancelledException.check();
        executionStopController.checkBeforeTest();
        if (beforeDeleteTestCallback != null && data != null && data.getMethod() == HttpMethod.DELETE) {
            Map<String, String> savedMdc = MDC.getCopyOfContextMap();
            try {
                beforeDeleteTestCallback.accept(data.getPath());
            } finally {
                if (savedMdc != null) {
                    MDC.setContextMap(savedMdc);
                }
            }
        }
        this.startTestCase(data);
        boolean cancelled = false;
        try {
            s.run();
        } catch (CatsExecutionCancelledException e) {
            cancelled = true;
            throw e;
        } catch (Exception e) {
            cancelled = ExecutionCancellation.isRequested();
            CatsExecutionCancelledException.check();
            CatsResultFactory.CatsResult catsResult = CatsResultFactory.createUnexpectedException(fuzzer.getClass().getSimpleName(), Optional.ofNullable(e.getMessage()).orElse(""));
            this.reportResultError(externalLogger, data, catsResult.reason(), catsResult.message());
            externalLogger.error("Exception while processing: {}", e.getMessage());
            externalLogger.debug("Detailed stacktrace", e);
            this.checkForIOErrors(e);
        } finally {
            if ((cancelled || ExecutionCancellation.isRequested()) && currentTestCase().getResult() == null) {
                this.cleanupTestCaseContext(MDC.get(ID));
            } else {
                this.endTestCase();
            }
        }
        CatsExecutionCancelledException.check();
        executionStopController.checkAfterTest();
    }

    /**
     * Returns the current name of the fuzzer being executed.
     *
     * @return the fuzzer name that is currently being run
     */
    public String getCurrentFuzzer() {
        return MDC.get(FUZZER_KEY);
    }

    /**
     * Returns the current test case number being executed.
     *
     * @return the test case number being executed
     */
    public int getCurrentTestCaseNumber() {
        return testCounter.get();
    }

    /**
     * Returns the current test case identifier being executed. The test case identifier is a UUID
     * that can be used to trace the test case in service logs.
     *
     * @return the test case identifier being executed
     */
    public String getTestIdentifier() {
        return currentTestCase().getTraceId();
    }

    private void startTestCase(FuzzingData data) {
        String testId = String.valueOf(testCounter.incrementAndGet());
        MDC.put(ID, testId);

        CatsTestCase testCase = new CatsTestCase();
        testCase.setTestId("Test " + testId);
        testCase.setContractPath(data.getContractPath());
        testCase.setPath(data.getContractPath());
        testCase.getRequest().setHttpMethod(String.valueOf(data.getMethod()));
        testCaseMap.put(testId, testCase);
    }

    /**
     * Adds a scenario to the test case and logs it using the provided logger.
     *
     * @param logger   the logger used to log the scenario
     * @param scenario the scenario description template
     * @param params   the parameters to replace placeholders in the scenario description
     */
    public void addScenario(PrettyLogger logger, String scenario, Object... params) {
        logger.info(scenario, params);
        currentTestCase().setScenario(replaceBrackets(scenario, params));
    }

    /**
     * Adds traceability for a value reused from a previously successful request.
     *
     * @param logger      logger used for the visible execution note
     * @param correlation applied runtime correlation
     */
    public void addRuntimeCorrelation(PrettyLogger logger, ResourceCorrelation correlation) {
        logger.note("Runtime resource correlation: [{} {} {}] supplied [{} {}] with value [{}]",
                correlation.getSourceMethod(), correlation.getSourcePath(), correlation.getSourceLocation(),
                correlation.getTargetLocation(), correlation.getTargetField(), correlation.getValue());
        CatsTestCase testCase = testCaseMap.get(MDC.get(ID));
        if (testCase != null) {
            testCase.getRequestProvenance().addRuntimeCorrelation(correlation);
        }
    }

    /**
     * Adds the request parts deliberately changed by the current fuzzer.
     *
     * @param mutationTargets mutations applied while constructing the request
     */
    public void addMutationTargets(Collection<RequestTarget> mutationTargets) {
        if ("FunctionalFlow".equals(getCurrentFuzzer())) {
            return;
        }
        CatsTestCase testCase = testCaseMap.get(MDC.get(ID));
        if (testCase != null) {
            testCase.getRequestProvenance().addMutationTargets(mutationTargets);
        }
    }

    /**
     * Adds an expected result to the test case and logs it using the provided logger.
     *
     * @param logger         the logger used to log the expected result
     * @param expectedResult the expected result description template
     * @param params         the parameters to replace placeholders in the expected result description
     */
    public void addExpectedResult(PrettyLogger logger, String expectedResult, Object... params) {
        logger.note(expectedResult, params);
        currentTestCase().setExpectedResult(replaceBrackets(expectedResult, params));
    }

    /**
     * Determines if fuzzer execution should continue based on the expected response code.
     * This method is used to filter fuzzers when --only4xxFuzzers or --only2xxFuzzers is enabled.
     * <p>
     * When filtering is active, this method will skip execution if the expected response code
     * doesn't match the filter criteria and log the reason for skipping.
     * </p>
     *
     * @param logger               the logger to use for skip messages
     * @param expectedResponseCode the expected response code family for the current test
     * @return true if execution should continue, false to skip the test
     */
    public boolean shouldContinueExecution(PrettyLogger logger, ResponseCodeFamily expectedResponseCode) {
        recordExpectedResponse(expectedResponseCode);
        // no filtering enabled
        if (!filterArguments.isOnly4xxFuzzers() && !filterArguments.isOnly2xxFuzzers()) {
            return true;
        }

        // can't decide -> don't filter
        if (expectedResponseCode == null) {
            return true;
        }

        String filterType = filterArguments.isOnly2xxFuzzers() ? "2XX" : "4XX";
        boolean matches = expectedResponseCode.allowedResponseCodes().stream()
                .anyMatch(code -> ResponseCodeFamily.matchAsCodeOrRange(code, filterType));

        if (!matches) {
            logger.skip("Skipping test - expected response code {} does not match {} (--{}Only enabled)",
                    expectedResponseCode.allowedResponseCodes(),
                    filterType,
                    filterArguments.isOnly2xxFuzzers() ? "positive" : "negative");
        }

        return matches;
    }

    private void recordExpectedResponse(ResponseCodeFamily family) {
        addExpectedResponse(new ExpectedResponse(family == null ? List.of() : family.allowedResponseCodes()));
    }

    /** Records a typed HTTP expectation from an executor without changing execution filters or verdicts. */
    public void addExpectedResponse(ExpectedResponse expectation) {
        Optional.ofNullable(testCaseMap.get(MDC.get(ID))).ifPresent(test -> test.recordExpectedResponse(expectation));
    }

    /**
     * Adds the specified path information to the current test case in the test case map.
     * The path is associated with the ongoing test case using the Mapped Diagnostic Context (MDC) identifier.
     *
     * @param path the path to be associated with the current test case
     */
    public void addPath(String path) {
        currentTestCase().setPath(path);
    }

    /**
     * Adds the specified contract path information to the current test case in the test case map.
     * The contract path is associated with the ongoing test case using the Mapped Diagnostic Context (MDC) identifier.
     *
     * @param path the contract path to be associated with the current test case
     */
    public void addContractPath(String path) {
        currentTestCase().setContractPath(path);
    }

    /**
     * Adds the specified server information to the current test case in the test case map.
     * The server information is associated with the ongoing test case using the Mapped Diagnostic Context (MDC) identifier.
     *
     * @param server the server information to be associated with the current test case
     */
    public void addServer(String server) {
        currentTestCase().setServer(server);
    }

    /**
     * Marks if the json payload is well-formed or not. This is useful for reporting display purposes,
     * to know if the json payload was valid or not.
     *
     * @param validJson true if the json is well-formed, false otherwise
     */
    public void addValidJson(boolean validJson) {
        currentTestCase().setValidJson(validJson);
    }

    /**
     * Adds the specified CatsRequest to the current test case in the test case map.
     * The CatsRequest is associated with the ongoing test case using the Mapped Diagnostic Context (MDC) identifier.
     *
     * @param request the CatsRequest to be associated with the current test case
     */
    public void addRequest(CatsRequest request) {
        currentTestCase().setRequest(request);
    }

    /**
     * Records how reliably the finding reported by the current test case is attributed to the fuzzed input.
     *
     * @param confidence the confidence level of the finding
     */
    public void addConfidence(FindingConfidence confidence) {
        currentTestCase().setConfidence(confidence);
    }

    /**
     * Records the authentication identity used for the current test case.
     *
     * @param identity identity name (WFC entry name, {@code "headers"}, or {@code "anonymous"})
     */
    public void addIdentity(String identity) {
        currentTestCase().setIdentity(identity);
    }

    /**
     * Runs an additional service call (e.g. a confirmation replay) without replacing the request, response
     * and detected error leaks already recorded for the current test case.
     *
     * @param call the additional call to execute
     * @return the response of the additional call
     */
    public CatsResponse callPreservingCurrentExchange(Supplier<CatsResponse> call) {
        CatsTestCase testCase = currentTestCase();
        CatsRequest request = testCase.getRequest();
        CatsResponse response = testCase.getResponse();
        String fullRequestPath = testCase.getFullRequestPath();
        String identity = testCase.getIdentity();
        List<String> errorLeaks = testCase.getErrorLeaks();
        try {
            return call.get();
        } finally {
            testCase.setRequest(request);
            testCase.setResponse(response);
            testCase.setFullRequestPath(fullRequestPath);
            testCase.setIdentity(identity);
            testCase.setErrorLeaks(errorLeaks);
        }
    }

    /**
     * Adds the specified CatsResponse to the current test case in the test case map.
     * The CatsResponse is associated with the ongoing test case using the Mapped Diagnostic Context (MDC) identifier.
     *
     * @param response the CatsResponse to be associated with the current test case
     */
    public void addResponse(CatsResponse response) {
        CatsTestCase testCase = currentTestCase();
        testCase.setResponse(response);
        executionStatisticsListener.recordResponseCode(response.getResponseCode());
        boolean expectsRateLimit = testCase.getRequest() != null && testCase.getRequest().isExpectsRateLimit();
        executionStatisticsListener.recordOperationResponse(resolveCurrentOperation(testCase, null),
                CatsResponse.wireCode(response), expectsRateLimit);
        if (!ignoreArguments.isIgnoreErrorLeaksCheck()) {
            extractErrorLeaks();
        }
    }

    private String resolveCurrentOperation(CatsTestCase testCase, String fallbackOperation) {
        String method = testCase != null && testCase.getHttpMethod() != null && !testCase.getHttpMethod().isBlank()
                && !"####".equals(testCase.getHttpMethod())
                ? testCase.getHttpMethod()
                : MDC.get(HTTP_METHOD);
        String path = testCase != null && testCase.getContractPath() != null && !testCase.getContractPath().isBlank()
                ? testCase.getContractPath()
                : MDC.get(CONTRACT_PATH);
        if (path != null && !path.isBlank()) {
            return method != null && !method.isBlank() ? method + " " + path : path;
        }
        return fallbackOperation;
    }

    /**
     * Adds the specified full request path information to the current test case in the test case map.
     * The full request path is associated with the ongoing test case using the Mapped Diagnostic Context (MDC) identifier.
     *
     * @param fullRequestPath the full request path to be associated with the current test case
     */
    public void addFullRequestPath(String fullRequestPath) {
        currentTestCase().setFullRequestPath(fullRequestPath);
    }

    private void recordTargetAvailability(CatsTestCase testCase) {
        if (executionStopController != null && testCase.getResponse() != null) {
            executionStopController.recordResponse(testCase.getContractPath(), CatsResponse.wireCode(testCase.getResponse()));
        }
    }

    private void endTestCase() {
        String testId = MDC.get(ID);
        try {
            CatsTestCase currentTestCase = currentTestCase();
            currentTestCase.setFuzzer(MDC.get(FUZZER_KEY));
            if (currentTestCase.countsTowardsTestLimit()) {
                executionStatisticsListener.increaseProcessedTests();
                recordTargetAvailability(currentTestCase);
            }
            if (currentTestCase.isNotSkipped()) {
                baselineFailureRegistry.recordOrAnnotate(currentTestCase, globalContext.getOpenAPI());
                ExecutionCancellation.writeReport(() -> testReportsGenerator.writeTestCase(currentTestCase));
                keepSummary(currentTestCase);
            } else {
                SensitiveDataPolicy.sanitize(currentTestCase, reportingArguments);
            }
            keepExecutionDetails(currentTestCase);
            if (executionEventPublisher.hasSubscribers()) {
                executionEventPublisher.publish(new CatsExecutionEvent.TestCompleted(Instant.now(),
                        TestResultSnapshot.from(currentTestCase, reportingArguments)));
            }
            int testNumber = NumberUtils.toInt(testId, 0);
            if (!reportingArguments.isColor() && reportingArguments.isSummaryInConsole()
                    && testNumber > 0 && testNumber % NO_COLOR_PROGRESS_INTERVAL == 0) {
                ConsoleUtils.renderRawRow(System.lineSeparator(), "%d tests · %s · %s".formatted(
                        testNumber, MDC.get(FUZZER_KEY),
                        ExecutionStatisticsListener.formatResultCounts(executionStatisticsListener.getErrors(),
                                executionStatisticsListener.getWarns(), executionStatisticsListener.getSuccess())));
            } else if (!filterArguments.isDryRun() && reportingArguments.isColor() && globalContext.getCatsConfiguration() != null) {
                consoleProgressRenderer.onTestTick(currentTestCase.getContractPath(), MDC.get(FUZZER),
                        globalContext.getCatsConfiguration().pathsToRun());
            }
            logger.info(separatorLine());
        } finally {
            cleanupTestCaseContext(testId);
        }
    }

    private void cleanupTestCaseContext(String testId) {
        CatsTestCase completed = testCaseMap.remove(testId);
        if (completed != null) {
            completed.setRequest(CatsRequest.empty());
            completed.setResponse(CatsResponse.empty());
        }
        MDC.remove(ID);
    }

    /**
     * Records that an HTTP request is about to be attempted and notifies live presentation layers.
     */
    public void recordRequestAttempt() {
        executionStatisticsListener.increaseRequestsAttempted();
        executionEventPublisher.publish(new CatsExecutionEvent.RequestAttempted(Instant.now()));
    }

    /**
     * Records that a logical HTTP request was throttled on its initial attempt and notifies live presentation layers.
     */
    public void recordRequestThrottled(String fallbackOperation, long waitMs, int effectiveRpm, int configuredRpm) {
        String operation = resolveCurrentOperation(testCaseMap.get(MDC.get(ID)), fallbackOperation);
        executionStatisticsListener.recordThrottledRequest(operation, effectiveRpm, configuredRpm);
        executionEventPublisher.publish(new CatsExecutionEvent.Throttled(Instant.now(), waitMs, effectiveRpm));
    }

    /**
     * Records a subsequent throttle on a retry of an already-throttled logical request.
     */
    public void recordThrottledRetryAttempt(long waitMs, int effectiveRpm, int configuredRpm) {
        executionStatisticsListener.recordEffectiveRate(effectiveRpm, configuredRpm);
        executionEventPublisher.publish(new CatsExecutionEvent.Throttled(Instant.now(), waitMs, effectiveRpm));
    }

    /**
     * Records that a previously throttled request succeeded after retrying.
     */
    public void recordThrottledRequestRetriedSuccessfully() {
        executionStatisticsListener.recordThrottledRequestRetried();
    }

    /**
     * Updates the current effective request rate in execution statistics.
     */
    public void recordEffectiveRate(int effectiveRpm, int configuredRpm) {
        executionStatisticsListener.recordEffectiveRate(effectiveRpm, configuredRpm);
    }

    /**
     * Checks whether waiting for {@code waitMs} would exceed the configured {@code --stopAfterTimeInSec} deadline.
     */
    public boolean wouldExceedTimeLimit(long waitMs, long nowMillis) {
        return executionStopController != null && executionStopController.wouldExceedTimeLimit(waitMs, nowMillis);
    }

    private void keepSummary(CatsTestCase testCase) {
        CatsTestCaseSummary summary = CatsTestCaseSummary.fromCatsTestCase(testCase);
        summary.attachRequestFingerprint(RequestFingerprint.of(testCase));
        summary.attachRequestShape(RequestShape.of(testCase, discriminatorPaths()));
        if (summary.getError() || summary.getWarning()) {
            summary.attachErrorSignature(errorSignatureOf(testCase, summary, summary.getRequestVocabulary()));
        }
        testCaseSummaryDetails.add(summary);
    }

    private RequestShape.DiscriminatorPaths discriminatorPaths() {
        long version = globalContext.getDiscriminatorPathsVersion();
        PreparedDiscriminatorPaths prepared = preparedDiscriminatorPaths.get();
        if (prepared == null || prepared.version() != version) {
            prepared = new PreparedDiscriminatorPaths(version, RequestShape.DiscriminatorPaths.of(globalContext.getDiscriminatorPaths()));
            preparedDiscriminatorPaths.set(prepared);
        }
        return prepared.paths();
    }

    private record PreparedDiscriminatorPaths(long version, RequestShape.DiscriminatorPaths paths) {
    }

    private ErrorSignature errorSignatureOf(CatsTestCase testCase, CatsTestCaseSummary summary, RequestVocabulary vocabulary) {
        ErrorResponseContract declaredBody = ErrorResponseContracts.lookup(globalContext.getOpenAPI(), summary.getHttpMethod(),
                summary.getPath(), summary.getHttpResponseCode());
        return ErrorSignatureMasker.signatureOf(testCase.getResponse().getBody(), null, vocabulary, declaredBody);
    }

    private void keepExecutionDetails(CatsTestCase testCase) {
        if (testCase.notIgnoredForExecutionStatistics() && reportingArguments.isPrintExecutionStatistics()) {
            testCaseExecutionDetails.add(new CatsTestCaseExecutionSummary(testCase.getTestId(), testCase.getPath(),
                    testCase.getHttpMethod(), testCase.getResponse().getResponseTimeInMs()));
        }
    }

    /**
     * Configures the phase label shown on single-pass progress rows (e.g. {@code Linting}, {@code Random}, {@code Flow}, {@code Template}).
     *
     * @param label human-readable single-pass label
     */
    public void setProgressLabel(String label) {
        consoleProgressRenderer.setSinglePassLabel(label);
    }

    /**
     * Notifies summary observers that a new execution wave has started.
     *
     * @param waveIndex  1-based index of the starting wave
     * @param totalWaves total number of waves planned for this run
     * @param waveName   human-readable wave name (e.g. {@code Seed}, {@code Coverage}, {@code Crash}, {@code Full})
     */
    public void notifySummaryWaveStarted(int waveIndex, int totalWaves, String waveName) {
        if (globalContext.getCatsConfiguration() == null) {
            return;
        }
        consoleProgressRenderer.onWaveStarted(waveIndex, totalWaves, waveName);
    }

    /**
     * Notifies summary observers about the progress of a specific path and HTTP method during the testing session.
     * If configured to display summaries in the console, this method renders the progress dynamically.
     *
     * @param path the path for which the progress is being reported
     */
    public void notifySummaryObservers(String path) {
        if (globalContext.getCatsConfiguration() == null) {
            return;
        }
        consoleProgressRenderer.onProgress(path, MDC.get(FUZZER), globalContext.getCatsConfiguration().pathsToRun());
    }

    private void renderGlobalFuzzersStatistics() {
        if (reportingArguments.isConsoleOutputSuppressed() || reportingArguments.isSummaryInConsole()) {
            return;
        }
        consoleProgressRenderer.renderStandaloneGlobalRow();
    }

    private void awaitPendingReportCleanupIfNotCancelled(ExecutionSummary executionSummary) {
        if (!Thread.currentThread().isInterrupted() && !isCancelledOutcome(executionSummary)) {
            awaitPendingReportCleanup();
        }
    }

    private void markAllPathsAsDone(ExecutionSummary executionSummary) {
        consoleProgressRenderer.finishSession(isCancelledOutcome(executionSummary));
    }

    private static boolean isCancelledOutcome(ExecutionSummary executionSummary) {
        return executionSummary != null
                && executionSummary.outcome() != null
                && executionSummary.outcome().status() == RunOutcome.Status.CANCELLED;
    }

    /**
     * Updates the progress with a new character to signal progress.
     *
     * @param data the FuzzingData context
     */
    public void updateUnknownProgress(FuzzingData data) {
        this.notifySummaryObservers(data.getContractPath());
    }

    /**
     * Starts a new testing session, initializing necessary configurations and logging session information.
     * This method sets default values for identifiers and logs session details such as application name,
     * version, build time, and platform.
     */
    public void startSession() {
        executionStatisticsListener.startSession();
        reportingInitialized = false;
        diagnosticOnlyMode = false;
        addedOperations = List.of();
        lastProblems = List.of();
        testCaseMap.clear();
        testCaseSummaryDetails.clear();
        testCaseExecutionDetails.clear();
        baselineFailureRegistry.clear();
        consoleProgressRenderer.reset();
        testCounter.set(0);
        MDC.remove(ID);
        MDC.remove(FUZZER);
        MDC.remove(FUZZER_KEY);

        String osDetails = System.getProperty("os.name") + "-" + System.getProperty("os.version") + "-" + System.getProperty("os.arch");

        executionEventPublisher.publish(new CatsExecutionEvent.SessionStarted(Instant.now(), appName, appVersion,
                appBuildTime, osDetails));

        if (reportingArguments.isConsoleOutputSuppressed()) {
            return;
        }
        ConsoleUtils.emptyLine();
        String debugTag = reportingArguments.isDebug() ? " " + AnsiUtils.dim("(debug: ALL)") : "";
        String sep = ConsoleUtils.dotSeparator();
        String sessionLine = "%s %s%s%s%s%s%s".formatted(
                ConsoleStyleUtils.brand(appName), AnsiUtils.dim(appVersion),
                sep, AnsiUtils.dim("built " + appBuildTime + " UTC"),
                sep, AnsiUtils.dim(osDetails), debugTag);
        if (reportingArguments.isPrintPerPathSummary()) {
            logger.config("Starting {}", sessionLine);
        } else {
            logger.start("Starting {}", sessionLine);
        }
    }

    /**
     * Initializes the reporting path using the associated test case exporter.
     *
     * @throws IOException if an I/O error occurs during the initialization process
     */
    public void initReportingPath() throws IOException {
        testReportsGenerator.setCleanupProgressObserver(new CleanupProgressBridge());
        testReportsGenerator.initPath(null);
        reportingInitialized = true;
    }

    /**
     * Initializes the reporting path using the associated test case exporter.
     *
     * @param folder the folder path where the reporting should be initialized
     * @throws IOException if an I/O error occurs during the initialization process
     */
    public void initReportingPath(String folder) throws IOException {
        testReportsGenerator.setCleanupProgressObserver(new CleanupProgressBridge());
        testReportsGenerator.initPath(folder);
        reportingInitialized = true;
    }

    /**
     * Waits for any asynchronous background report directory cleanup to finish.
     */
    public void awaitPendingReportCleanup() {
        if (testReportsGenerator != null) {
            testReportsGenerator.awaitPendingCleanup();
        }
    }

    /**
     * Writes an individual test case using the associated test case exporter.
     *
     * @param catsTestCase the CatsTestCase to be written
     */
    public void writeIndividualTestCase(CatsTestCase catsTestCase) {
        testReportsGenerator.writeTestCase(catsTestCase);
    }

    /**
     * Writes helper files using the associated test case exporter.
     * This method delegates the task of writing helper files to the underlying test case exporter.
     */
    public void writeHelperFiles() {
        testReportsGenerator.writeHelperFiles();
    }

    /**
     * Ends the test session by performing necessary actions such as writing summaries, helper files, and performance reports.
     * Additionally, prints execution details using the associated logger.
     *
     * @return the immutable final execution summary shared by reports and presentation layers
     */
    public ExecutionSummary endSession() {
        boolean interrupted = Thread.interrupted();
        try {
            return endSessionUninterrupted();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private ExecutionSummary endSessionUninterrupted() {
        diagnosticOnlyMode = false;
        List<Problem> problems = prepareProblems();
        this.lastProblems = problems;
        evaluateBaselineIfConfigured(problems);
        ExecutionSummary executionSummary = executionSummaryProvider.snapshot();
        if (!reportingInitialized) {
            consoleProgressRenderer.stopTicker();
            return executionSummary;
        }
        try {
            markAllPathsAsDone(executionSummary);
            renderGlobalFuzzersStatistics();
            awaitPendingReportCleanupIfNotCancelled(executionSummary);
            reportingArguments.enableAdditionalLoggingIfSummary();
            testReportsGenerator.writeHelperFiles();
            testReportsGenerator.writeErrorsByReason(testCaseSummaryDetails);
            testReportsGenerator.writeTopFuzzers(testCaseSummaryDetails);
            testReportsGenerator.writePerformanceReport(testCaseExecutionDetails);
            if (!addedOperations.isEmpty()) {
                testReportsGenerator.setAddedOperations(addedOperations);
            }
            testReportsGenerator.writeSummary(testCaseSummaryDetails, executionSummary, problems);
            testReportsGenerator.printExecutionDetails(executionSummary, problems);
            printBaselineComparisonIfConfigured(executionSummary);
            if (!reportingArguments.isConsoleOutputSuppressed()) {
                writeRecordedErrorsIfPresent();
            }
        } catch (Exception e) {
            String details = "Report generation failed: " + Optional.ofNullable(e.getMessage())
                    .orElse(e.getClass().getSimpleName());
            executionStatisticsListener.markFailed(details);
            logger.error("{}", details);
            logger.debug("Detailed stacktrace", e);
            ExecutionSummary failedSummary = executionSummaryProvider.snapshot();
            if (reportingInitialized) {
                try {
                    testReportsGenerator.writeSummary(testCaseSummaryDetails, failedSummary, problems);
                } catch (Exception summaryFailure) {
                    logger.debug("Unable to write the failed execution outcome to the summary report", summaryFailure);
                }
            }
            return failedSummary;
        }
        return executionSummary;
    }

    /**
     * Prepares console separation before fuzzing begins in summary verbosity.
     */
    public void renderFuzzingHeader() {
        // Summary output uses clean tabular whitespace rather than a full-width banner.
    }

    @Getter
    private ComparisonResult lastBaselineComparison;
    private BaselineComparisonEngine.Reports lastBaselineReports;
    @Getter
    private boolean baselineUsageError;
    @Getter
    private List<Problem> lastProblems = List.of();

    public String getReportingPath() {
        Path path = testReportsGenerator != null ? testReportsGenerator.getReportingPath() : null;
        return path != null ? path.toString() : reportingArguments.getOutputReportFolder();
    }

    private List<Problem> prepareProblems() {
        ClusterCompute.assignErrorTemplates(testCaseSummaryDetails, globalContext.getOpenAPI());
        return ProblemCatalog.build(testCaseSummaryDetails, new ResponseSchemaNames(globalContext.getOpenAPI()));
    }

    private void evaluateBaselineIfConfigured(List<Problem> problems) {
        lastBaselineComparison = null;
        lastBaselineReports = null;
        baselineUsageError = false;
        if (executionSummaryProvider == null || executionSummaryProvider.getQualityGateArguments() == null) {
            return;
        }
        var qg = executionSummaryProvider.getQualityGateArguments();
        qg.setBaselineRegressionDetected(null);
        if (qg.getBaseline() == null) {
            return;
        }
        try {
            lastBaselineReports = new BaselineComparisonEngine.Reports(qg.getBaseline().toString(), "current run",
                    BaselineComparisonEngine.loadReport(qg.getBaseline().toPath()), currentReport(problems, null));
            lastBaselineComparison = BaselineComparisonEngine.compare(lastBaselineReports,
                    new ComparisonPolicy(qg.isFailOnNewWarnings(), qg.isFailOnNewVariants(), qg.isFailOnNotComparable()));
            qg.setBaselineRegressionDetected(lastBaselineComparison.regression());
        } catch (IOException | RuntimeException e) {
            reportBaselineUsageError(qg.getBaseline(), e);
            qg.setBaselineRegressionDetected(true);
        }
    }

    private void reportBaselineUsageError(java.io.File baseline, Exception failure) {
        baselineUsageError = true;
        logger.fatal("Unable to load baseline report from {}: {}", baseline, failure.getMessage());
    }

    // The console shares the coverage and target totals notes of cats compare, which need the final counts.
    private void printBaselineComparisonIfConfigured(ExecutionSummary totals) {
        if (lastBaselineComparison != null && !reportingArguments.isConsoleOutputSuppressed() &&
                executionSummaryProvider != null && executionSummaryProvider.getQualityGateArguments() != null) {
            BaselineComparisonEngine.renderToConsole(logger, lastBaselineComparison, new BaselineComparisonEngine.Reports(
                    lastBaselineReports.baselineName(), lastBaselineReports.targetName(), lastBaselineReports.baseline(), currentReport(lastProblems, totals)));
        }
    }

    private CatsTestReport currentReport(List<Problem> problems, ExecutionSummary totals) {
        List<String> contractOps = TestCaseExporter.contractOperations(globalContext.getOpenAPI());
        CatsTestReport.CatsTestReportBuilder report = CatsTestReport.builder().problemKeyVersion(Problem.KEY_VERSION)
                .profile(resolveProfile())
                .randomSeed(CatsRandom.getStoredSeed())
                .problems(problems).testCases(testCaseSummaryDetails).addedOperations(addedOperations)
                .contractOperations(contractOps.isEmpty() ? null : contractOps);
        Optional.ofNullable(totals).ifPresent(summary -> report.errors(summary.errors()).warnings(summary.warnings())
                .reportedResults(summary.reportedResults()).totalTestsExecuted(summary.totalTestsExecuted())
                .skippedFromReporting(summary.skippedFromReporting()));
        return report.build();
    }

    private String resolveProfile() {
        CatsConfiguration config = globalContext.getCatsConfiguration();
        if (config != null && config.profile() != null && !config.profile().isBlank()) {
            return config.profile();
        }
        if (filterArguments != null && filterArguments.getProfile() != null && !filterArguments.getProfile().isBlank()) {
            return filterArguments.getProfile();
        }
        return null;
    }

    private void writeRecordedErrorsIfPresent() {
        globalContext.writeRecordedErrorsIfPresent();
    }

    private void setResultReason(CatsResultFactory.CatsResult catsResult) {
        CatsTestCase testCase = currentTestCase();
        testCase.setResultReason(catsResult.reason());
    }

    private void setResultReason(String reason) {
        CatsTestCase testCase = currentTestCase();
        testCase.setResultReason(reason);
    }

    /**
     * If {@code --ignoreResponseCodes} is supplied and the response code received from the service
     * is in the ignored list, the method will actually report INFO instead of WARN.
     * If {@code --skipReportingForIgnored} is also enabled, the reporting for these ignored codes will be skipped entirely.
     *
     * @param logger  the current logger
     * @param message message to be logged
     * @param params  params needed by the message
     */
    void reportWarn(PrettyLogger logger, String message, Object... params) {
        if (diagnosticOnlyMode) {
            reportDiagnosticInfo(logger, null, message, params);
            return;
        }
        this.logger.debug("Reporting warn with message: {}", replaceBrackets(message, params));
        CatsTestCase testCase = currentTestCase();
        CatsResponse catsResponse = Optional.ofNullable(testCase.getResponse()).orElse(CatsResponse.empty());
        List<String> detectedKeyWords = testCase.getErrorLeaks();

        if (hasReportableKeywordLeaks(testCase)) {
            logger.debug("Detected keywords in response body: {}", detectedKeyWords);
            reportError(logger, CatsResultFactory.createErrorLeaksDetectedInResponse(detectedKeyWords));
        } else if (ignoreArguments.isSkipReportingForWarnings()) {
            this.logger.debug(RECEIVED_RESPONSE_IS_MARKED_AS_IGNORED_SKIPPING);
            this.skipFromReporting(logger, message, params,
                    "Skip reporting as --skipReportingForWarning is enabled");
        } else if (ignoreArguments.isNotIgnoredResponse(catsResponse) && !isSuppressedByBlackbox(testCase)) {
            this.logger.debug("Received response is not marked as ignored... reporting warn!");
            executionStatisticsListener.increaseWarns(testCase.getContractPath());
            logger.warning(message, params);
            this.recordResult(message, params, Level.WARN.toString().toLowerCase(Locale.ROOT), logger);
        } else if (ignoreArguments.isSkipReportingForIgnoredCodes()) {
            this.logger.debug(RECEIVED_RESPONSE_IS_MARKED_AS_IGNORED_SKIPPING);
            this.skipFromReporting(logger, message, params,
                    "Some response elements were marked as ignored and --skipReportingForIgnored is enabled.");
        } else {
            testCase.setResultIgnoreDetails(Level.WARN.toString());
            this.logger.debug("Received response is marked as ignored... reporting info!");
            this.reportInfo(logger, message, params);
        }
    }

    private void extractErrorLeaks() {
        CatsTestCase testCase = currentTestCase();
        if (testCase.getResponse() == null || testCase.getResponse().getBody() == null || testCase.getResponse().isBodyTruncated()) {
            return;
        }
        String bodyToLowerCase = testCase.getResponse().getBody().toLowerCase(Locale.ROOT);
        List<String> keywords = WordUtils.getKeywordsMatching(bodyToLowerCase, globalContext.getErrorLeaksKeywords());
        testCase.setErrorLeaks(keywords);
    }

    private void reportWarnOrInfoBasedOnCheck(PrettyLogger logger, FuzzingData data, CatsResultFactory.CatsResult catsResult, boolean ignoreCheck, Object... params) {
        if (ignoreCheck) {
            setResultReason(catsResult);
            currentTestCase().setResultIgnoreDetails(Level.WARN.toString());
            this.reportInfo(logger, catsResult, params);
        } else {
            this.reportResultWarn(logger, data, catsResult.reason(), catsResult.message(), params);
        }
    }


    /**
     * Reports a warning result for a test using the provided logger, reason, message, and parameters.
     * When {@code --strict} is enabled in {@link NamingArguments}, warnings are escalated to errors
     * (taking precedence over {@code --skipReportingForWarnings}).
     *
     * @param logger  the logger used to log result-related information
     * @param data    the fuzzing data associated with the test
     * @param reason  the reason for the warning result
     * @param message the warning message to be reported
     * @param params  additional parameters to be formatted into the message
     */
    public void reportResultWarn(PrettyLogger logger, FuzzingData data, String reason, String message, Object... params) {
        if (diagnosticOnlyMode) {
            reportDiagnosticInfo(logger, reason, message, params);
            return;
        }
        if (namingArguments != null && namingArguments.isStrict()) {
            setResultReason(reason);
            this.reportError(logger, message, params);
            return;
        }
        setResultReason(reason);
        this.reportWarn(logger, message, params);
    }

    public boolean reportTruncatedResponse(PrettyLogger logger, FuzzingData data, CatsResponse response) {
        if (response == null || !response.isBodyTruncated()) {
            return false;
        }
        CatsResultFactory.CatsResult truncated = CatsResultFactory.createResponseBodyTruncated(
                response.getCapturedBodyBytes(), response.getResponseBodyLimit(), response.getDeclaredContentLength());
        this.reportResultWarn(logger, data, truncated.reason(), truncated.message());
        return true;
    }

    public boolean reportRateLimitedResponse(PrettyLogger logger, FuzzingData data, CatsResponse response) {
        if (response == null || !response.isRateLimited()) {
            return false;
        }
        CatsResultFactory.CatsResult rateLimited = CatsResultFactory.createRateLimited(response.getRateLimitRetries());
        this.reportResultWarn(logger, data, rateLimited.reason(), rateLimited.message());
        return true;
    }

    private void reportError(PrettyLogger logger, CatsResultFactory.CatsResult catsResult, Object... params) {
        setResultReason(catsResult);
        this.reportError(logger, catsResult.message(), params);
    }

    /**
     * If {@code --ignoreResponseCodes} is supplied and the response code received from the service
     * is in the ignored list, the method will actually report INFO instead of ERROR.
     * If {@code --skipReportingForIgnored} is also enabled, the reporting for these ignored codes will be skipped entirely.
     *
     * @param logger  the current logger
     * @param message message to be logged
     * @param params  params needed by the message
     */
    void reportError(PrettyLogger logger, String message, Object... params) {
        if (diagnosticOnlyMode) {
            reportDiagnosticInfo(logger, null, message, params);
            return;
        }
        this.logger.debug("Reporting error with message: {}", replaceBrackets(message, params));
        CatsTestCase testCase = currentTestCase();
        CatsResponse catsResponse = Optional.ofNullable(testCase.getResponse()).orElse(CatsResponse.empty());

        if ((ignoreArguments.isNotIgnoredResponse(catsResponse) && !isSuppressedByBlackbox(testCase))
                || catsResponse.exceedsExpectedResponseTime(reportingArguments.getMaxResponseTime())
                || isException(catsResponse)) {
            this.logger.debug("Received response is not marked as ignored... reporting error!");
            logAndRecordError(logger, message, params, testCase, catsResponse);
        } else if (hasReportableKeywordLeaks(testCase)) {
            CatsResultFactory.CatsResult result = CatsResultFactory.createErrorLeaksDetectedInResponse(testCase.getErrorLeaks());
            setResultReason(result.reason());
            logAndRecordError(logger, result.message(), testCase.getErrorLeaks().toArray(), testCase, catsResponse);
        } else if (ignoreArguments.isSkipReportingForIgnoredCodes()) {
            this.logger.debug(RECEIVED_RESPONSE_IS_MARKED_AS_IGNORED_SKIPPING);
            this.skipFromReporting(logger, message, params,
                    "Some response elements were marked as ignored and --skipReportingForIgnored is enabled.");
        } else {
            testCase.setResultIgnoreDetails(Level.ERROR.toString());
            this.logger.debug("Received response is marked as ignored... reporting info!");
            this.reportInfo(logger, message, params);
        }
        recordAuthAndIoErrors(catsResponse);
    }

    private boolean isSuppressedByBlackbox(CatsTestCase testCase) {
        CatsResponse response = Optional.ofNullable(testCase.getResponse()).orElse(CatsResponse.empty());
        return ignoreArguments.isBlackbox() && !isException(response)
                && CatsResponse.ExceptionalResponse.fromResponseCode(response.getResponseCode()).isEmpty()
                && !response.exceedsExpectedResponseTime(reportingArguments.getMaxResponseTime())
                && !BlackboxSeverityPolicy.isReportable(FindingEvidence.from(testCase, getCurrentFuzzer()));
    }

    private boolean hasReportableKeywordLeaks(CatsTestCase testCase) {
        CatsResponse response = Optional.ofNullable(testCase.getResponse()).orElse(CatsResponse.empty());
        boolean serverError = ResponseCodeFamily.is5xxCode(response.getResponseCode())
                && !ResponseCodeFamily.isUnimplemented(response.getResponseCode());
        return hasKeywordLeaks(testCase) && (!ignoreArguments.isBlackbox() || serverError);
    }

    private void logAndRecordError(PrettyLogger logger, String message, Object[] params, CatsTestCase testCase, CatsResponse catsResponse) {
        executionStatisticsListener.increaseErrors(testCase.getContractPath());
        logger.error(message, params);
        this.recordResult(message, params, Level.ERROR.toString().toLowerCase(Locale.ROOT), logger);
        this.renderProgress(catsResponse);
    }

    /**
     * Checks if the response body contains keywords that might suggest security issues or error details leaks.
     * It also checks if the {@code --ignoreErrorLeaksCheck} argument is enabled.
     *
     * @param catsTestCase the current test case
     * @return {@code true} if the response body contains keywords that might suggest security issues or error details leaks; otherwise, {@code false}
     */
    boolean hasKeywordLeaks(CatsTestCase catsTestCase) {
        return !ignoreArguments.isIgnoreErrorLeaksCheck() && !catsTestCase.getErrorLeaks().isEmpty();
    }


    /**
     * When {@code --printProgress} is enabled we output in the console the url that fails.
     *
     * @param catsResponse the CatsResponse object
     */
    private void renderProgress(CatsResponse catsResponse) {
        if (reportingArguments.isPrintProgress() && !reportingArguments.isTui()) {
            ConsoleUtils.renderSameRowAndMoveToNextLine("+ " + catsResponse.getPath());
        }
    }

    private boolean isException(CatsResponse catsResponse) {
        return !catsResponse.isValidErrorCode();
    }

    private void recordAuthAndIoErrors(CatsResponse catsResponse) {
        int responseCode = catsResponse.getResponseCode();
        if (responseCode == 401 || responseCode == 403) {
            executionStatisticsListener.increaseAuthErrors();
        } else if (IO_ERROR_RESPONSE_CODES.contains(responseCode)) {
            executionStatisticsListener.increaseIoErrors();
        }
    }

    private void checkForIOErrors(Exception e) {
        if (!(e instanceof JsonParseException) && e.getCause() instanceof IOException) {
            executionStatisticsListener.increaseIoErrors();
        }
    }

    /**
     * Reports an error result for a test using the provided logger, reason, message, and parameters.
     *
     * @param logger  the logger used to log result-related information
     * @param data    the fuzzing data associated with the test
     * @param reason  the reason for the error result
     * @param message the error message to be reported
     * @param params  additional parameters to be formatted into the message
     */
    public void reportResultError(PrettyLogger logger, FuzzingData data, String reason, String message, Object... params) {
        setResultReason(reason);
        this.reportError(logger, message, params);
    }

    /**
     * Reports a security finding according to its confidence: {@code CONFIRMED} and {@code FIRM} findings are errors,
     * {@code TENTATIVE} findings are warnings, unless the response is a 5XX, which is always an error. For a
     * {@code TENTATIVE} finding on a 5XX response that leaks error details, the leak is reported instead, as it is
     * the more reliable finding.
     *
     * @param logger   the logger used to log result-related information
     * @param data     the fuzzing data associated with the test
     * @param response the response in which the finding was detected
     * @param finding  the finding to report
     */
    public void reportSecurityFinding(PrettyLogger logger, FuzzingData data, CatsResponse response, SecurityFinding finding) {
        boolean serverError = ResponseCodeFamily.is5xxCode(response.getResponseCode());
        if (!finding.confidence().isReliable() && serverError && hasKeywordLeaks(currentTestCase())) {
            this.reportError(logger, CatsResultFactory.createErrorLeaksDetectedInResponse(currentTestCase().getErrorLeaks()));
            return;
        }
        addConfidence(finding.confidence());
        if (finding.confidence().isReliable() || serverError) {
            this.reportResultError(logger, data, finding.reason(), finding.messageWithConfidence());
        } else {
            this.reportResultWarn(logger, data, finding.reason(), finding.messageWithConfidence());
        }
    }

    private void reportSkipped(PrettyLogger logger, Object... params) {
        logger.skip("Skipped due to: {}", params);
        CatsTestCase testCase = currentTestCase();
        testCase.setResultSkipped();
        testCase.setResultDetails(replaceBrackets("Skipped due to: {}", params));
    }

    void reportInfo(PrettyLogger logger, String message, Object... params) {
        if (diagnosticOnlyMode) {
            reportDiagnosticInfo(logger, null, message, params);
            return;
        }
        CatsTestCase testCase = currentTestCase();
        CatsResponse catsResponse = Optional.ofNullable(testCase.getResponse()).orElse(CatsResponse.empty());
        List<String> detectedKeyWords = testCase.getErrorLeaks();

        if (shouldRecheckInfoResponse(testCase) && reportRateLimitedResponse(logger, null, catsResponse)) {
            return;
        }
        if (shouldRecheckInfoResponse(testCase) && reportRedirectLimitOrLoopResponse(logger, null, catsResponse)) {
            return;
        }
        if (shouldRecheckInfoResponse(testCase) && reportTruncatedResponse(logger, null, catsResponse)) {
            return;
        }
        if (hasReportableKeywordLeaks(testCase)) {
            logger.debug("Detected keywords in response body: {}", detectedKeyWords);
            reportError(logger, CatsResultFactory.createErrorLeaksDetectedInResponse(detectedKeyWords));
        } else if (ignoreArguments.isSkipReportingForSuccess()) {
            this.logger.debug(RECEIVED_RESPONSE_IS_MARKED_AS_IGNORED_SKIPPING);
            this.skipFromReporting(logger, message, params,
                    "Skip reporting as --skipReportingForSuccess is enabled");
        } else if ((ignoreArguments.isIgnoredResponse(catsResponse) || isSuppressedByBlackbox(testCase))
                && ignoreArguments.isSkipReportingForIgnoredCodes()) {
            this.logger.debug(RECEIVED_RESPONSE_IS_MARKED_AS_IGNORED_SKIPPING);
            this.skipFromReporting(logger, message, params,
                    "Some response elements were marked as ignored and --skipReportingForIgnored is enabled.");
        } else if (catsResponse.exceedsExpectedResponseTime(reportingArguments.getMaxResponseTime())) {
            this.logger.debug("Received response time exceeds --maxResponseTimeInMs: actual {}, max {}",
                    catsResponse.getResponseTimeInMs(), reportingArguments.getMaxResponseTime());
            this.reportError(logger, CatsResultFactory.createResponseTimeExceedsMax(catsResponse.getResponseTimeInMs(), reportingArguments.getMaxResponseTime()));
        } else {
            executionStatisticsListener.increaseSuccess(testCase.getContractPath());
            logger.success(message, params);
            this.recordResult(message, params, "success", logger);
        }
    }

    private boolean shouldRecheckInfoResponse(CatsTestCase testCase) {
        return !ignoreArguments.isBlackbox() || testCase.getResultIgnoreDetails() == null;
    }

    private void reportDiagnosticInfo(PrettyLogger logger, String reason, String message, Object... params) {
        if (reason != null) {
            setResultReason(reason);
        }
        CatsTestCase testCase = currentTestCase();
        testCase.setResultIgnoreDetails("SEED_ONLY");
        String diagnosticMessage = "[SEED_ONLY producer diagnostic] " + message;
        executionStatisticsListener.increaseSuccess(testCase.getContractPath());
        logger.info(diagnosticMessage, params);
        this.recordResult(diagnosticMessage, params, "success", logger);
    }

    private void reportInfo(PrettyLogger logger, CatsResultFactory.CatsResult catsResult, Object... params) {
        this.reportInfo(logger, catsResult.message(), params);
    }

    /**
     * Reports an informational result for a test using the provided logger, message, and parameters.
     *
     * @param logger  the logger used to log result-related information
     * @param data    the fuzzing data associated with the test
     * @param message the informational message to be reported
     * @param params  additional parameters to be formatted into the message
     */
    public void reportResultInfo(PrettyLogger logger, FuzzingData data, String message, Object... params) {
        this.reportInfo(logger, message, params);
    }

    /**
     * Reports the result of a test based on the provided parameters, including response code, schema matching, and content type.
     * It also performs checks if response body matches schema.
     *
     * @param logger             the logger used to log result-related information
     * @param data               the fuzzing data associated with the test
     * @param response           the response received from the test
     * @param expectedResultCode the expected response code family
     */
    public void reportResult(PrettyLogger logger, FuzzingData data, CatsResponse response, ResponseCodeFamily expectedResultCode) {
        this.reportResult(logger, data, response, expectedResultCode, true, true);
    }

    /**
     * Reports the result of a test based on the provided parameters, including response code, schema matching, and content type.
     *
     * @param logger                      the logger used to log result-related information
     * @param data                        the fuzzing data associated with the test
     * @param response                    the response received from the test
     * @param expectedResultCode          the expected response code family
     * @param shouldMatchToResponseSchema a flag indicating whether the response should match the expected schema
     */
    public void reportResult(PrettyLogger logger, FuzzingData data, CatsResponse response, ResponseCodeFamily expectedResultCode, boolean shouldMatchToResponseSchema) {
        this.reportResult(logger, data, response, expectedResultCode, shouldMatchToResponseSchema, true);
    }

    /**
     * Reports the result of a test based on the provided parameters, including response code, schema matching, and content type.
     *
     * @param logger                      the logger used to log result-related information
     * @param data                        the fuzzing data associated with the test
     * @param response                    the response received from the test
     * @param expectedResultCode          the expected response code family
     * @param shouldMatchToResponseSchema a flag indicating whether the response should match the expected schema
     * @param shouldMatchContentType      a flag indicating whether the response content type should match the one from the OpenAPI spec
     */
    public void reportResult(PrettyLogger logger, FuzzingData data, CatsResponse response, ResponseCodeFamily expectedResultCode, boolean shouldMatchToResponseSchema, boolean shouldMatchContentType) {
        expectedResultCode = resolveEffectiveExpectedResponseCode(data, expectedResultCode);
        recordExpectedResponse(expectedResultCode);
        ResponseSchemaValidator.ValidationResult schemaValidation = validateSchemaForReport(data, response, shouldMatchToResponseSchema);
        ResponseAssertions assertions = buildResponseAssertions(data, response, expectedResultCode, schemaValidation, shouldMatchContentType);

        if (!reportNonContractOutcome(logger, data, response, expectedResultCode, assertions)) {
            reportContractResult(logger, data, response, expectedResultCode, assertions, schemaValidation);
        }
    }

    private ResponseSchemaValidator.ValidationResult validateSchemaForReport(FuzzingData data, CatsResponse response, boolean shouldMatchToResponseSchema) {
        boolean skipSchemaCheck = !shouldMatchToResponseSchema
                || data.getMethod() == HttpMethod.HEAD
                || data.isInferredPath()
                || ignoreArguments.isIgnoreResponseBodyCheck();
        return skipSchemaCheck ? ResponseSchemaValidator.ValidationResult.valid() : this.validateResponseSchema(response, data);
    }

    private ResponseAssertions buildResponseAssertions(FuzzingData data, CatsResponse response, ResponseCodeFamily expectedResultCode,
                                                       ResponseSchemaValidator.ValidationResult schemaValidation, boolean shouldMatchContentType) {
        boolean matchesResponseSchema = schemaValidation.isValid();
        boolean responseCodeExpected = this.isResponseCodeExpected(response, expectedResultCode);
        boolean inferred = data.isInferredPath();
        boolean responseCodeDocumented = inferred || this.isResponseCodeDocumented(data, response);
        boolean isResponseContentTypeMatching = data.getMethod() == HttpMethod.HEAD || inferred || !shouldMatchContentType
                || this.isResponseContentTypeMatching(response, data);

        this.logger.debug("matchesResponseSchema {}, responseCodeExpected {}, responseCodeDocumented {}, schemaValidationErrors {}",
                matchesResponseSchema, responseCodeExpected, responseCodeDocumented, schemaValidation.errors());
        return ResponseAssertions.builder().matchesResponseSchema(matchesResponseSchema)
                .responseCodeDocumented(responseCodeDocumented).responseCodeExpected(responseCodeExpected)
                .responseCodeUnimplemented(ResponseCodeFamily.isUnimplemented(response.getResponseCode()))
                .matchesContentType(isResponseContentTypeMatching).build();
    }

    private boolean reportNonContractOutcome(PrettyLogger logger, FuzzingData data, CatsResponse response,
                                             ResponseCodeFamily expectedResultCode, ResponseAssertions assertions) {
        Optional<CatsResponse.ExceptionalResponse> exceptionalResponse =
                CatsResponse.ExceptionalResponse.fromResponseCode(response.getResponseCode());
        if (response.getResponseCode() == CatsResponse.ExceptionalResponse.CALL_TIMEOUT.responseCode()) {
            this.reportError(logger, CatsResultFactory.createCallTimeoutExceeded(response.getResponseTimeInMs()));
        } else if (exceptionalResponse.isPresent()) {
            this.reportError(logger, CatsResultFactory.createExceptionalResponse(exceptionalResponse.get(), response.getResponseTimeInMs()));
        } else if (response.isRateLimited()) {
            this.reportRateLimitedResponse(logger, data, response);
        } else if (response.isRedirectLimitOrLoop()) {
            this.reportRedirectLimitOrLoopResponse(logger, data, response);
        } else if (response.isEffectiveStatusUnknown() && !assertions.responseCodeExpected) {
            this.reportResultInfo(logger, data, CatsResultFactory.UNKNOWN_EFFECTIVE_STATUS, response.getResponseCode());
        } else if (response.isBodyTruncated() && !assertions.responseCodeExpected) {
            reportUnexpectedResponseCode(logger, response, expectedResultCode, assertions);
        } else if (response.isBodyTruncated()) {
            reportTruncatedResponse(logger, data, response);
        } else if (assertions.responseCodeExpected && hasForbiddenNoContentPayload(response)) {
            CatsResultFactory.CatsResult noContentViolation = CatsResultFactory.createNoContentResponseWithBody(
                    CatsResponse.wireCode(response), response.getDeclaredContentLength(), response.getCapturedBodyBytes());
            this.reportResultWarn(logger, data, noContentViolation.reason(), noContentViolation.message());
        } else {
            return false;
        }
        return true;
    }

    private void reportContractResult(PrettyLogger logger, FuzzingData data, CatsResponse response,
                                      ResponseCodeFamily expectedResultCode, ResponseAssertions assertions,
                                      ResponseSchemaValidator.ValidationResult schemaValidation) {
        boolean unexpectedRedirect = ResponseCodeFamily.is3xxCode(CatsResponse.wireCode(response)) && !assertions.responseCodeExpected;
        if (unexpectedRedirect) {
            reportUnexpectedResponseCode(logger, response, expectedResultCode, assertions);
        } else if (assertions.isNotMatchingContentType() && !ignoreArguments.isIgnoreResponseContentTypeCheck()) {
            this.logger.debug("Response content type not matching contract");
            CatsResultFactory.CatsResult contentTypeNotMatching = CatsResultFactory.createNotMatchingContentType(
                    data.getContentTypesByResponseCode(contractLookupCode(data, response)), response.getResponseContentType());
            this.reportResultWarn(logger, data, contentTypeNotMatching.reason(), contentTypeNotMatching.message());
        } else if (assertions.isResponseCodeExpectedAndDocumentedAndMatchesResponseSchema()) {
            this.logger.debug("Response code expected and documented and matches response schema");
            this.reportInfo(logger, CatsResultFactory.createExpectedResponse(CatsResponse.displayCode(response)));
        } else if (assertions.isResponseCodeExpectedAndDocumentedButDoesntMatchResponseSchema()) {
            this.logger.debug("Response code expected and documented but doesn't match response schema");
            this.reportWarnOrInfoBasedOnCheck(logger, data,
                    CatsResultFactory.createNotMatchingResponseSchema(CatsResponse.displayCode(response), schemaValidation.details()),
                    ignoreArguments.isIgnoreResponseBodyCheck());
        } else if (assertions.isResponseCodeExpectedButNotDocumented()) {
            this.logger.debug("Response code expected but not documented");
            this.reportWarnOrInfoBasedOnCheck(logger, data,
                    CatsResultFactory.createUndocumentedResponseCode(response, String.valueOf(expectedResultCode.allowedResponseCodes()), String.valueOf(data.getResponseCodes())),
                    ignoreArguments.isIgnoreResponseCodeUndocumentedCheck());
        } else {
            reportUnexpectedResponseCode(logger, response, expectedResultCode, assertions);
        }
    }

    private void reportUnexpectedResponseCode(PrettyLogger logger, CatsResponse response, ResponseCodeFamily expectedResultCode,
                                              ResponseAssertions assertions) {
        if (isNotFound(response)) {
            this.logger.debug("NOT_FOUND response");
            this.reportError(logger, CatsResultFactory.createNotFound());
        } else if (assertions.isResponseCodeDocumentedButNotExpected() && assertions.isResponseCodeUnimplemented()) {
            this.logger.debug("Response code unimplemented");
            CatsResultFactory.CatsResult notImplementedResult = CatsResultFactory.createNotImplemented();
            this.reportResultWarn(logger, null, notImplementedResult.reason(), notImplementedResult.message());
        } else if (assertions.isResponseCodeDocumentedButNotExpected()) {
            this.logger.debug("Response code documented but not expected");
            this.reportError(logger, CatsResultFactory.createUnexpectedResponseCode(
                    response, expectedResultCode.allowedResponseCodes().toString(), maskedLocation(response)));
        } else {
            this.logger.debug("Unexpected behaviour");
            this.reportError(logger, CatsResultFactory.createUnexpectedBehaviour(
                    response, expectedResultCode.allowedResponseCodes().toString(), maskedLocation(response)));
        }
    }

    private ResponseCodeFamily resolveEffectiveExpectedResponseCode(FuzzingData data, ResponseCodeFamily defaultExpected) {
        ResponseCodeFamily fallback = defaultExpected;
        if (data != null && data.isRedirectOnlyOperation() && isPositive2xxExpectation(defaultExpected)) {
            fallback = new ResponseCodeFamilyDynamic(data.getDocumentedRedirectCodes());
        }
        String path = data != null ? data.getPath() : null;
        String method = data != null ? String.valueOf(data.getMethod()).toLowerCase(Locale.ROOT) : "";
        return this.getExpectedResponseCodeConfiguredFor(MDC.get(FUZZER_KEY), path, method, fallback);
    }

    private static boolean isPositive2xxExpectation(ResponseCodeFamily expected) {
        return expected == ResponseCodeFamilyPredefined.TWOXX
                || expected == ResponseCodeFamilyPredefined.TWOXX_GENERIC;
    }

    public boolean reportRedirectLimitOrLoopResponse(PrettyLogger logger, FuzzingData data, CatsResponse response) {
        if (response == null || !response.isRedirectLimitOrLoop()) {
            return false;
        }
        if (response.getRedirectStopReason() == RedirectStopReason.REDIRECT_LOOP) {
            this.reportError(logger, CatsResultFactory.createRedirectLoop(response, maskedLocation(response)));
        } else {
            CatsResultFactory.CatsResult maxExceeded = CatsResultFactory.createMaxRedirectsExceeded(response, maskedLocation(response));
            this.reportResultWarn(logger, data, maxExceeded.reason(), maxExceeded.message());
        }
        return true;
    }

    private String maskedLocation(CatsResponse response) {
        return response.getLocationHeader()
                .map(loc -> reportingArguments != null && reportingArguments.shouldMaskHeader("Location")
                        ? SensitiveDataPolicy.REDACTED
                        : SensitiveDataPolicy.maskUrlPreservingPathForDisplay(loc, reportingArguments))
                .orElse(null);
    }

    private static boolean hasForbiddenNoContentPayload(CatsResponse response) {
        int code = CatsResponse.wireCode(response);
        if (response == null || (code != ResponseCodeFamily.STATUS_NO_CONTENT && code != ResponseCodeFamily.STATUS_RESET_CONTENT)) {
            return false;
        }
        return response.getDeclaredContentLength() > 0
                || response.getCapturedBodyBytes() > 0
                || hasPositiveContentLengthHeader(response.getHeaders());
    }

    private static boolean hasPositiveContentLengthHeader(List<KeyValuePair<String, String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return false;
        }
        return headers.stream()
                .filter(header -> header.getKey() != null && "Content-Length".equalsIgnoreCase(header.getKey()))
                .map(KeyValuePair::getValue)
                .anyMatch(TestCaseListener::isPositiveLong);
    }

    private static boolean isPositiveLong(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            return Long.parseLong(value.trim()) > 0;
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private boolean isResponseContentTypeMatching(CatsResponse response, FuzzingData data) {
        String lookupCode = contractLookupCode(data, response);
        String lookupRange = contractLookupRange(data, response);
        boolean declared = data.hasDeclaredContentTypes(lookupCode, lookupRange);
        if (ResponseCodeFamily.is3xxCode(CatsResponse.wireCode(response)) && !declared) {
            return true;
        }
        boolean responseDoesNotHaveContentType = response.getResponseContentType() == null;
        boolean responseContentTypeDefined = data.getContentTypesByResponseCode(lookupCode)
                .stream()
                .anyMatch(contentType -> areContentTypesEquivalent(response.getResponseContentType(), contentType));
        boolean unknownContentType = response.isUnknownContentType();

        return (!declared && responseDoesNotHaveContentType) || responseContentTypeDefined || unknownContentType;
    }

    boolean areContentTypesEquivalent(String firstContentType, String secondContentType) {
        return ContentTypeUtils.areContentTypesEquivalent(firstContentType, secondContentType);
    }

    private boolean isNotFound(CatsResponse response) {
        return response != null && response.getResponseCode() == 404;
    }

    private boolean isResponseCodeDocumented(FuzzingData data, CatsResponse response) {
        Set<String> responseCodes = Optional.ofNullable(data.getResponseCodes()).orElse(Collections.emptySet());
        return CatsResponse.contractKey(response, responseCodes).isPresent() || isNotTypicalDocumentedResponseCode(response);
    }

    private boolean hasDocumentedEffectiveCode(FuzzingData data, CatsResponse response) {
        Set<String> responseCodes = data == null ? Collections.emptySet()
                : Optional.ofNullable(data.getResponseCodes()).orElse(Collections.emptySet());
        return CatsResponse.effectiveContractKey(response, responseCodes).isPresent();
    }

    private String contractLookupCode(FuzzingData data, CatsResponse response) {
        return isUndocumentedRemappedResponse(response, data)
                ? response.wireResponseCodeAsString()
                : response.responseCodeAsString();
    }

    private String contractLookupRange(FuzzingData data, CatsResponse response) {
        return isUndocumentedRemappedResponse(response, data)
                ? response.wireResponseCodeAsResponseRange()
                : response.responseCodeAsResponseRange();
    }

    private boolean isUndocumentedRemappedResponse(CatsResponse response, FuzzingData data) {
        return response.isStatusRemapped() && !hasDocumentedEffectiveCode(data, response);
    }

    /**
     * Skips the current test, adds the skip reason to the expected results, and reports the test as skipped using the provided logger.
     *
     * @param logger     the logger used to log skip-related information
     * @param skipReason the reason for skipping the test
     */
    public void skipTest(PrettyLogger logger, String skipReason) {
        this.addExpectedResult(logger, skipReason);
        this.reportSkipped(logger, skipReason);
    }

    private void skipFromReporting(PrettyLogger logger, String resultMessage, Object[] resultParams,
                                   String skipReason) {
        executionStatisticsListener.increaseSkippedFromReporting(currentTestCase().getContractPath());
        this.skipTest(logger, skipReason);
        this.recordResult(resultMessage, resultParams, SKIP_REPORTING, logger);
    }

    /**
     * Checks if a fuzzed field is not a discriminator based on the configured discriminators in the global context.
     *
     * @param fuzzedField the fuzzed field to check
     * @return true if the fuzzed field is not a discriminator, false otherwise
     */
    public boolean isFieldNotADiscriminator(String fuzzedField) {
        return !globalContext.isDiscriminator(fuzzedField);
    }

    /**
     * Returns the expected HTTP response code from the {@code fuzzersConfig:} section of {@code cats.yml}
     *
     * @param fuzzer       the name of the fuzzer
     * @param defaultValue default value when property is not found
     * @param path         the current path being fuzzed
     * @param method       the current http method being fuzzed
     * @return the value of the property if found or null otherwise
     */
    public ResponseCodeFamily getExpectedResponseCodeConfiguredFor(String fuzzer, String path, String method, ResponseCodeFamily defaultValue) {
        List<String> keysToTry = new ArrayList<>();
        keysToTry.add(fuzzer + "." + path + "." + method + ".expectedResponseCode");  // most specific
        keysToTry.add(fuzzer + "." + path + ".expectedResponseCode");
        keysToTry.add(fuzzer + "." + method + ".expectedResponseCode");
        keysToTry.add(fuzzer + ".expectedResponseCode");  // least specific

        for (String key : keysToTry) {
            String value = globalContext.getExpectedResponseCodeConfigured(key);
            logger.debug("Checking configuration key {}, value {}", key, value);

            if (value != null) {
                List<String> responseCodes = Arrays.stream(value.split(",", -1))
                        .map(String::trim)
                        .filter(item -> item.length() == 3)
                        .toList();
                return new ResponseCodeFamilyDynamic(responseCodes);
            }
        }

        logger.debug("No configuration found, using default value");
        return defaultValue;
    }

    private void recordResult(String message, Object[] params, String result, PrettyLogger logger) {
        CatsTestCase testCase = currentTestCase();
        testCase.setResult(result);
        testCase.setResultDetails(replaceBrackets(message, params));
        logger.star("{}, Path {}, HttpMethod {}, Result {}", testCase.getTestId(), testCase.getPath(), Optional.ofNullable(testCase.getRequest()).orElse(CatsRequest.empty()).getHttpMethod(), result);
        storeSuccessfulDelete(testCase);
    }

    void storeSuccessfulDelete(CatsTestCase testCase) {
        if (ResponseCodeFamily.is2xxCode(testCase.getResponse().getResponseCode())
                && HttpMethod.DELETE.name().equalsIgnoreCase(testCase.getRequest().getHttpMethod())
                && !hasMutatedDeleteUrl(testCase)) {
            globalContext.getSuccessfulDeletes().add(testCase.getRequest().getUrl());
            logger.note("Storing successful DELETE: {}", testCase.getRequest().getUrl());
        }
    }

    private static boolean hasMutatedDeleteUrl(CatsTestCase testCase) {
        return testCase.getMutationTargets().stream()
                .map(RequestTarget::location)
                .anyMatch(location -> location == RequestTarget.Location.PATH
                        || location == RequestTarget.Location.QUERY
                        || location == RequestTarget.Location.HTTP_METHOD);
    }

    /**
     * The response code is expected if the response code received from the server matches the Cats test case expectations.
     * There is also a particular case when we fuzz GET requests, and we reach unimplemented endpoints. This is why we also test for 501
     *
     * @param response           response received from the service
     * @param expectedResultCode what is CATS expecting in this scenario
     * @return {@code true} if the response matches CATS expectations and {@code false} otherwise
     */
    private boolean isResponseCodeExpected(CatsResponse response, ResponseCodeFamily expectedResultCode) {
        return expectedResultCode.matchesAllowedResponseCodes(response.responseCodeAsString());
    }

    private ResponseSchemaValidator.ValidationResult validateResponseSchema(CatsResponse response, FuzzingData data) {
        try {
            String lookupCode = contractLookupCode(data, response);
            String lookupRange = contractLookupRange(data, response);
            if (response.getBody() == null || response.isBodyTruncated() || isResponseContentTypeNotMatchable(response)
                    || isNotTypicalDocumentedResponseCode(lookupCode)
                    || isBodylessDocumentedRedirect(response, data, lookupCode, lookupRange)) {
                return ResponseSchemaValidator.ValidationResult.valid();
            }

            ResponseSchemaValidator.ValidationResult validation = responseSchemaValidator.validate(
                    response, data, lookupCode, lookupRange);
            if (validation.performed()) {
                if (validation.isValid() && !isFuzzedFieldPresentInResponse(response) && isErrorResponse(response)) {
                    return ResponseSchemaValidator.ValidationResult.invalid(List.of("Error response does not identify the fuzzed field"));
                }
                return validation;
            }

            List<String> responses = this.getExpectedResponsesByResponseCode(lookupCode, lookupRange, data);
            boolean matches = isResponseEmpty(response, responses)
                    || isEmptyArray(response.getJsonBody())
                    || isActualResponseMatchingDocumentedResponses(response, responses);
            return matches ? ResponseSchemaValidator.ValidationResult.valid()
                    : ResponseSchemaValidator.ValidationResult.invalid(List.of());
        } catch (Exception e) {
            logger.debug("Something happened while matching response schema!", e);
            //if something happens during json parsing we consider it doesn't match schema
            return ResponseSchemaValidator.ValidationResult.invalid(List.of("Response schema validation failed: " + e.getMessage()));
        }
    }

    private boolean isBodylessDocumentedRedirect(CatsResponse response, FuzzingData data,
                                                 String lookupCode, String lookupRange) {
        if (!ResponseCodeFamily.isRedirectCode(CatsResponse.wireCode(response))) {
            return false;
        }
        return data.getResponseSchema(lookupCode, lookupRange, response.getResponseContentType()).isEmpty()
                && CatsUtil.isEmpty(this.getExpectedResponsesByResponseCode(lookupCode, lookupRange, data));
    }

    private boolean isResponseContentTypeNotMatchable(CatsResponse response) {
        return CONTENT_TYPE_DONT_MATCH_SCHEMA
                .stream()
                .anyMatch(dontMatchContentType -> areContentTypesEquivalent(dontMatchContentType, response.getResponseContentType()));
    }

    private boolean isEmptyArray(JsonElement jsonElement) {
        return jsonElement.isJsonArray() && isEmptyBody(jsonElement.toString());
    }

    private List<String> getExpectedResponsesByResponseCode(String lookupCode, String lookupRange, FuzzingData data) {
        Map<String, List<String>> responsesMap = Optional.ofNullable(data.getResponses()).orElse(Collections.emptyMap());
        if (responsesMap.containsKey(lookupCode)) {
            return Optional.ofNullable(responsesMap.get(lookupCode)).orElse(List.of());
        }
        if (lookupRange == null) {
            return List.of();
        }
        List<String> byRange = responsesMap.getOrDefault(lookupRange,
                responsesMap.get(lookupRange.toLowerCase(Locale.ROOT)));
        return Optional.ofNullable(byRange).orElse(List.of());
    }

    private boolean isActualResponseMatchingDocumentedResponses(CatsResponse response, List<String> responses) {
        return responses != null && responses.stream().anyMatch(responseSchema -> matchesElement(responseSchema, response.getJsonBody()))
                && (isFuzzedFieldPresentInResponse(response) || !isErrorResponse(response));
    }

    private boolean isErrorResponse(CatsResponse response) {
        return ResponseCodeFamilyPredefined.FOURXX.matchesAllowedResponseCodes(response.responseCodeAsString());
    }

    private boolean isFuzzedFieldPresentInResponse(CatsResponse response) {
        return !ignoreArguments.isCheckFieldInResponse() ||
                response.getResponseValidationField() == null ||
                response.getBody()
                        .replaceAll("[-_#.\\s]+", "")
                        .toLowerCase(Locale.ROOT)
                        .contains(response.getResponseValidationField()
                                .replaceAll("[-_#.\\s]+", "")
                                .toLowerCase(Locale.ROOT));
    }

    private boolean isNotTypicalDocumentedResponseCode(CatsResponse response) {
        return isNotTypicalDocumentedResponseCode(response.responseCodeAsString());
    }

    private boolean isNotTypicalDocumentedResponseCode(String responseCode) {
        return NOT_NECESSARILY_DOCUMENTED.contains(responseCode);
    }

    private boolean isResponseEmpty(CatsResponse response, List<String> responses) {
        return (responses == null || responses.isEmpty()) && isEmptyBody(response.getBody());
    }

    private boolean isEmptyBody(String body) {
        boolean isEmptyString = body.trim().isEmpty();
        boolean isEmptyArray = body.trim().equalsIgnoreCase("[]");
        boolean isEmptyJson = body.trim().equalsIgnoreCase("{}");

        return isEmptyString || isEmptyArray || isEmptyJson;
    }

    private boolean matchesElement(String responseSchema, JsonElement element) {
        if (element.isJsonArray()) {
            return matchesArrayElement(responseSchema, element);
        }

        return matchesSingleElement(responseSchema, element, "ROOT");
    }

    private boolean matchesArrayElement(String responseSchema, JsonElement element) {
        JsonArray jsonArray = ((JsonArray) element);

        if (jsonArray.isEmpty() && JsonParser.parseString(responseSchema).isJsonArray()) {
            return true;
        } else if (jsonArray.isEmpty()) {
            return false;
        }

        JsonElement firstElement = jsonArray.get(0);
        return matchesSingleElement(responseSchema, firstElement, "ROOT");
    }

    private boolean matchesSingleElement(String responseSchema, JsonElement element, String name) {
        if (element.isJsonObject() && globalContext.getAdditionalProperties().containsKey(name)) {
            return true;
        }
        if (doesNotHaveAResponseSchema(responseSchema)) {
            return true;
        }
        if (!element.isJsonObject()) {
            return responseSchema.toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT));
        }

        boolean matches = true;
        for (Map.Entry<String, JsonElement> inner : element.getAsJsonObject().entrySet()) {
            matches = matches && matchesSingleElement(responseSchema, inner.getValue(), inner.getKey());
        }

        return matches;
    }

    private static boolean doesNotHaveAResponseSchema(String responseSchema) {
        return responseSchema == null || FuzzingData.UNDESCRIBED_BODY.equals(responseSchema);
    }

    private CatsTestCase currentTestCase() {
        return testCaseMap.get(MDC.get(ID));
    }

    public void recordError(String error) {
        globalContext.recordError(error);
    }

    @Builder
    static class ResponseAssertions {
        private final boolean matchesResponseSchema;
        private final boolean responseCodeExpected;
        private final boolean responseCodeDocumented;
        private final boolean responseCodeUnimplemented;
        private final boolean matchesContentType;

        private boolean isNotMatchingContentType() {
            return !matchesContentType;
        }

        private boolean isResponseCodeExpectedAndDocumentedAndMatchesResponseSchema() {
            return matchesResponseSchema && responseCodeDocumented && responseCodeExpected;
        }

        private boolean isResponseCodeExpectedAndDocumentedButDoesntMatchResponseSchema() {
            return !matchesResponseSchema && responseCodeDocumented && responseCodeExpected;
        }

        private boolean isResponseCodeDocumentedButNotExpected() {
            return responseCodeDocumented && !responseCodeExpected;
        }

        private boolean isResponseCodeExpectedButNotDocumented() {
            return responseCodeExpected && !responseCodeDocumented;
        }

        private boolean isResponseCodeUnimplemented() {
            return responseCodeUnimplemented;
        }
    }
}
