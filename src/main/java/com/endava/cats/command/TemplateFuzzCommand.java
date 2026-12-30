package com.endava.cats.command;

import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.IgnoreArguments;
import com.endava.cats.args.MatchArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.QualityGateArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.args.StopArguments;
import com.endava.cats.args.UserArguments;
import com.endava.cats.command.model.CatsRunJsonOutput;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.dsl.DynamicValueResolver;
import com.endava.cats.exception.CatsExecutionCancelledException;
import com.endava.cats.exception.CatsExecutionLimitReachedException;
import com.endava.cats.exception.ExecutionCancellation;
import com.endava.cats.execution.ExecutionStopController;
import com.endava.cats.fuzzer.special.TemplateFuzzer;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RunOutcome;
import com.endava.cats.report.ExecutionStatisticsListener;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.AnsiUtils;
import com.endava.cats.util.ConsoleStyleUtils;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.HttpHeaders;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.VersionProvider;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.quarkus.arc.Unremovable;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Inject;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * This will run the TemplateFuzzer based on a supplied template request payload, rather than OpenAPI specs.
 * The command expects a {@code --data} argument with the request payload for HTTP request with bodies or
 * a path containing query or path parameters for non-body requests.
 * The Fuzzers will only apply for fields supplied in the {@code --targetFields} argument.
 */
@CommandLine.Command(
        name = "template",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "Run Fuzzers based on a supplied request template or query & path params",
        abbreviateSynopsis = true,
        synopsisHeading = "%nUsage: ",
        exitCodeListHeading = "%n@|bold,underline Exit Codes:|@%n",
        exitCodeList = {"@|bold 0|@:Successful program execution",
                "@|bold 1|@:Fuzzing findings violated the quality gate",
                "@|bold 2|@:Usage error: user input for the command was incorrect",
                "@|bold 3|@:Runtime error: an execution or I/O error occurred",
                "@|bold 130|@:Execution cancelled by user"},
        footerHeading = "%n@|bold,underline Examples:|@%n",
        footer = {"  Run fuzz tests for a given POST request:",
                "    cats template -H header=value -X POST --data '{\"field1\":\"value1\",\"field2\":\"value2\",\"field3\":\"value3\"}' --targetFields \"field1,field2,header\" -i \"2XX,4XX\" http://service-url ",
                "", "  Run fuzz tests for a given GET request:",
                "    cats template -X GET --targetFields \"path1,query1\" -i \"2XX,4XX\" http://service-url/path1?query1=test&query2",
                "", "  Run fuzz tests for a given GET request in continuous fuzz mode for 5 seconds:",
                "    cats template -X GET --targetFields \"path1,query1\" -i \"2XX,4XX\" http://service-url/path1?query1=test&query2 --random --stopAfterTimeInSec 5"},
        versionProvider = VersionProvider.class)
@Unremovable
public class TemplateFuzzCommand implements Runnable, CommandLine.IExitCodeGenerator {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(TemplateFuzzCommand.class);
    private int exitCode = CatsExitCode.OK;

    /**
     * Keyword used to mark fields to fuzz.
     */
    public static final String FUZZ = "FUZZ";

    @CommandLine.Parameters(index = "0",
            paramLabel = "<url>",
            description = "Full URL path of the service endpoint. This should include query params for non-body HTTP requests.")
    String url;

    @CommandLine.Mixin
    ConfigOptions configOptions;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline API Options:|@%n", exclusive = false)
    ApiArguments apiArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Authentication Options:|@%n", exclusive = false)
    AuthArguments authArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Reporting Options:|@%n", exclusive = false)
    ReportingArguments reportingArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Match Options:|@%n", exclusive = false)
    MatchArguments matchArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Ignore Options:|@%n", exclusive = false)
    IgnoreArguments ignoreArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Stop Options:|@%n", exclusive = false)
    StopArguments stopArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Dictionary Options:|@%n", exclusive = false)
    UserArguments userArguments;

    @Inject
    @CommandLine.ArgGroup(heading = "%n@|bold,underline Quality Gate Options:|@%n", exclusive = false)
    QualityGateArguments qualityGateArguments;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Inject
    TemplateFuzzer templateFuzzer;

    @Inject
    TestCaseListener testCaseListener;

    @Inject
    ExecutionStatisticsListener executionStatisticsListener;

    @Inject
    CatsGlobalContext catsGlobalContext;

    @Inject
    FilesArguments filesArguments;

    @Inject
    ProcessingArguments processingArguments;

    @Inject
    ExecutionStopController executionStopController;

    @CommandLine.Option(names = {"--correlations", "--correlate"},
            description = "Specifies a YAML file with cross-field correlation rules (when/then set or omit) applied to request payloads")
    private File correlationsFile;

    @Getter
    @ConfigProperty(name = "quarkus.application.version", defaultValue = "1.0.0")
    String appVersion;

    @CommandLine.Option(names = {"--headers"},
            description = "A YAML file with custom headers that will be passed along with the request and/or fuzzed")
    File headersFile;

    @CommandLine.Option(names = {"-H", "--header"},
            description = "Specifies the headers that will be passed along with the request and/or fuzzed. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    Map<String, String> headers = Map.of(HttpHeaders.ACCEPT, "application/json", HttpHeaders.CONTENT_TYPE, "application/json");

    @CommandLine.Option(names = {"--data"},
            description = "Specifies the request body used for fuzzing. The request body must be a valid request for the supplied url." +
                    "If the value of the argument starts with @|bold @|@ it will be considered a file")
    String data;

    @CommandLine.Option(names = {"-X", "--httpMethod"},
            description = "The HTTP method. For HTTP methods requiring a body, a valid @|bold,underline --data|@ argument is required. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    HttpMethod httpMethod = HttpMethod.POST;

    @CommandLine.Option(names = {"--targetFields"},
            description = "A comma separated list of fully qualified request fields, HTTP headers, path and/or query parameters that the Fuzzers will apply to", split = ",")
    Set<String> targetFields;

    @Setter
    @CommandLine.Option(names = {"--random"},
            description = "When set to @|bold true|@, it will run continuous fuzzing. You must also supply a `--stopXXX` argument in order for the execution to stop. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean random;

    @CommandLine.Option(names = {"--seed"},
            description = "The seed to be used for random number generation. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private long seed;

    @CommandLine.Option(names = {"--responseStatusField"},
            description = "Dot-separated JSON response field (e.g. @|bold result.providerCode|@) containing the effective HTTP status code (100-599) when an API wraps errors inside HTTP 200 envelopes.")
    String responseStatusField;

    @Override
    public void run() {
        exitCode = CatsExitCode.OK;
        if (reportingArguments.isTui()) {
            throw new CommandLine.ParameterException(spec.commandLine(),
                    "--tui is not supported by the template command; use an OpenAPI-backed fuzzing command");
        }
        ExecutionInterruptGuard.run(this::executeSession, reportingArguments.isConsoleOutputSuppressed());
    }

    private void executeSession() {
        boolean sessionStarted = false;
        boolean fuzzerStarted = false;
        boolean parameterError = false;
        String fuzzingPath = null;
        String previousResponseStatusField = applyResponseStatusFieldOverride();
        try {
            testCaseListener.startSession();
            sessionStarted = true;
            startExecutionStopController();
            this.init();
            FuzzingData fuzzingData = buildFuzzingData();
            templateFuzzer.setRandom(random);
            printCompactBanner(fuzzingData);
            testCaseListener.setProgressLabel("Template");
            fuzzingPath = fuzzingData.getContractPath();
            beforeFuzz(fuzzingPath, fuzzingData.getMethod().name());
            fuzzerStarted = true;
            templateFuzzer.fuzz(fuzzingData);
        } catch (CatsExecutionLimitReachedException e) {
            executionStatisticsListener.markLimitReached(e.getMessage());
            logger.info("{}", e.getMessage());
        } catch (CatsExecutionCancelledException _) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            handleTemplateIoFailure(e);
        } catch (CommandLine.ParameterException e) {
            parameterError = true;
            exitCode = CatsExitCode.USAGE;
            throw e;
        } catch (RuntimeException e) {
            handleTemplateRuntimeFailure(e);
        } finally {
            restoreResponseStatusField(previousResponseStatusField);
            finalizeCancellationState();
            finishTemplateSession(sessionStarted, fuzzingPath, fuzzerStarted, parameterError);
        }
    }

    private String applyResponseStatusFieldOverride() {
        if (processingArguments == null) {
            return null;
        }
        String previous = processingArguments.getResponseStatusField();
        if (responseStatusField != null) {
            processingArguments.setResponseStatusField(responseStatusField);
        }
        return previous;
    }

    private void restoreResponseStatusField(String previous) {
        if (processingArguments != null && responseStatusField != null) {
            processingArguments.setResponseStatusField(previous);
        }
    }

    private void startExecutionStopController() {
        if (executionStopController != null) {
            executionStopController.startSession();
        }
    }

    private void handleTemplateIoFailure(IOException e) {
        if (!ExecutionCancellation.isRequested()) {
            executionStatisticsListener.markFailed(e.toString());
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.debug("Exception while fuzzing given data!", e);
            logger.error("Something went wrong while fuzzing. The data file does not exist or is not reachable: {}. Error message: {}", data, e.getMessage());
        }
    }

    private void handleTemplateRuntimeFailure(RuntimeException e) {
        if (!ExecutionCancellation.isRequested()) {
            executionStatisticsListener.markFailed(e.toString());
            exitCode = CatsExitCode.RUNTIME_ERROR;
            throw e;
        }
    }

    private void finalizeCancellationState() {
        if (ExecutionCancellation.finish()) {
            executionStatisticsListener.markCancelled("Execution cancelled by user");
            exitCode = CatsExitCode.CANCELLED;
        }
    }

    private FuzzingData buildFuzzingData() throws IOException {
        String payload = this.loadPayload();
        logger.debug("Resolved payload: {}", payload);
        return FuzzingData.builder().path(url)
                .contractPath(url)
                .processedPayload(payload)
                .method(httpMethod)
                .headers(this.getHeaders())
                .targetFields(getFieldsToFuzz(payload, url))
                .build();
    }

    private void finishTemplateSession(boolean sessionStarted, String fuzzingPath, boolean fuzzerStarted, boolean parameterError) {
        if (executionStopController != null) {
            executionStopController.finishSession();
        }
        if (sessionStarted) {
            completeLifecycle(fuzzingPath, fuzzerStarted, parameterError);
        }
        if (reportingArguments.isQuiet() || reportingArguments.isJsonOutput()) {
            reportingArguments.restoreLogDataAfterSuppression();
        }
    }

    private void init() {
        CatsRandom.initRandom(seed);
        if (filesArguments != null && correlationsFile != null) {
            filesArguments.setCorrelationsFile(correlationsFile);
        }
        reportingArguments.processLogData();
        authArguments.getEnvironmentVariables();
        logger.config("Environment file: {}", authArguments.getEnvironmentFileStatus());
        if (qualityGateArguments != null) {
            logger.config("Quality gate: {}", AnsiUtils.bold(qualityGateArguments.getQualityGateDescription()));
        }
        ConsoleUtils.initTerminalWidth(spec);
        validateRequiredFields();
        testCaseListener.renderFuzzingHeader();
        initCatsGlobalContext();
    }

    private void printCompactBanner(FuzzingData fuzzingData) {
        if (reportingArguments.isConsoleOutputSuppressed() || reportingArguments.isShowFullConfig()) {
            return;
        }
        String sep = ConsoleUtils.dotSeparator();
        String version = Optional.ofNullable(appVersion).filter(v -> !v.isBlank()).map(v -> " " + AnsiUtils.dim(v)).orElse("");
        int fieldCount = fuzzingData.getTargetFields().size();
        String fieldsLabel = fieldCount == 1 ? "1 target field" : fieldCount + " target fields";
        String mode = random ? sep + "random" : "";
        ConsoleUtils.renderLine("%s%s%s%s %s".formatted(ConsoleStyleUtils.brand("CATS"), version, sep, ConsoleStyleUtils.httpMethod(String.valueOf(httpMethod)), url));
        ConsoleUtils.renderLine("template%s%s%s%s%s".formatted(sep, fieldsLabel, sep, AnsiUtils.dim("seed " + CatsRandom.getStoredSeed()), mode));
    }

    private void initCatsGlobalContext() {
        CatsConfiguration catsConfiguration = new CatsConfiguration(appVersion, "template", url, List.of(httpMethod), 1, 1, 1, 1,
                "full", apiArguments.getMaxRequestsPerMinute(), apiArguments.getMaxRateLimitRetries(),
                apiArguments.getMaxRetryAfterInSec(), apiArguments.getEffectiveMaxRedirects());
        catsGlobalContext.init(new OpenAPI().components(new Components()), List.of(), new Properties(), catsConfiguration, Set.of(), Set.of());
    }

    private Set<String> getFieldsToFuzz(String payload, String url) {
        String fuzzKeyword = this.getFuzzKeyword(payload, url);

        if (targetFields == null || targetFields.isEmpty()) {
            if (StringUtils.isEmpty(fuzzKeyword) && !HttpMethod.requiresBody(httpMethod)) {
                throw new CommandLine.ParameterException(spec.commandLine(), "You must provide either --targetFields or the FUZZ keyword");
            }
            if (StringUtils.isEmpty(fuzzKeyword)) {
                return new HashSet<>(JsonUtils.getAllFieldsOf(payload));
            }
            //When FUZZ keyword is supplied, set simple replace to true in order to do a simple replace(FUZZ, fuzzValue)
            userArguments.setNameReplace(true);
            return Set.of(fuzzKeyword);
        }
        return targetFields;
    }

    private String getFuzzKeyword(String payload, String url) {
        if (url.contains(FUZZ) || payload.contains(FUZZ)) {
            return FUZZ;
        }
        return "";
    }

    void completeLifecycle(String path, boolean fuzzerStarted) {
        completeLifecycle(path, fuzzerStarted, false);
    }

    private void completeLifecycle(String path, boolean fuzzerStarted, boolean parameterError) {
        try {
            reportingArguments.enableAdditionalLoggingIfSummary();
            if (fuzzerStarted) {
                testCaseListener.afterFuzz(path);
            }
        } catch (RuntimeException e) {
            executionStatisticsListener.markFailed("Fuzzer finalization failed: " + e.getMessage());
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.debug("Template fuzzer finalization failed", e);
        }

        ExecutionSummary executionSummary = null;
        try {
            executionSummary = testCaseListener.endSession();
            updateFinalExitCode(executionSummary, parameterError);
        } catch (RuntimeException e) {
            executionStatisticsListener.markFailed("Session finalization failed: " + e.getMessage());
            exitCode = CatsExitCode.RUNTIME_ERROR;
            logger.debug("Template session finalization failed", e);
        }
        emitJsonSummaryIfRequested(executionSummary, parameterError);
    }

    private void updateFinalExitCode(ExecutionSummary executionSummary, boolean parameterError) {
        if (exitCode != CatsExitCode.CANCELLED && testCaseListener.isBaselineUsageError()) {
            exitCode = CatsExitCode.USAGE;
        } else if (!parameterError && exitCode != CatsExitCode.USAGE && executionSummary != null
                && executionSummary.outcome() != null && executionSummary.outcome().status() == RunOutcome.Status.FAILED) {
            exitCode = CatsExitCode.RUNTIME_ERROR;
        }
    }

    private void emitJsonSummaryIfRequested(ExecutionSummary executionSummary, boolean parameterError) {
        if (parameterError || !reportingArguments.isJsonOutput()) {
            return;
        }
        CatsRunJsonOutput jsonOutput = CatsRunJsonOutput.from(
                        getExitCode(), executionSummary, testCaseListener.getReportingPath(), testCaseListener.getLastProblems())
                .withBaselineComparison(testCaseListener.getLastBaselineComparison());
        PrettyLoggerFactory.getConsoleLogger().noFormat(jsonOutput.toJson());
    }

    @Override
    public int getExitCode() {
        if (exitCode > 0) {
            return exitCode;
        }
        if (qualityGateArguments != null && executionStatisticsListener != null
                && qualityGateArguments.shouldFailBuild(
                executionStatisticsListener.getErrors(), executionStatisticsListener.getWarns())) {
            logger.debug("Build failed due to quality gate: {}", qualityGateArguments.getQualityGateDescription());
            return CatsExitCode.FINDINGS;
        }
        return CatsExitCode.OK;
    }

    private void beforeFuzz(String path, String method) throws IOException {
        testCaseListener.initReportingPath();
        testCaseListener.beforeFuzz(templateFuzzer.getClass(), path, method);
    }

    private Set<CatsHeader> getHeaders() throws IOException {
        Map<String, String> mergedHeaders = new java.util.LinkedHashMap<>(headers);
        if (filesArguments != null && headersFile != null) {
            filesArguments.setHeadersFile(headersFile);
            filesArguments.loadHeaders();
            FilesArguments.resolveHeaders(filesArguments, url, httpMethod)
                    .forEach((k, v) -> mergedHeaders.put(k, String.valueOf(v)));
        }
        return mergedHeaders.entrySet()
                .stream()
                .map(entry -> CatsHeader.builder()
                        .name(entry.getKey().trim())
                        .value(DynamicValueResolver.resolve(entry.getValue().trim(), authArguments.getDynamicVariablesContext()))
                        .build())
                .collect(Collectors.toSet());
    }

    private void validateRequiredFields() throws CommandLine.ParameterException {
        apiArguments.validateResponseLimits(spec);
        if (HttpMethod.requiresBody(httpMethod) && data == null) {
            throw new CommandLine.ParameterException(spec.commandLine(), "Missing required option --data=<data>");
        }
        if (!matchArguments.isAnyMatchArgumentSupplied() && !ignoreArguments.isAnyIgnoreArgumentSupplied()) {
            throw new CommandLine.ParameterException(spec.commandLine(), "At least one --matchXXX or --ignoreXXX argument is required");
        }
        if (random && !stopArguments.isAnyStopConditionProvided()) {
            throw new CommandLine.ParameterException(spec.commandLine(), "When running in continuous fuzzing mode, at least one --stopXXX argument must be provided");
        }
    }

    private String loadPayload() throws IOException {
        if (data != null && data.startsWith("@")) {
            logger.debug("Resolving from file: {}", data);
            return Files.readString(Paths.get(data.substring(1)));
        } else if (data != null) {
            return data;
        }
        return "{}";
    }
}
