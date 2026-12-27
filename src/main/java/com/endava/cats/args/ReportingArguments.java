package com.endava.cats.args;

import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.SensitiveDataPolicy;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.logging.PrettyLevel;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import org.fusesource.jansi.Ansi;
import picocli.CommandLine;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Holds all arguments relate to how CATS handles output.
 */
@Singleton
@Getter
public class ReportingArguments {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ReportingArguments.class);
    @CommandLine.Option(names = {"-l", "--log"},
            description = "Sets custom log level of a given package(s). This can be a comma separated list of @|bold,underline package:level|@ pairs or a global log level. This is intended more for debugging purposes", split = ",")
    private List<String> logData;

    @CommandLine.Option(names = {"-g", "--skipLog"},
            description = "A list of log levels to skip. For example, only @|bold,underline note|@ and @|bold,underline info|@ levels can be skipped, but the rest remain. By default it skips @|bold,underline note, skip|@ levels which are used to enable more detailed traceability" +
                    " If supplied, this will override the --onlyLog argument", split = ",")
    private List<String> skipLogs;

    @CommandLine.Option(names = {"-O", "--onlyLog"},
            description = "A list of log levels to include. For example, only @|bold,underline fav|@ and @|bold,underline warning|@ levels can be included, while the rest are left out", split = ",")
    private List<String> onlyLog;

    @CommandLine.Option(names = {"-v", "--verbose"},
            description = "Increase console output verbosity. Repeat for more detail: @|bold -v|@ full configuration, per-path summary, top fuzzers, and unresolved parameters, @|bold -vv|@ per-test execution log, @|bold -vvv|@ full debug trace (all internal logs and stacktraces)")
    private boolean[] verbose = new boolean[0];

    @CommandLine.Option(names = {"--printExecutionStatistics"},
            description = "Print a summary of execution times for each endpoint and HTTP method. By default this will print a summary for each endpoint: max, min and average. Detailed reports can be enabled using @|bold --printDetailedExecutionStatistics|@")
    private boolean printExecutionStatistics;

    @CommandLine.Option(names = {"--printDetailedExecutionStatistics"},
            description = "Print detailed execution statistics with execution times for each request")
    private boolean printDetailedExecutionStatistics;

    @CommandLine.Option(names = {"--timestampReports"},
            description = "Output the report inside the @|bold cats-report|@ folder in a sub-folder with the current timestamp")
    private boolean timestampReports;

    @CommandLine.Option(names = {"--reportFormat"},
            description = "A comma-separated list of formats for the CATS report (supports multiple formats in the same run, e.g. @|bold HTML_JS,SARIF|@). Default: @|bold,underline ${DEFAULT-VALUE}|@. Available formats: @|bold HTML_JS|@, @|bold HTML_ONLY|@, @|bold JUNIT|@, @|bold WFC_REPORT|@, @|bold SARIF|@, @|bold HAR|@. Both HTML formats include the problems view.", split = ",")
    private List<ReportFormat> reportFormat = List.of(ReportFormat.HTML_JS);

    @CommandLine.Option(names = {"-o", "--output"},
            description = "The output folder of the CATS report. Default: @|bold,underline cats-report|@ in the current directory")
    private String outputReportFolder = "cats-report";

    @CommandLine.Option(names = {"--maxHtmlPerProblem"}, defaultValue = "0",
            description = "Maximum number of HTML test pages written for each combination of operation, result and result reason. Use it to reduce the report size for large contracts. " +
                    "All @|bold TestN.json|@ files are still written, so replay and triage are not affected; tests without a page link to their JSON file (@|bold cats lint|@ does not write JSON files unless HAR or WFC_REPORT is selected). Failing unmodified requests referenced by other tests always keep their page. @|bold 0|@ means no limit. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int maxHtmlPerProblem;

    @CommandLine.Option(names = {"--summaryOnly"},
            description = "Write only summary report files (e.g. index.html, cats-summary-report.json, junit.xml, cats-report.sarif) and skip per-test TestN.html and TestN.json files. Useful for fast CI linting or large contracts (HAR and WFC_REPORT are built from TestN.json, so they still write those files)")
    private boolean summaryOnly;

    @CommandLine.Option(names = {"-j", "--json"},
            description = "Output structured execution results to stdout in JSON format and suppress human console progress")
    private boolean jsonOutput;

    @CommandLine.Option(names = {"-q", "--quiet"},
            description = "Suppress non-essential console progress, configuration, and summary output")
    private boolean quiet;

    @CommandLine.Option(names = {"--tui"},
            description = "Run fuzzing in an interactive terminal interface")
    private boolean tui;

    @CommandLine.Option(names = {"--tuiMaxResults"}, defaultValue = "10000",
            description = "Maximum number of recent test details retained by the terminal interface. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int tuiMaxResults = 10_000;

    @CommandLine.Option(names = {"--checkUpdate"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "If true, it checks if there is a CATS update available and prints the release notes along with the download link. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean checkUpdate;

    @Setter
    @CommandLine.Option(names = {"--color"}, negatable = true, fallbackValue = "true",
            description = "If true, it enables coloured console output. Respects NO_COLOR, FORCE_COLOR, and TTY detection. Default: @|bold,underline true|@")
    private boolean color = true;

    @CommandLine.Option(names = {"--maxResponseTimeInMs"},
            description = "Sets a response time limit in milliseconds. If responses take longer than the provided value, they will get marked as @|bold error|@ with reason @|underline Response time exceeds max|@." +
                    " The response time limit check is triggered only if the test case is considered successful i.e. response matches Fuzzer expectations")
    private int maxResponseTime;

    @CommandLine.Option(names = {"--mask"},
            description = "A list of headers, query parameters, or request/response body fields to mask when logging into console or in report files. " +
                    "Supports leaf names (@|bold password|@) and nested dot paths (@|bold credentials.clientSecret|@). " +
                    "Request values are replaced with @|underline $$name|@ so test cases can be replayed with environment variables; response values are replaced with @|underline [REDACTED]|@", split = ",")
    private Set<String> mask;

    @CommandLine.Option(names = {"--maskHeaders"},
            description = "A list of HTTP headers to mask when logging into console or in report files. Headers will be replaced with @|underline $$headerName|@ so that test cases can be replayed with environment variables", split = ",")
    private Set<String> maskHeaders;

    @CommandLine.Option(names = {"--maskFields"},
            description = "A list of request/response body fields to mask when logging into console or in report files (does not mask HTTP headers). " +
                    "Supports leaf names (@|bold password|@) and nested dot paths (@|bold credentials.clientSecret|@). " +
                    "Request values are replaced with @|underline $$name|@ so test cases can be replayed with environment variables; response values are replaced with @|underline [REDACTED]|@", split = ",")
    private Set<String> maskFields;

    @CommandLine.Option(names = {"--showSecrets"},
            description = "Disable automatic masking of sensitive headers, query parameters, and reference data fields")
    private boolean showSecrets;

    private static final int VERBOSITY_COMPACT = 0;
    private static final int VERBOSITY_CONFIG_AND_PATHS = 1;
    private static final int VERBOSITY_DETAILED = 2;
    private static final int VERBOSITY_DEBUG = 3;
    private static final Set<PrettyLevel> LEVEL_2_OMITTED_LEVELS = Set.of(
            PrettyLevel.DEBUG, PrettyLevel.TRACE, PrettyLevel.NOTE, PrettyLevel.SKIP);

    private static final int MIN_RUNTIME_SECRET_LENGTH = 6;
    private static final int MAX_RUNTIME_SECRET_LENGTH = 512;
    private static final int MAX_RUNTIME_SECRET_VALUES = 256;
    private static final Set<String> TRIVIAL_NON_SECRETS = Set.of("true", "false", "null", "undefined", "error");

    private final Set<String> runtimeSensitiveHeaders = new HashSet<>();
    private final Set<String> runtimeSensitiveQueryParams = new HashSet<>();
    private final Map<SensitiveFieldKey, RuntimeSensitiveField> runtimeSensitiveFields = new LinkedHashMap<>();
    private final Set<String> runtimeSensitiveValues = new LinkedHashSet<>();
    private final Set<String> replayEnvironmentVariables = new HashSet<>();

    private record SensitiveFieldKey(String fieldPath, String rawTemplate) {
    }

    /**
     * Tracks a request/response body field populated from an environment variable placeholder ({@code $$VAR}).
     *
     * @param fieldPath    the normalized field path
     * @param variableName the primary environment variable name
     * @param secretValue  the resolved secret value
     * @param rawTemplate  the original template containing one or more {@code $$VAR} placeholders
     */
    public record RuntimeSensitiveField(String fieldPath, String variableName, String secretValue, String rawTemplate) {
        public RuntimeSensitiveField(String fieldPath, String variableName, String secretValue) {
            this(fieldPath, variableName, secretValue, SensitiveDataPolicy.placeholder(variableName));
        }
    }

    @CommandLine.Option(names = {"--printProgress"},
            description = "If set to true, it will print any URLs matching the given match arguments.  Default: @|bold,underline ${DEFAULT-VALUE}|@")
    boolean printProgress;

    private List<String> getLogData() {
        return Optional.ofNullable(logData).orElse(Collections.emptyList());
    }

    /**
     * Return the give log list as PrettyLogger levels.
     *
     * @param logsAsString the list of logs
     * @return a list of PrettyLogger levels
     */
    public static List<PrettyLevel> getAsPrettyLevelList(List<String> logsAsString) {
        return Optional.ofNullable(logsAsString).orElse(Collections.emptyList())
                .stream()
                .filter(entry -> Arrays.stream(PrettyLevel.values())
                        .map(PrettyLevel::name)
                        .anyMatch(level -> level.equalsIgnoreCase(entry)))
                .map(String::toUpperCase)
                .map(PrettyLevel::valueOf)
                .toList();
    }


    /**
     * Returns whether human-oriented console progress, banners, and summaries should be suppressed.
     *
     * @return {@code true} when running in TUI, quiet, or JSON output mode
     */
    public boolean isConsoleOutputSuppressed() {
        return tui || quiet || jsonOutput;
    }

    /**
     * Returns the effective console verbosity level in {@code [0..3]}:
     * {@code 0} (default compact), {@code 1} ({@code -v}), {@code 2} ({@code -vv}), {@code 3} ({@code -vvv}).
     *
     * @return verbosity level between 0 and 3
     */
    public int getVerbosityLevel() {
        if (verbose == null) {
            return VERBOSITY_COMPACT;
        }
        int count = 0;
        for (boolean flag : verbose) {
            if (flag) {
                count++;
            }
        }
        return Math.min(count, VERBOSITY_DEBUG);
    }

    /**
     * Returns whether full startup configuration should be printed ({@code -v} and above).
     *
     * @return {@code true} when verbosity is at least {@code -v} and console output is not suppressed
     */
    public boolean isShowFullConfig() {
        return !isConsoleOutputSuppressed() && getVerbosityLevel() >= VERBOSITY_CONFIG_AND_PATHS;
    }

    /**
     * Returns whether the final per-path summary rows should be printed at the end of a summary run ({@code -v}).
     *
     * @return {@code true} when verbosity is {@code -v} and console output is not suppressed
     */
    public boolean isPrintPerPathSummary() {
        return !isConsoleOutputSuppressed() && getVerbosityLevel() == VERBOSITY_CONFIG_AND_PATHS;
    }

    /**
     * Returns whether full diagnostic debug mode is active ({@code -vvv}).
     *
     * @return {@code true} when verbosity is at least {@code -vvv}
     */
    public boolean isDebug() {
        return getVerbosityLevel() >= VERBOSITY_DEBUG;
    }

    /**
     * Processes log data based on the configured {@code -v} verbosity level and suppression flags.
     */
    public void processLogData() {
        applyConfiguredColor();
        if (tui) {
            PrettyLogger.disableLevels(PrettyLevel.values());
            return;
        }
        if (quiet || jsonOutput) {
            PrettyLogger.enableLevels(PrettyLevel.FATAL);
            return;
        }
        applyVerbosityLevels();
    }

    private void applyConfiguredColor() {
        if (color) {
            PrettyLogger.enableColors();
            Ansi.setEnabled(true);
        } else {
            PrettyLogger.disableColors();
            Ansi.setEnabled(false);
        }
    }

    /**
     * Restores the logging configuration after the terminal interface releases the console.
     * This matters when CATS is embedded and more than one command is executed in the same JVM.
     */
    public void restoreLogDataAfterTui() {
        restoreLogDataAfterSuppression();
    }

    /**
     * Restores logging levels configured for the active verbosity after a quiet, JSON, or TUI session.
     */
    public void restoreLogDataAfterSuppression() {
        applyVerbosityLevels();
    }

    private void applyVerbosityLevels() {
        applyPackageLogLevels();
        switch (getVerbosityLevel()) {
            case VERBOSITY_COMPACT -> PrettyLogger.enableLevels(PrettyLevel.NONE, PrettyLevel.FATAL);
            case VERBOSITY_CONFIG_AND_PATHS -> PrettyLogger.enableLevels(PrettyLevel.CONFIG, PrettyLevel.NONE, PrettyLevel.FATAL);
            case VERBOSITY_DETAILED -> prepareDetailedLogging(false);
            default -> prepareDetailedLogging(true);
        }
    }

    private void applyPackageLogLevels() {
        CatsUtil.setCatsLogLevel(isDebug() ? "ALL" : "INFO");
        for (String logLine : this.getLogData()) {
            if (logLine == null || logLine.isBlank()) {
                continue;
            }
            String[] log = logLine.strip().trim().split(":", -1);
            String pkg = log.length == 1 ? "com.endava.cats" : log[0];
            String level = log[log.length == 1 ? 0 : 1];
            CatsUtil.setLogLevel(pkg, level);
        }
    }

    private void prepareDetailedLogging(boolean includeDebugLevels) {
        if (this.onlyLog != null && !this.onlyLog.isEmpty()) {
            PrettyLogger.enableLevels(getAsPrettyLevelList(this.onlyLog).toArray(new PrettyLevel[0]));
        } else if (includeDebugLevels) {
            PrettyLogger.enableLevels(PrettyLevel.values());
        } else {
            PrettyLevel[] detailedLevels = Arrays.stream(PrettyLevel.values())
                    .filter(level -> !LEVEL_2_OMITTED_LEVELS.contains(level))
                    .toArray(PrettyLevel[]::new);
            PrettyLogger.enableLevels(detailedLevels);
        }
        PrettyLogger.disableLevels(getAsPrettyLevelList(this.skipLogs).toArray(new PrettyLevel[0]));
    }

    /**
     * Enables additional logging typically needed to log statistical data after fuzzing is performed.
     */
    public void enableAdditionalLoggingIfSummary() {
        if (!isConsoleOutputSuppressed() && this.isSummaryInConsole()) {
            PrettyLogger.enableLevels(PrettyLevel.STAR, PrettyLevel.COMPLETE, PrettyLevel.NONE, PrettyLevel.INFO, PrettyLevel.TIMER, PrettyLevel.FATAL);
        }
    }


    /**
     * Returns the maskedHeaders list or an empty collection if maskedHeaders is null;
     *
     * @return the masked headers list
     */
    public Set<String> getMaskedHeaders() {
        Set<String> result = new HashSet<>(getExplicitHeaderMasks());
        if (!showSecrets) {
            result.addAll(runtimeSensitiveHeaders);
        }
        return Set.copyOf(result);
    }

    public Set<String> getExplicitHeaderMasks() {
        Set<String> result = new HashSet<>();
        addTrimmed(result, mask);
        addTrimmed(result, maskHeaders);
        return Set.copyOf(result);
    }

    public Set<String> getExplicitQueryMasks() {
        Set<String> result = new HashSet<>();
        addTrimmed(result, mask);
        return Set.copyOf(result);
    }

    public Set<String> getExplicitFieldMasks() {
        Set<String> result = new HashSet<>();
        addTrimmed(result, mask);
        addTrimmed(result, maskFields);
        return Set.copyOf(result);
    }

    private static void addTrimmed(Set<String> target, Set<String> source) {
        Optional.ofNullable(source).orElse(Collections.emptySet()).stream()
                .filter(entry -> entry != null && !entry.isBlank())
                .map(String::trim)
                .forEach(target::add);
    }

    public boolean shouldMaskHeader(String header) {
        boolean runtimeSensitive = !showSecrets && runtimeSensitiveHeaders.stream()
                .anyMatch(runtimeHeader -> runtimeHeader.equalsIgnoreCase(header));
        return runtimeSensitive || SensitiveDataPolicy.isSensitiveHeader(header, getExplicitHeaderMasks(), showSecrets);
    }

    public boolean shouldMaskQueryParam(String queryParam) {
        boolean explicitlyMasked = SensitiveDataPolicy.isExplicitlyConfigured(queryParam, getExplicitQueryMasks());
        return explicitlyMasked || (!showSecrets && SensitiveDataPolicy.isSensitiveQueryParam(queryParam, runtimeSensitiveQueryParams, false));
    }

    public void registerSensitiveHeaders(Set<String> headers) {
        runtimeSensitiveHeaders.addAll(Optional.ofNullable(headers).orElseGet(Set::of));
    }

    public Set<String> getRuntimeSensitiveHeaders() {
        return Set.copyOf(runtimeSensitiveHeaders);
    }

    public void registerSensitiveQueryParams(Set<String> queryParams) {
        runtimeSensitiveQueryParams.addAll(Optional.ofNullable(queryParams).orElseGet(Set::of));
    }

    public Set<String> getRuntimeSensitiveQueryParams() {
        return Set.copyOf(runtimeSensitiveQueryParams);
    }

    public void registerSensitiveValue(String secretValue) {
        if (runtimeSensitiveValues.size() >= MAX_RUNTIME_SECRET_VALUES || !isTrackableSecretValue(secretValue)) {
            return;
        }
        runtimeSensitiveValues.add(secretValue);
    }

    private static boolean isTrackableSecretValue(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        int len = value.length();
        if (len < MIN_RUNTIME_SECRET_LENGTH || len > MAX_RUNTIME_SECRET_LENGTH) {
            return false;
        }
        if (SensitiveDataPolicy.REDACTED.equals(value) || SensitiveDataPolicy.ENV_VAR_PATTERN.matcher(value).find()) {
            return false;
        }
        String trimmedLower = value.trim().toLowerCase(Locale.ROOT);
        if (TRIVIAL_NON_SECRETS.contains(trimmedLower)) {
            return false;
        }
        return value.chars().distinct().count() > 1;
    }

    public Set<String> getRuntimeSensitiveValues() {
        return Set.copyOf(runtimeSensitiveValues);
    }

    public void registerSensitiveField(String fieldPath, String variableName, String secretValue) {
        registerSensitiveField(fieldPath, variableName, secretValue, SensitiveDataPolicy.placeholder(variableName));
    }

    public void registerSensitiveField(String fieldPath, String variableName, String secretValue, String rawTemplate) {
        if (fieldPath == null || fieldPath.isBlank() || variableName == null || variableName.isBlank()
                || secretValue == null || secretValue.isBlank()) {
            return;
        }
        String normalized = SensitiveDataPolicy.normalizeFieldPath(fieldPath);
        if (normalized.isEmpty()) {
            return;
        }
        String template = (rawTemplate == null || rawTemplate.isBlank())
                ? SensitiveDataPolicy.placeholder(variableName) : rawTemplate;
        runtimeSensitiveFields.put(new SensitiveFieldKey(normalized, template),
                new RuntimeSensitiveField(normalized, variableName, secretValue, template));
    }

    public List<RuntimeSensitiveField> getRuntimeSensitiveFields() {
        return List.copyOf(runtimeSensitiveFields.values());
    }

    public void registerReplayEnvironmentVariable(String variable) {
        replayEnvironmentVariables.add(variable);
    }

    public Set<String> getReplayEnvironmentVariables() {
        return Set.copyOf(replayEnvironmentVariables);
    }

    public void resetSensitiveData() {
        runtimeSensitiveHeaders.clear();
        runtimeSensitiveQueryParams.clear();
        runtimeSensitiveFields.clear();
        runtimeSensitiveValues.clear();
        replayEnvironmentVariables.clear();
    }

    /**
     * Checks whether compact wave/live summary output is active in the console (default or {@code -v}).
     *
     * @return {@code true} when verbosity is below {@code -vv} and console output is not suppressed
     */
    public boolean isSummaryInConsole() {
        return !isConsoleOutputSuppressed() && getVerbosityLevel() < VERBOSITY_DETAILED;
    }

    /**
     * Enumerates different formats for generating reports.
     */
    public enum ReportFormat {

        /**
         * Generates a report in HTML format without JavaScript.
         */
        HTML_ONLY,
        /**
         * Generates a report in HTML format with JavaScript support.
         */
        HTML_JS,
        /**
         * Generates a report in JUnit format.
         */
        JUNIT,
        /**
         * Generates a standardized Web Fuzzing Commons (WFC) JSON report ({@code report.json}) with WFC Faults classification.
         */
        WFC_REPORT,
        /**
         * Generates an OASIS SARIF 2.1.0 report ({@code cats-report.sarif}) suitable for GitHub Code Scanning and CI pipelines.
         */
        SARIF,
        /**
         * Generates an HTTP Archive (HAR 1.2) file ({@code cats-report.har}) recording executed HTTP exchanges.
         */
        HAR
    }

}
