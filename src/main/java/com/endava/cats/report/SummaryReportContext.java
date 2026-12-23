package com.endava.cats.report;

import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.args.StopArguments;
import com.endava.cats.model.CatsConfiguration;
import com.endava.cats.model.CatsTestCaseSummary;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ExecutionSummary;
import com.endava.cats.model.ProcessingError;
import com.endava.cats.model.RunOutcome;
import lombok.Builder;
import lombok.Getter;
import org.apache.commons.lang3.StringUtils;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Typed data exposed to all summary report templates. */
@Builder
@Getter
public final class SummaryReportContext {
    private final String warnings;
    private final String success;
    private final String errors;
    private final String errorsJunit;
    private final String failuresJunit;
    private final String warningsJunit;
    private final String testsJunit;
    private final String versionJunit;
    private final String testsReported;
    private final String reportedResults;
    private final String totalTestsExecuted;
    private final String skippedFromReporting;
    private final boolean hasSkippedFromReporting;
    private final String omittedHtmlPages;
    private final String authErrors;
    private final String ioErrors;
    private final String timestamp;
    private final String timestampIso;
    private final List<CatsTestCaseSummary> testCases;
    private final Supplier<List<CatsTestReport.JunitTestSuite>> junitTestSuites;
    private final String execution;
    private final long time;
    private final String version;
    private final boolean javascript;
    private final String os;
    private final String averageResponseTime;
    private final String runStatus;
    private final String runStatusDetails;
    private final String runStatusResult;
    private final String qualityGateStatus;
    private final String qualityGateResult;
    private final String qualityGateDescription;
    private final long randomSeed;
    private final String resourceReuseStatus;
    private final String redirectPolicy;
    private final List<StopLimit> stopLimits;
    private final boolean hasStopLimits;
    private final List<ProcessingErrorEntry> processingErrors;
    private final boolean hasProcessingErrors;
    private final double warnPercentage;
    private final double errorPercentage;
    private final double successPercentage;
    private final String contractName;
    private final String baseUrl;
    private final List<String> httpMethods;
    private final int fuzzers;
    private final long totalFuzzers;
    private final int paths;
    private final int totalPaths;
    private final String profile;
    private final ProblemPage problemPage;
    private final List<ResponseCodeEntry> responseCodeDistribution;
    private final boolean hasResponseCodes;
    private final List<FailingPathEntry> topFailingPaths;
    private final boolean hasFailingPaths;
    private final String throttlingSummary;
    private final boolean hasThrottledRequests;
    private final String rateLimitedOperationsHint;
    private final boolean hasRateLimitedOperations;
    private final List<VolatileFieldEntry> volatileFields;
    private final boolean hasVolatileFields;

    /**
     * Returns compact data used only by the HTML_JS tests table.
     *
     * @return compact data used only by the HTML_JS tests table
     */
    public Iterable<String> getTestRowsJson() {
        return SummaryTableData.of(problemPage);
    }

    /**
     * Builds the suites only for the JUnit report, as they duplicate every test.
     *
     * @return the tests grouped by fuzzer
     */
    public List<CatsTestReport.JunitTestSuite> getTestSuites() {
        return junitTestSuites.get();
    }

    /**
     * Returns whether initial chart animation can run without competing with a large tests table.
     *
     * @return whether initial chart animation can run without competing with a large tests table
     */
    public boolean isAnimateCharts() {
        return testCases == null || testCases.size() < 1000;
    }

    /**
     * Creates the view consumed by the HTML and JUnit summary templates.
     *
     * @param report JSON-compatible report model
     * @param executionSummary authoritative execution snapshot
     * @param configuration effective run configuration, if available
     * @param javascript whether the selected report uses JavaScript
     * @param osDetails operating-system description
     * @param averageResponseTime average response time in milliseconds
     * @return typed template context
     */
    public static SummaryReportContext create(CatsTestReport report, ExecutionSummary executionSummary,
                                              CatsConfiguration configuration, boolean javascript,
                                              String osDetails, double averageResponseTime) {
        return create(report, executionSummary, configuration, javascript, osDetails, averageResponseTime, List.of());
    }

    /**
     * Creates the view consumed by the HTML and JUnit summary templates, including learned volatile fields.
     *
     * @param report              JSON-compatible report model
     * @param executionSummary    authoritative execution snapshot
     * @param configuration       effective run configuration, if available
     * @param javascript          whether the selected report uses JavaScript
     * @param osDetails           operating-system description
     * @param averageResponseTime average response time in milliseconds
     * @param volatileFields      volatile fields detected during the run
     * @return typed template context
     */
    public static SummaryReportContext create(CatsTestReport report, ExecutionSummary executionSummary,
                                              CatsConfiguration configuration, boolean javascript,
                                              String osDetails, double averageResponseTime,
                                              List<VolatileFieldEntry> volatileFields) {
        List<StopLimit> stopLimits = stopLimits(report);
        List<ProcessingErrorEntry> processingErrors = report.getProcessingErrors().stream()
                .map(SummaryReportContext::processingError)
                .toList();
        List<VolatileFieldEntry> resolvedVolatileFields = resolveVolatileFields(report, volatileFields);
        List<ResponseCodeEntry> responseCodes = responseCodes(reportedResponseCodes(report, executionSummary));
        List<FailingPathEntry> failingPaths = executionSummary.topFailingPaths().entrySet().stream()
                .map(entry -> new FailingPathEntry(entry.getKey(), entry.getValue()))
                .toList();

        SummaryReportContextBuilder builder = builder()
                .warnings(formatLargeNumber(report.getWarnings()))
                .success(formatLargeNumber(report.getSuccess()))
                .errors(formatLargeNumber(report.getErrors()))
                .errorsJunit(String.valueOf(report.getErrorsJunit()))
                .failuresJunit(String.valueOf(report.getFailuresJunit()))
                .warningsJunit(String.valueOf(report.getWarningsJunit()))
                .testsJunit(String.valueOf(report.getTestsJunit()))
                .versionJunit(CatsTestReport.sanitizeXml10(report.getCatsVersion()))
                .testsReported(formatLargeNumber(report.getReportedResults()))
                .reportedResults(formatLargeNumber(report.getReportedResults()))
                .totalTestsExecuted(formatLargeNumber(
                        report.getTotalTestsExecuted() > 0 ? report.getTotalTestsExecuted() : report.getReportedResults() + report.getSkippedFromReporting()))
                .skippedFromReporting(formatLargeNumber(report.getSkippedFromReporting()))
                .hasSkippedFromReporting(report.getSkippedFromReporting() > 0)
                .omittedHtmlPages(omittedHtmlPages(report))
                .authErrors(formatLargeNumber(report.getAuthErrors()))
                .ioErrors(formatLargeNumber(report.getIoErrors()))
                .timestamp(report.getTimestamp())
                .timestampIso(resolveIsoTimestamp(report.getTimestamp()))
                .testCases(report.getTestCases())
                .junitTestSuites(report::getTestSuites)
                .execution(Duration.ofSeconds(report.getExecutionTime()).toString().toLowerCase(Locale.ROOT).substring(2))
                .time(report.getExecutionTime())
                .version(report.getCatsVersion())
                .javascript(javascript)
                .os(osDetails)
                .averageResponseTime(new DecimalFormat("#0.0").format(averageResponseTime))
                .runStatus(formatRunStatus(report.getRunStatus()))
                .runStatusDetails(report.getRunStatusDetails())
                .runStatusResult(runStatusResult(executionSummary.outcome().status()))
                .qualityGateStatus(qualityGateStatus(report, executionSummary))
                .qualityGateResult(qualityGateResult(report, executionSummary))
                .qualityGateDescription(report.getQualityGateDescription())
                .randomSeed(report.getRandomSeed())
                .resourceReuseStatus(report.isSuccessfulResourceReuseEnabled() ? "Enabled" : "Disabled")
                .stopLimits(stopLimits)
                .hasStopLimits(!stopLimits.isEmpty())
                .processingErrors(processingErrors)
                .hasProcessingErrors(!processingErrors.isEmpty())
                .warnPercentage(percentage(report.getWarnings(), report.getReportedResults()))
                .errorPercentage(percentage(report.getErrors(), report.getReportedResults()))
                .successPercentage(percentage(report.getSuccess(), report.getReportedResults()))
                .problemPage(ProblemPage.of(report.getProblems(), report.getTestCases(), javascript))
                .responseCodeDistribution(responseCodes)
                .hasResponseCodes(!responseCodes.isEmpty())
                .topFailingPaths(failingPaths)
                .hasFailingPaths(!failingPaths.isEmpty())
                .throttlingSummary(executionSummary.throttlingSummary())
                .hasThrottledRequests(StringUtils.isNotBlank(executionSummary.throttlingSummary()))
                .rateLimitedOperationsHint(executionSummary.rateLimitedOperationsHint())
                .hasRateLimitedOperations(StringUtils.isNotBlank(executionSummary.rateLimitedOperationsHint()))
                .volatileFields(resolvedVolatileFields)
                .hasVolatileFields(!resolvedVolatileFields.isEmpty())
                .httpMethods(List.of());

        if (configuration != null) {
            builder.contractName(configuration.contract())
                    .baseUrl(configuration.basePath())
                    .httpMethods(configuration.httpMethods().stream()
                            .map(Enum::name).map(String::toLowerCase).toList())
                    .fuzzers(configuration.fuzzers())
                    .totalFuzzers(configuration.totalFuzzers())
                    .paths(configuration.pathsToRun())
                    .totalPaths(configuration.totalPaths())
                    .profile(StringUtils.defaultIfBlank(configuration.profile(), "full"))
                    .redirectPolicy(configuration.maxRedirects() > 0
                            ? "Same-origin (max %d hops)".formatted(configuration.maxRedirects())
                            : "Disabled (default)");
        } else {
            builder.redirectPolicy("Disabled (default)");
        }
        return builder.build();
    }

    private static String omittedHtmlPages(CatsTestReport report) {
        long omitted = Optional.ofNullable(report.getTestCases()).orElse(List.of()).stream()
                .filter(Objects::nonNull).filter(CatsTestCaseSummary::isHtmlOmitted).count();
        return omitted == 0 ? null : formatLargeNumber(omitted) + (omitted == 1 ? " test has" : " tests have");
    }

    private static String formatLargeNumber(long value) {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols();
        symbols.setGroupingSeparator(' ');
        return new DecimalFormat("#,###", symbols).format(value);
    }

    private static double percentage(long count, long total) {
        return total == 0 ? 0 : (double) count / total * 100;
    }

    private static String runStatusResult(RunOutcome.Status runStatus) {
        return switch (runStatus) {
            case COMPLETED -> "success";
            case LIMIT_REACHED -> "info";
            case CANCELLED -> "warn";
            case FAILED -> "error";
        };
    }

    private static String resolveIsoTimestamp(String reportTimestamp) {
        if (StringUtils.isNotBlank(reportTimestamp)) {
            try {
                OffsetDateTime.parse(reportTimestamp.trim(), DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                return reportTimestamp.trim();
            } catch (DateTimeParseException _) {
                // Fall back to current ISO-8601 timestamp for synthetic or legacy report timestamps
            }
        }
        return OffsetDateTime.now(ZoneId.systemDefault())
                .truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static String qualityGateStatus(CatsTestReport report, ExecutionSummary executionSummary) {
        if (!executionSummary.isQualityGateEvaluated()) {
            return "NOT EVALUATED";
        }
        return report.isQualityGatePassed() ? "PASSED" : "FAILED";
    }

    private static String qualityGateResult(CatsTestReport report, ExecutionSummary executionSummary) {
        if (!executionSummary.isQualityGateEvaluated()) {
            return "warn";
        }
        return report.isQualityGatePassed() ? "success" : "error";
    }

    private static String formatRunStatus(String runStatus) {
        String normalized = runStatus.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
    }

    private static List<StopLimit> stopLimits(CatsTestReport report) {
        StopLimit unavailableLimit = customizedUnavailableLimit(report.getStopAfterConsecutiveUnavailable());
        return Stream.of(
                        new StopLimit("Tests", report.getStopAfterTests(), ""),
                        new StopLimit("Errors", report.getStopAfterErrors(), ""),
                        new StopLimit("Time", report.getStopAfterTimeInSec(), " seconds"),
                        unavailableLimit)
                .filter(Objects::nonNull)
                .filter(limit -> limit.value() > 0 || "Unavailable".equals(limit.name()))
                .toList();
    }

    private static StopLimit customizedUnavailableLimit(Long value) {
        if (value == null || value == StopArguments.DEFAULT_STOP_AFTER_CONSECUTIVE_UNAVAILABLE) {
            return null;
        }
        return value <= 0
                ? new StopLimit("Unavailable", 0, " (disabled)")
                : new StopLimit("Unavailable", value, " consecutive");
    }

    private static ProcessingErrorEntry processingError(ProcessingError error) {
        String operation;
        if (StringUtils.isBlank(error.httpMethod())) {
            operation = StringUtils.defaultIfBlank(error.path(), "Global");
        } else {
            operation = error.httpMethod() + (StringUtils.isBlank(error.path()) ? "" : " " + error.path());
        }
        return new ProcessingErrorEntry(operation, error.message());
    }

    private static Map<Integer, Integer> reportedResponseCodes(CatsTestReport report, ExecutionSummary executionSummary) {
        List<CatsTestCaseSummary> cases = Optional.ofNullable(report.getTestCases()).orElse(List.of());
        Map<Integer, Integer> fromReportedTests = cases.stream()
                .filter(Objects::nonNull)
                .map(CatsTestCaseSummary::getHttpResponseCode)
                .filter(code -> code > 0 && code < 600)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.summingInt(_ -> 1)));
        if (!fromReportedTests.isEmpty() || report.getSkippedFromReporting() > 0) {
            return fromReportedTests;
        }
        return executionSummary.responseCodeDistribution();
    }

    private static List<ResponseCodeEntry> responseCodes(Map<Integer, Integer> distribution) {
        return distribution.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new ResponseCodeEntry(entry.getKey(), entry.getValue(),
                        responseCodeFamily(entry.getKey())))
                .toList();
    }

    private static String responseCodeFamily(int code) {
        if (ResponseCodeFamily.is2xxCode(code)) {
            return "2xx";
        }
        if (ResponseCodeFamily.is3xxCode(code)) {
            return "3xx";
        }
        if (ResponseCodeFamily.is4xxCode(code)) {
            return "4xx";
        }
        if (ResponseCodeFamily.is5xxCode(code)) {
            return "5xx";
        }
        return "other";
    }

    private static List<VolatileFieldEntry> resolveVolatileFields(CatsTestReport report,
                                                                  List<VolatileFieldEntry> supplied) {
        if (supplied != null && !supplied.isEmpty()) {
            return List.copyOf(supplied);
        }
        Map<String, List<String>> fromReport = report.getVolatileFields();
        if (fromReport == null || fromReport.isEmpty()) {
            return List.of();
        }
        return fromReport.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .flatMap(entry -> Optional.ofNullable(entry.getValue()).orElse(List.of()).stream()
                        .sorted()
                        .map(path -> new VolatileFieldEntry(entry.getKey(), path, "observed")))
                .toList();
    }

    /** Configured execution limit rendered in the report. */
    public record StopLimit(String name, long value, String suffix) {
    }

    /** Contract-processing limitation rendered in the report. */
    public record ProcessingErrorEntry(String operation, String message) {
    }

    /** Response-code statistic rendered in the report. */
    public record ResponseCodeEntry(int code, int count, String family) {
    }

    /** Failing-path statistic rendered in the report. */
    public record FailingPathEntry(String path, long count) {
    }

    /** Volatile field detected for an operation, rendered in the summary report. */
    public record VolatileFieldEntry(String operation, String path, String source) {
    }
}
